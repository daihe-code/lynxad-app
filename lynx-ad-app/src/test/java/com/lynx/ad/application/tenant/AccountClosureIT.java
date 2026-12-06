package com.lynx.ad.application.tenant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.modules.tenant.domain.model.PasswordHasher;
import com.lynx.ad.modules.tenant.domain.port.OtpStore;
import com.lynx.ad.modules.tenant.domain.port.SmsGateway;
import com.lynx.ad.modules.tenant.domain.port.UserRepository;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(classes=LynxAdApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountClosureIT extends AbstractContainerIT {
    private static final String ROOT="/api/v1/tenant/account/closure";
    private static final String NOTICES="/api/v1/tenant/notifications";
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired OtpStore loginOtp;
    @Autowired PasswordHasher hashes;
    @Autowired UserRepository users;
    @MockitoBean SmsGateway sms;

    @Test void recentSmsLoginLetsTheSameSessionConfirmWithoutSendingAnotherSms() throws Exception {
        String phone="13900009061";
        var applicant=user(phone);
        var personal=tenant();
        member(applicant,personal,MemberRole.OWNER);
        String token=smsLogin(phone);
        var scope=data(call(get(ROOT+"-preview"),token,null));
        assertTrue(Instant.parse(scope.path("recentSmsLoginUntil").asText()).isAfter(Instant.now()));
        var receipt=data(call(post(ROOT+"/start"),token,Map.of("scopeRevision",scope.path("scopeRevision").asText())));
        assertTrue(receipt.path("recentSmsLoginBound").asBoolean());
        String id=receipt.path("progress").path("id").asText();
        String key=receipt.path("receipt").asText();
        assertEquals(id,data(call(post(ROOT+"/start"),token,Map.of("scopeRevision",scope.path("scopeRevision").asText())))
                .path("progress").path("id").asText());
        assertEquals(400,submitRecent(token,id,false).path("code").asInt());
        // Even a recent password session of the same authenticated account cannot use the SMS proof.
        jdbc.update("UPDATE sys_user SET password_hash=? WHERE id=?",hashes.hash("TestingPass2026"),applicant.value());
        String passwordToken=data(call(post("/api/v1/tenant/auth/password/login"),null,
                Map.of("phone",phone,"password","TestingPass2026"))).path("token").asText();
        assertEquals(409,submitRecent(passwordToken,id,true).path("code").asInt());
        assertEquals("ACTIVE",userStatus(applicant));
        // Replacing credentials invalidates the original session rather than refreshing its proof.
        assertEquals(401,submitRecent(token,id,true).path("code").asInt());
        assertEquals("STARTED",data(progress(id,key)).path("status").asText());
        verify(sms,times(1)).send(eq(new PhoneNumber(phone)),anyString());
    }

    @Test void confirmedRecentSmsSessionClosesPersonalAccountAndRejectedTeamCaseCannotReuseVerification() throws Exception {
        String personalPhone="13900009071", teamPhone="13900009072";
        var applicant=user(personalPhone);
        var personal=tenant();
        member(applicant,personal,MemberRole.OWNER);
        String token=smsLogin(personalPhone);
        String loginCode=sent(personalPhone);
        assertEquals(1101,call(post("/api/v1/tenant/auth/sms/login"),null,
                Map.of("phone",personalPhone,"code",loginCode)).path("code").asInt());
        var receipt=data(call(post(ROOT+"/start"),token,Map.of("scopeRevision",preview(token))));
        String id=receipt.path("progress").path("id").asText();
        assertEquals(400,submit(token,id,loginCode,true).path("code").asInt());
        assertEquals("COMPLETED",data(submitRecent(token,id,true)).path("status").asText());
        assertEquals("DELETED",userStatus(applicant));
        assertEquals(401,call(get(ROOT+"-preview"),token,null).path("code").asInt());
        assertEquals("COMPLETED",data(progress(id,receipt.path("receipt").asText())).path("status").asText());
        verify(sms,times(1)).send(eq(new PhoneNumber(personalPhone)),anyString());

        var team=tenant();
        var member=user(teamPhone);
        var owner=user("13900009073");
        member(member,team,MemberRole.MEMBER);
        member(owner,team,MemberRole.OWNER);
        String teamToken=smsLogin(teamPhone), scope=preview(teamToken);
        var teamReceipt=data(call(post(ROOT+"/start"),teamToken,Map.of("scopeRevision",scope)));
        String teamCase=teamReceipt.path("progress").path("id").asText();
        assertEquals("PENDING_APPROVAL",data(submitRecent(teamToken,teamCase,true)).path("status").asText());
        data(decide(token(owner,team,MemberRole.OWNER),teamCase,false));
        assertEquals("REJECTED",data(progress(teamCase,teamReceipt.path("receipt").asText())).path("status").asText());
        assertEquals(409,call(post(ROOT+"/start"),teamToken,Map.of("scopeRevision",scope)).path("code").asInt());
        assertEquals("ACTIVE",userStatus(member));
        assertEquals(1,noticeCount(teamCase));
        verify(sms,times(1)).send(eq(new PhoneNumber(teamPhone)),anyString());
    }

    @Test void expiredProofWrongSessionAndOwnerGuardCannotUseTheNoSmsPath() throws Exception {
        String phone="13900009081";
        var applicant=user(phone);
        var personal=tenant();
        member(applicant,personal,MemberRole.OWNER);
        String ordinary=token(applicant,personal,MemberRole.OWNER);
        String revision=preview(ordinary);
        var person=users.findById(applicant).orElseThrow();
        String expired=jwt.issueForSmsLogin(person,Optional.of(personal),MemberRole.OWNER,Instant.now().minusSeconds(301));
        assertFalse(data(call(get(ROOT+"-preview"),expired,null)).hasNonNull("recentSmsLoginUntil"));
        assertEquals(409,call(post(ROOT+"/start"),expired,Map.of("scopeRevision",revision)).path("code").asInt());
        assertEquals(409,call(post(ROOT+"/start"),ordinary,Map.of("scopeRevision",revision)).path("code").asInt());
        var smsToken=smsLogin(phone);
        var receipt=data(call(post(ROOT+"/start"),smsToken,Map.of("scopeRevision",revision)));
        String id=receipt.path("progress").path("id").asText();
        assertEquals(409,submitRecent(expired,id,true).path("code").asInt());
        // A different fresh SMS-authenticated session for the same user cannot submit this case.
        String different=jwt.issueForSmsLogin(person,Optional.of(personal),MemberRole.OWNER,Instant.now());
        assertEquals(409,submitRecent(different,id,true).path("code").asInt());
        String switched=data(call(post("/api/v1/tenant/workspaces/"+personal.value()+"/switch"),smsToken,null)).path("token").asText();
        assertEquals(409,submitRecent(switched,id,true).path("code").asInt());
        var teammate=user("13900009082");
        member(teammate,personal,MemberRole.MEMBER);
        assertEquals(409,call(post(ROOT+"/start"),smsToken,Map.of("scopeRevision",preview(smsToken))).path("code").asInt());
        assertEquals("STALE",data(submitRecent(smsToken,id,true)).path("status").asText());
        assertEquals("ACTIVE",userStatus(applicant));
        verify(sms,times(1)).send(eq(new PhoneNumber(phone)),anyString());
    }

    @Test void personalAccountNeedsItsOwnCodeAndConfirmationAndKeepsAReadOnlyReceiptAfterRevocation() throws Exception {
        var applicant = user("13900009011");
        var personal = tenant();
        member(applicant,personal,MemberRole.OWNER);
        String token = token(applicant,personal,MemberRole.OWNER);
        String revision = preview(token);
        assertEquals(0,number("SELECT COUNT(*) FROM account_closure WHERE user_id=?",applicant.value()));
        var receipt = started(token,revision);
        String id = receipt.path("progress").path("id").asText();
        String key = receipt.path("receipt").asText();
        String code = sent("13900009011");
        String loginCode = code.equals("123456") ? "234567" : "123456";
        PhoneNumber phone = new PhoneNumber("13900009011");
        loginOtp.save(phone,hashes.hash(loginCode),Duration.ofMinutes(5));
        assertEquals(400,submit(token,id,loginCode,true).path("code").asInt());
        assertEquals(400,submit(token,id,code,false).path("code").asInt());
        assertEquals("ACTIVE",userStatus(applicant));
        assertEquals(0,noticeCount(id));
        assertEquals(1115,call(post(ROOT+"/send"),token,Map.of("scopeRevision",revision)).path("code").asInt());
        assertEquals(id,data(call(get(ROOT+"/current"),token,null)).path("progress").path("id").asText());
        var result = data(submit(token,id,code,true));
        assertEquals("COMPLETED",result.path("status").asText());
        assertEquals("DELETED",userStatus(applicant));
        assertNull(jdbc.queryForObject("SELECT password_hash FROM sys_user WHERE id=?",String.class,applicant.value()));
        assertEquals("REMOVED",jdbc.queryForObject("SELECT status FROM tenant_member WHERE user_id=?",String.class,applicant.value()));
        assertEquals(401,call(get(ROOT+"-preview"),token,null).path("code").asInt());
        assertEquals(401,submit(token,id,code,true).path("code").asInt());
        assertEquals(403,call(get(ROOT+"/"+id+"/progress"),null,null).path("code").asInt());
        assertEquals(403,progress(id,"a".repeat(64)).path("code").asInt());
        assertEquals("COMPLETED",data(progress(id,key)).path("status").asText());
    }

    @Test void twoTeamsApproveSeparatelyAndNoticesArePrivateWithoutChangingExistingDelivery() throws Exception {
        var applicant = user("13900009021");
        var firstOwner = user("13900009022");
        var admin = user("13900009023");
        var other = user("13900009024");
        var secondOwner = user("13900009025");
        var first = tenant();
        var second = tenant();
        member(applicant,first,MemberRole.MEMBER);
        member(firstOwner,first,MemberRole.OWNER);
        member(admin,first,MemberRole.ADMIN);
        member(other,first,MemberRole.MEMBER);
        member(applicant,second,MemberRole.ADMIN);
        member(secondOwner,second,MemberRole.OWNER);
        member(admin,second,MemberRole.ADMIN);
        String applicantToken=token(applicant,first,MemberRole.MEMBER);
        String ownerToken=token(firstOwner,first,MemberRole.OWNER);
        String adminFirstToken=token(admin,first,MemberRole.ADMIN);
        String adminSecondToken=token(admin,second,MemberRole.ADMIN);
        String secondOwnerToken=token(secondOwner,second,MemberRole.OWNER);
        String otherToken=token(other,first,MemberRole.MEMBER);
        String binding=binding(first,applicant), untouched=binding(first,other);
        String plan=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ad_plan(id,tenant_id,aweme_id,name,status,qc_plan_id) VALUES(?,?,'1','active test','delivering','8921')",plan,first.value());

        var receipt=started(applicantToken,preview(applicantToken));
        String id=receipt.path("progress").path("id").asText(), key=receipt.path("receipt").asText();
        assertEquals(4,noticeCount(id)); // owner + admin in each team
        assertEquals(0,closureNotices(otherToken).size());
        assertEquals(0,closureNotices(applicantToken).size());
        var firstNotice=closureNotices(ownerToken).getFirst();
        assertEquals("成员发起账号注销",firstNotice.path("title").asText());
        assertEquals(1001,call(post(NOTICES+"/"+firstNotice.path("id").asText()+"/read"),adminFirstToken,null).path("code").asInt());
        data(call(post(NOTICES+"/"+firstNotice.path("id").asText()+"/read"),ownerToken,null));
        assertFalse(closureNotices(ownerToken).getFirst().path("unread").asBoolean());
        assertTrue(closureNotices(adminFirstToken).getFirst().path("unread").asBoolean());

        String code=sent("13900009021");
        var waiting=data(submit(applicantToken,id,code,true));
        assertEquals("PENDING_APPROVAL",waiting.path("status").asText());
        assertEquals(2,waiting.path("required").asInt());
        assertEquals("PENDING_APPROVAL",data(submit(applicantToken,id,code,true)).path("status").asText());
        assertEquals(0,data(call(get(ROOT+"/approvals"),adminSecondToken,null)).size());
        assertEquals(403,decide(adminSecondToken,id,true).path("code").asInt());
        assertEquals(403,decide(otherToken,id,true).path("code").asInt());
        assertEquals(1,data(call(get(ROOT+"/approvals"),ownerToken,null)).size());
        data(decide(adminFirstToken,id,true));
        data(decide(adminFirstToken,id,true));
        assertEquals(1,data(progress(id,key)).path("approved").asInt());
        assertEquals("ACTIVE",userStatus(applicant));
        assertEquals("ACTIVE",bindingStatus(binding));
        assertEquals(4,noticeCount(id));
        data(decide(secondOwnerToken,id,true));
        data(decide(secondOwnerToken,id,true));
        assertEquals("COMPLETED",data(progress(id,key)).path("status").asText());
        assertEquals("DELETED",userStatus(applicant));
        assertEquals("MEMBER_SUSPENDED",bindingStatus(binding));
        assertEquals("ACTIVE",bindingStatus(untouched));
        assertEquals("delivering",jdbc.queryForObject("SELECT status FROM ad_plan WHERE id=?",String.class,plan));
        assertEquals("8921",jdbc.queryForObject("SELECT qc_plan_id FROM ad_plan WHERE id=?",String.class,plan));
        assertEquals(8,noticeCount(id));
        assertEquals("成员已完成账号注销",closureNotices(ownerToken).getFirst().path("title").asText());
        jdbc.update("UPDATE tenant_member SET member_role='MEMBER' WHERE tenant_id=? AND user_id=?",first.value(),admin.value());
        assertEquals(0,closureNotices(adminFirstToken).size());
    }

    @Test void teamOwnerCannotSendAndChangedScopeCannotReleaseAnAlreadyVerifiedCase() throws Exception {
        var applicant=user("13900009031");
        var owner=user("13900009032");
        var teammate=user("13900009033");
        var joined=tenant();
        var owned=tenant();
        member(owner,joined,MemberRole.OWNER);
        member(applicant,joined,MemberRole.MEMBER);
        member(applicant,owned,MemberRole.OWNER);
        member(teammate,owned,MemberRole.MEMBER);
        String token=token(applicant,joined,MemberRole.MEMBER);
        assertEquals(409,call(post(ROOT+"/send"),token,Map.of("scopeRevision",preview(token))).path("code").asInt());
        verifyNoInteractions(sms);
        jdbc.update("UPDATE tenant_member SET member_role='ADMIN' WHERE user_id=? AND tenant_id=?",applicant.value(),owned.value());
        jdbc.update("UPDATE tenant_member SET member_role='OWNER' WHERE user_id=? AND tenant_id=?",teammate.value(),owned.value());
        var receipt=started(token,preview(token));
        String id=receipt.path("progress").path("id").asText(), key=receipt.path("receipt").asText();
        assertEquals("PENDING_APPROVAL",data(submit(token,id,sent("13900009031"),true)).path("status").asText());
        jdbc.update("UPDATE tenant_member SET member_role='ADMIN' WHERE user_id=? AND tenant_id=?",teammate.value(),owned.value());
        jdbc.update("UPDATE tenant_member SET member_role='OWNER' WHERE user_id=? AND tenant_id=?",applicant.value(),owned.value());
        data(decide(token(owner,joined,MemberRole.OWNER),id,true));
        assertEquals("STALE",data(progress(id,key)).path("status").asText());
        assertEquals("ACTIVE",userStatus(applicant));
        assertEquals(2,noticeCount(id));
    }

    @Test void expiredAndExhaustedChallengesCannotCompleteAndResendDoesNotDuplicateTheStartNotice() throws Exception {
        var applicant=user("13900009041");
        var owner=user("13900009042");
        var team=tenant();
        member(applicant,team,MemberRole.MEMBER);
        member(owner,team,MemberRole.OWNER);
        String token=token(applicant,team,MemberRole.MEMBER);
        String revision=preview(token);
        var receipt=started(token,revision);
        String id=receipt.path("progress").path("id").asText();
        String code=sent("13900009041");
        jdbc.update("UPDATE account_closure SET code_expires_at=CURRENT_TIMESTAMP WHERE id=?",id);
        assertEquals(400,submit(token,id,code,true).path("code").asInt());
        jdbc.update("UPDATE account_closure_sms_send SET sent_at=CURRENT_TIMESTAMP-interval '61 seconds' WHERE user_id=?",applicant.value());
        var fresh=started(token,revision);
        assertEquals(id,fresh.path("progress").path("id").asText());
        assertEquals(receipt.path("receipt"),fresh.path("receipt"));
        assertEquals(1,noticeCount(id));
        var capture=ArgumentCaptor.forClass(String.class);
        verify(sms,times(2)).send(eq(new PhoneNumber("13900009041")),capture.capture());
        String valid=capture.getValue(), invalid=valid.equals("123456") ? "234567" : "123456";
        for (int i=0;i<5;i++) assertEquals(400,submit(token,id,invalid,true).path("code").asInt());
        assertEquals(400,submit(token,id,valid,true).path("code").asInt());
        assertEquals("ACTIVE",userStatus(applicant));
        data(call(post(ROOT+"/"+id+"/cancel"),token,null));
        assertEquals("CANCELLED",data(progress(id,receipt.path("receipt").asText())).path("status").asText());
    }

    @Test void rejectionKeepsTheAccountActiveAndTheTeamJoinChallengeCannotVerifyClosure() throws Exception {
        String phone="13900009051";
        var applicant=user(phone);
        var owner=user("13900009052");
        var team=tenant();
        var unrelated=tenant();
        member(applicant,team,MemberRole.MEMBER);
        member(owner,team,MemberRole.OWNER);
        member(owner,unrelated,MemberRole.OWNER);
        String own=token(applicant,team,MemberRole.MEMBER), reviewer=token(owner,team,MemberRole.OWNER);
        String reviewerOther=token(owner,unrelated,MemberRole.OWNER);
        var receipt=started(own,preview(own));
        String id=receipt.path("progress").path("id").asText(), key=receipt.path("receipt").asText();
        String code=sent(phone);
        String joinCode=code.equals("123456") ? "234567" : "123456";
        String joinId=UUID.randomUUID().toString();
        String managerMembership=jdbc.queryForObject("SELECT membership_id FROM tenant_member WHERE user_id=? AND tenant_id=?",
                String.class,owner.value(),unrelated.value());
        jdbc.update("""
                INSERT INTO workspace_team_join_code(id,tenant_id,actor_user_id,actor_membership_id,actor_permission_version,phone,target_role,code_hash,status,created_at,expires_at)
                VALUES(?,?,?,?,0,?,'MEMBER',?,'SENT',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP+interval '5 minutes')
                """,joinId,unrelated.value(),owner.value(),managerMembership,phone,hashes.hash(joinId+":"+joinCode));
        assertEquals(400,submit(own,id,joinCode,true).path("code").asInt());
        assertEquals("PENDING_APPROVAL",data(submit(own,id,code,true)).path("status").asText());
        assertEquals(403,decide(reviewerOther,id,true).path("code").asInt());
        data(decide(reviewer,id,false));
        assertEquals("REJECTED",data(progress(id,key)).path("status").asText());
        assertEquals("ACTIVE",userStatus(applicant));
        assertEquals(409,decide(reviewer,id,true).path("code").asInt());
        assertEquals(1,noticeCount(id));
    }

    private String preview(String token) throws Exception { return data(call(get(ROOT+"-preview"),token,null)).path("scopeRevision").asText(); }
    private JsonNode started(String token,String revision) throws Exception { return data(call(post(ROOT+"/send"),token,Map.of("scopeRevision",revision))); }
    private JsonNode submit(String token,String id,String code,boolean confirmed) throws Exception {
        return call(post(ROOT+"/"+id+"/submit"),token,Map.of("code",code,"confirmed",confirmed));
    }
    private JsonNode submitRecent(String token,String id,boolean confirmed) throws Exception {
        return call(post(ROOT+"/"+id+"/submit"),token,Map.of("confirmed",confirmed));
    }
    private String smsLogin(String phone) throws Exception {
        data(call(post("/api/v1/tenant/auth/sms/send"),null,Map.of("phone",phone)));
        return data(call(post("/api/v1/tenant/auth/sms/login"),null,Map.of("phone",phone,"code",sent(phone))))
                .path("token").asText();
    }
    private JsonNode decide(String token,String id,boolean approve) throws Exception {
        return call(post(ROOT+"/"+id+"/decision"),token,Map.of("approve",approve));
    }
    private JsonNode progress(String id,String receipt) throws Exception {
        return call(get(ROOT+"/"+id+"/progress").header("X-Closure-Receipt",receipt),null,null);
    }
    private java.util.List<JsonNode> closureNotices(String token) throws Exception {
        var list=new java.util.ArrayList<JsonNode>();
        data(call(get(NOTICES),token,null)).forEach(n -> { if ("ACCOUNT_CLOSURE".equals(n.path("bizType").asText())) list.add(n); });
        return list;
    }
    private String sent(String phone) {
        var code=ArgumentCaptor.forClass(String.class);
        verify(sms).send(eq(new PhoneNumber(phone)),code.capture());
        assertTrue(code.getValue().matches("[0-9]{6}"));
        return code.getValue();
    }
    private JsonNode call(MockHttpServletRequestBuilder request,String token,Object body) throws Exception {
        if (token!=null) request.header("Authorization","Bearer "+token);
        if (body!=null) request.contentType("application/json").content(json.writeValueAsBytes(body));
        return json.readTree(mvc.perform(request).andReturn().getResponse().getContentAsString());
    }
    private JsonNode data(JsonNode envelope) { assertEquals(0,envelope.path("code").asInt(),envelope.path("message").asText()); return envelope.path("data"); }
    private String userStatus(UserId id) { return jdbc.queryForObject("SELECT status FROM sys_user WHERE id=?",String.class,id.value()); }
    private String bindingStatus(String id) { return jdbc.queryForObject("SELECT status FROM ad_account_binding WHERE id=?",String.class,id); }
    private int number(String query,String id) { return jdbc.queryForObject(query,Integer.class,id); }
    private int noticeCount(String id) { return number("SELECT COUNT(*) FROM account_closure_notice WHERE request_id=?",id); }
    private UserId user(String phone) {
        var id=new UserId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_user(id,phone,password_hash,status) VALUES(?,?,?,'ACTIVE')",id.value(),phone,"test-hash");
        return id;
    }
    private TenantId tenant() {
        var id=new TenantId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_tenant(id,name,status) VALUES(?,'isolated team','ACTIVE')",id.value());
        return id;
    }
    private void member(UserId user,TenantId tenant,MemberRole role) {
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status) VALUES(?,?,?,?,'ACTIVE')",tenant.value(),user.value(),role.name(),UUID.randomUUID().toString());
    }
    private String token(UserId user,TenantId tenant,MemberRole role) { return jwt.issue(user,Optional.of(tenant),role,SysRole.USER); }
    private String binding(TenantId tenant,UserId user) {
        String real=UUID.randomUUID().toString(), id=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO real_ad_account(id,platform,id_namespace,advertiser_id) VALUES(?,'QIANCHUAN','advertiser',?)",real,real);
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,real_account_id,bound_user_id,status) VALUES(?,?,?,?,'ACTIVE')",id,tenant.value(),real,user.value());
        return id;
    }
}
