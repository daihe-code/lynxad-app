package com.lynx.ad.application.billing;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.PointWalletService;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes=LynxAdApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PointTaskReportIT extends AbstractContainerIT {
    private static final String PATH="/api/v1/tenant/workspaces/current/points/tasks";
    private static final Instant MAY1=Instant.parse("2026-04-30T16:00:00Z");
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @Autowired PointWalletService wallet;
    @Autowired GenerationCharges charges;

    @Test void currentFiltersExportEveryTaskAndKeepMembershipAndAccountBoundaries() throws Exception {
        var team=tenant();var another=tenant();
        var owner=member(team,"13901009701",MemberRole.OWNER);var author=member(team,"13901009702",MemberRole.MEMBER);
        var admin=member(team,"13901009703",MemberRole.ADMIN);var foreign=member(another,"13901009704",MemberRole.OWNER);
        String account=account(team,"80101"),otherBinding=account(team,"80102"),foreignBinding=account(another,"80103");
        var matching=new ArrayList<String>();
        for(int i=0;i<12;i++) {
            var task=fixture(author,account,"planned","HELD",MAY1.plusSeconds(86420+i),"{\"image_unit\":12}");
            charges.describeTask(team,task.key,MAY1.plusSeconds(i),List.of("CAROUSEL"));
            matching.add(task.id);
        }
        var historical=fixture(author,account,"planned","HELD",MAY1,"{\"image_unit\":4}");
        var unbound=fixture(author,null,"addition","HELD",MAY1,"{\"image\":1}");
        var ops=fixture(admin,account,"title","HELD",MAY1,"{\"title\":1}");
        jdbc.update("INSERT INTO delivery_creation(plan_id,tenant_id,state_json,updated_at) VALUES(?,?,?,?)",ops.key.split(":")[1],team,
                "{\"titleGeneration\":{\"requestId\":\"1\",\"status\":\"PROCESSING\"}}",Timestamp.from(MAY1));
        var outside=fixture(author,otherBinding,"addition","HELD",MAY1,"{\"video\":1}");
        fixture(foreign,foreignBinding,"addition","HELD",MAY1,"{\"video\":1}");
        var before=wallet.balance(team);
        String filter="binding="+account+"&actor="+author.user+"&type=CAROUSEL&status=RUNNING&from=2026-05-01&to=2026-05-01";
        var page=data(owner,"?"+filter);var exported=data(owner,"/export?"+filter+"&page=2&pageSize=1");
        assertEquals(10,page.path("items").size());
        assertEquals(12,page.at("/totals/count").asInt());
        assertEquals("120",page.at("/totals/held").asText());
        assertEquals(2,data(owner,"?"+filter+"&page=2").path("items").size());
        assertEquals(new HashSet<>(matching),ids(exported));
        assertEquals(ids(exported),ids(data(author,"/export?"+filter)));
        assertEquals("SUBMITTED",exported.get(0).path("basis").asText());
        assertEquals(Set.of(ops.id),ids(data(admin,"/export?status=REVIEW&type=TITLE")));
        assertEquals(ids(exported),ids(data(admin,"/export?"+filter)));
        assertEquals(0,data(admin,"/export?binding="+foreignBinding).size());
        assertEquals(403,call(author,"?actor="+owner.user).path("code").asInt());
        assertEquals(0,data(author,"/export?binding="+foreignBinding).size());
        assertEquals(Set.of(unbound.id),ids(data(author,"/export?binding=UNBOUND")));
        assertEquals(Set.of(outside.id),ids(data(author,"/export?binding="+otherBinding)));
        var unknown=data(author,"/export?type=IMAGE_UNCLASSIFIED");
        assertEquals(Set.of(historical.id),ids(unknown));
        assertEquals("UNKNOWN",unknown.get(0).path("basis").asText());
        assertFalse(unknown.get(0).hasNonNull("reportAt"));
        assertEquals(0,data(author,"/export?type=IMAGE_UNCLASSIFIED&from=2026-05-01").size());
        assertEquals(1,data(author,"").path("actors").size());
        assertTrue(data(author,"").path("ownOnly").asBoolean());
        jdbc.update("UPDATE tenant_member SET status='REMOVED' WHERE tenant_id=? AND user_id=?",team,author.user);
        assertEquals(401,call(author,"/export").path("code").asInt());
        assertEquals(before,wallet.balance(team));
    }

    @Test void walletSettlementKeepsOriginalPostingDateEvenAfterARefund() throws Exception {
        var team=tenant();var owner=member(team,"13901009705",MemberRole.OWNER);
        wallet.credit(team,"fixture:usage",BigDecimal.valueOf(500));
        var key="initial:"+id()+":1";
        var hold=wallet.reserve(team,key,null,owner.user,BigDecimal.valueOf(100));
        recordQuote(team,key,"{\"video_second\":30,\"image_unit\":2}");
        charges.describeTask(team,key,MAY1.minusSeconds(600),List.of("VIDEO","IMAGE"));
        wallet.settle(team,key,BigDecimal.valueOf(60));
        charges.describePartialDelivery(team,key);
        jdbc.update("UPDATE point_ledger SET created_at=? WHERE reservation_id=? AND event_type='SETTLE'",Timestamp.from(MAY1),hold.id());
        var page=data(owner,"?type=IMAGE&status=PARTIAL&from=2026-05-01&to=2026-05-01");
        assertEquals("60",page.at("/totals/used").asText());assertEquals("40",page.at("/totals/returned").asText());
        assertEquals("POSTED",page.at("/items/0/basis").asText());
        assertEquals(0,data(owner,"/export?to=2026-04-30").size());
        wallet.refund(team,key);
        jdbc.update("UPDATE point_ledger SET created_at=? WHERE reservation_id=? AND event_type='REFUND'",Timestamp.from(MAY1.plusSeconds(86400)),hold.id());
        var frozen=wallet.balance(team);
        int ledgerBefore=jdbc.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE tenant_id=?",Integer.class,team);
        assertEquals(0,data(owner,"/export?from=2026-05-02&to=2026-05-02").size());
        var csv=data(owner,"/export?type=VIDEO&status=REFUNDED&from=2026-05-01&to=2026-05-01");
        assertEquals(Set.of(hold.id()),ids(csv));
        assertEquals("100",csv.get(0).path("returned").asText()); // Original unused hold plus later refund, one row.
        assertEquals(frozen,wallet.balance(team));
        assertEquals(ledgerBefore,jdbc.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE tenant_id=?",Integer.class,team));
    }

    @Test void rosterIsReadOnlyMaskedAndLimitedToActualTeamManagers() throws Exception {
        var team=tenant();var outside=tenant();
        var owner=member(team,"13901009721",MemberRole.OWNER);
        var admin=member(team,"13901009722",MemberRole.ADMIN);
        var collaborator=member(team,"13901009723",MemberRole.MEMBER);
        var disabled=member(team,"13901009724",MemberRole.MEMBER);
        member(outside,"13901009725",MemberRole.OWNER);
        jdbc.update("UPDATE tenant_member SET status='DISABLED' WHERE tenant_id=? AND user_id=?",team,disabled.user);
        String path="/api/v1/tenant/workspaces/current/team/directory";
        for(var manager:List.of(owner,admin)) {
            var response=mvc.perform(get(path).header("Authorization","Bearer "+manager.token)).andReturn().getResponse();
            var body=json.readTree(response.getContentAsString());
            assertEquals(0,body.path("code").asInt(),body.toString());
            assertEquals("no-store",response.getHeader("Cache-Control"));
            var rows=body.at("/data/members");
            assertEquals(4,rows.size());
            assertEquals("OWNER",rows.get(0).path("role").asText());
            assertEquals("139****9721",rows.get(0).path("phone").asText());
            assertTrue(rows.toString().contains(disabled.user));
            assertFalse(rows.toString().contains("139010097"));
            assertFalse(rows.toString().contains("9725"));
        }
        var denied=mvc.perform(get(path).header("Authorization","Bearer "+collaborator.token)).andReturn().getResponse();
        assertEquals(403,json.readTree(denied.getContentAsString()).path("code").asInt());
    }

    private record User(String tenant,String user,String token) {}
    private record Task(String id,String key) {}
    private String tenant(){String t=id();jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离积分团队')",t);
        jdbc.update("INSERT INTO point_wallet(tenant_id) VALUES(?)",t);return t;}
    private User member(String tenant,String phone,MemberRole role){
        String user=id();jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",user,phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,?)",tenant,user,id(),role.name());
        return new User(tenant,user,jwt.issue(new UserId(user),Optional.of(new TenantId(tenant)),role,SysRole.USER));
    }
    private String account(String tenant,String advertiser){String id=id();jdbc.update("""
            INSERT INTO oauth_account(id,tenant_id,platform,advertiser_id,account_name,status,access_token_enc)
            VALUES(?,?,'QIANCHUAN',?,'隔离广告主','UNBOUND','test-only')
            """,id,tenant,advertiser);return id;}
    private Task fixture(User u,String bind,String prefix,String status,Instant at,String units){
        String id=id(),key=prefix+":"+id()+":1";
        jdbc.update("""
                INSERT INTO point_reservation(id,tenant_id,task_key,binding_id,actor_user_id,amount,status,created_at)
                VALUES(?,?,?,?,?,10,?,?)
                """,id,u.tenant,key,bind,u.user,status,Timestamp.from(at));
        recordQuote(u.tenant,key,units);return new Task(id,key);
    }
    private void recordQuote(String tenant,String key,String units){jdbc.update("""
            INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json) VALUES(?,?,?)
            """,tenant,key,"{\"requested\":"+units+"}");}
    private JsonNode call(User u,String path)throws Exception{return json.readTree(mvc.perform(get(PATH+path)
            .header("Authorization","Bearer "+u.token)).andReturn().getResponse().getContentAsString());}
    private JsonNode data(User u,String path)throws Exception{var result=call(u,path);assertEquals(0,result.path("code").asInt(),result.path("message").asText());return result.path("data");}
    private static Set<String> ids(JsonNode items){var out=new HashSet<String>();items.forEach(row->out.add(row.path("id").asText()));return out;}
    private static String id(){return UUID.randomUUID().toString();}
}
