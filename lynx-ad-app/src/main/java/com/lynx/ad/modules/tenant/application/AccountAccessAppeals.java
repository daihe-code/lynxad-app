package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.admin.application.AdminAuthService;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Intake and human-verification evidence only. Nothing here grants access, freezes or closes an account. */
@Service
public class AccountAccessAppeals {
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final Duration LIFETIME=Duration.ofDays(30);
    private final JdbcTemplate jdbc;
    private final AdminAuthService auth;
    private final AdminAccountStore admins;
    private final byte[] secret;
    public AccountAccessAppeals(JdbcTemplate jdbc,AdminAuthService auth,AdminAccountStore admins,LynxAdProperties props){
        this.jdbc=jdbc;this.auth=auth;this.admins=admins;this.secret=props.getJwt().getSecret().getBytes(StandardCharsets.UTF_8);
    }
    public enum Purpose { ACCESS, CLOSURE }
    public enum Status { RECEIVED, REVIEW_PENDING, VERIFIED, CLOSED }
    public enum Action { PROPOSE, CONFIRM, DECLINE }
    public record Progress(String id,String status,Instant updatedAt) {}
    public record Receipt(Progress progress,String token) { @Override public String toString(){return "AppealReceipt[redacted]";} }
    public record Desk(String id,String subjectId,String maskedPhone,Purpose purpose,Status status,long version,String proposer,
                       String evidenceRef,Instant updatedAt) {}
    private record Row(Desk desk,String phoneKey,String receiptDigest,Instant created) {}

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Receipt submit(String raw,Purpose purpose,String network){
        String phone=new PhoneNumber(raw).value();
        if(purpose==null)throw new BizException(1001,"请选择申诉事项");
        var now=Instant.now();var day=Timestamp.from(now.minus(Duration.ofDays(1)));
        jdbc.queryForObject("SELECT id FROM account_access_appeal_gate WHERE id=1 FOR UPDATE",Integer.class);
        var phoneKey=hmac("phone",phone);
        var networkKey=hmac("network",Objects.toString(network,"unknown"));
        if(jdbc.queryForObject("SELECT COUNT(*) FROM account_access_appeal WHERE phone_key=? AND created_at>?",Integer.class,phoneKey,day)>=3
                ||jdbc.queryForObject("SELECT COUNT(*) FROM account_access_appeal WHERE network_key=? AND created_at>?",Integer.class,networkKey,day)>=120)
            throw new BizException(429,"申诉提交较频繁，请稍后重试");
        // Same public result for existing and nonexistent phone numbers. Account ID is private and never returned by a receipt.
        var users=jdbc.queryForList("SELECT id FROM sys_user WHERE phone=? AND status<>'DELETED'",String.class,phone);
        String id=UUID.randomUUID().toString();
        byte[] material=new byte[32];RANDOM.nextBytes(material);
        String token=HexFormat.of().formatHex(material);
        jdbc.update("""
                INSERT INTO account_access_appeal(id,subject_id,masked_phone,phone_key,network_key,receipt_digest,
                    purpose,status,version,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,'RECEIVED',1,?,?)
                """,id,users.size()==1?users.getFirst():null,AuthCommandService.maskPhone(phone),phoneKey,networkKey,
                hmac("receipt:"+id,token),purpose.name(),Timestamp.from(now),Timestamp.from(now));
        return new Receipt(new Progress(id,"PROCESSING",now),token);
    }

    @Transactional(readOnly=true)
    public Progress progress(UUID id,String token){
        if(id==null||token==null||!token.matches("[a-f0-9]{64}"))throw missing();
        var row=load(id.toString(),false);
        if(row==null||row.created.plus(LIFETIME).isBefore(Instant.now())||!MessageDigest.isEqual(
                row.receiptDigest.getBytes(StandardCharsets.US_ASCII),hmac("receipt:"+id,token).getBytes(StandardCharsets.US_ASCII)))throw missing();
        // Do not reveal whether this phone has an account or how moderators identified the subject.
        String state=switch(row.desk.status){case VERIFIED,CLOSED->"REVIEWED";default->"PROCESSING";};
        return new Progress(id.toString(),state,row.desk.updatedAt);
    }

    public List<Desk> desk(Status status){
        auth.require();
        return jdbc.query("SELECT * FROM account_access_appeal WHERE status=? AND created_at>? ORDER BY created_at DESC,id LIMIT 100",
                (r,i)->map(r).desk,(status==null?Status.RECEIVED:status).name(),Timestamp.from(Instant.now().minus(LIFETIME)));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Desk decide(UUID id,long version,Action action,String evidenceRef){
        var admin=auth.require();
        var row=load(id.toString(),true);
        if(row==null||!row.created.plus(LIFETIME).isAfter(Instant.now()))throw missing();
        var item=row.desk;
        if(item.version!=version||action==null||item.status==Status.VERIFIED||item.status==Status.CLOSED)throw new BizException(409,"申诉状态已变化");
        Status next;
        String proposed=item.proposer;
        String evidence=item.evidenceRef;
        var ref=Objects.toString(evidenceRef,"").strip();
        if(action==Action.PROPOSE){
            if(item.status!=Status.RECEIVED||item.subjectId==null)throw new BizException(409,"没有可核验的原账号");
            if(!ref.matches("[A-Za-z][A-Za-z0-9_/-]{5,79}"))throw new BizException(1001,"请输入已完成的客服身份核验工单编号，不要录入个人证件");
            next=Status.REVIEW_PENDING;proposed=admin.id();evidence=ref;
        }else if(action==Action.CONFIRM){
            if(item.status!=Status.REVIEW_PENDING||Objects.equals(admin.id(),proposed)||proposed==null||evidence==null)
                throw new BizException(409,"须由另一位管理员核对原身份核验工单");
            var phone=jdbc.queryForList("SELECT phone FROM sys_user WHERE id=? AND status<>'DELETED'",String.class,item.subjectId);
            if(phone.size()!=1||!row.phoneKey.equals(hmac("phone",phone.getFirst())))throw new BizException(409,"原账号归属已变化");
            next=Status.VERIFIED;
        }else{
            if(item.status==Status.REVIEW_PENDING&&Objects.equals(admin.id(),proposed))throw new BizException(409,"须由另一位管理员复核");
            next=Status.CLOSED;
        }
        jdbc.update("""
                UPDATE account_access_appeal SET status=?,version=version+1,proposed_by=?,evidence_ref=?,decided_by=?,updated_at=?
                WHERE id=? AND version=?
                """,next.name(),proposed,evidence,action==Action.PROPOSE?null:admin.id(),Timestamp.from(Instant.now()),item.id,item.version);
        admins.audit(admin,"ACCOUNT_ACCESS_APPEAL","SUCCESS",item.subjectId,null,item.id+" · "+action);
        return load(item.id,false).desk;
    }

    private Row load(String id,boolean lock){
        return jdbc.query("SELECT * FROM account_access_appeal WHERE id=?"+(lock?" FOR UPDATE":""),
                (r,i)->map(r),id).stream().findFirst().orElse(null);
    }
    private static Row map(java.sql.ResultSet r)throws java.sql.SQLException{
        return new Row(new Desk(r.getString("id"),r.getString("subject_id"),r.getString("masked_phone"),Purpose.valueOf(r.getString("purpose")),
                Status.valueOf(r.getString("status")),r.getLong("version"),r.getString("proposed_by"),r.getString("evidence_ref"),
                r.getTimestamp("updated_at").toInstant()),r.getString("phone_key"),r.getString("receipt_digest"),r.getTimestamp("created_at").toInstant());
    }
    private String hmac(String scope,String raw){
        try{
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("account-appeal:v1:"+scope+":"+raw).getBytes(StandardCharsets.UTF_8)));
        }catch(GeneralSecurityException unavailable){throw new IllegalStateException(unavailable);}
    }
    private static BizException missing(){return new BizException(404,"申诉回执不存在、查询码错误或已过期");}
}
