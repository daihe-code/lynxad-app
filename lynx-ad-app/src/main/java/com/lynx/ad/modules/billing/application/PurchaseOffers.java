package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Serialize purchases on the same authenticated owner.
 * An unconverted quote may be superseded within its workspace, never a payable order. */
@Component
public class PurchaseOffers {
    static final String INTRO="FIRST_MONTH", TRIAL="TRIAL_7D";
    private final JdbcTemplate jdbc;
    public PurchaseOffers(JdbcTemplate jdbc){this.jdbc=jdbc;}

    static String digest(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
    private String subject(String actor){
        String phone=jdbc.queryForObject("SELECT phone FROM sys_user WHERE id=? AND status='ACTIVE'",String.class,actor);
        if(phone==null||phone.isBlank())throw new BizException(403,"购买主体尚未核验");
        return digest("subscription:phone:"+phone.replaceFirst("^\\+?86(?=1[0-9]{10}$)",""));
    }
    boolean available(String actor,String tenant,String campaign,Instant now){
        if(actor==null)return false;
        // A late receipt on a voided quote never delivered an offer. Normal purchases still
        // count after refund or self-closure. A paid trial is not a formal purchase.
        var previous=jdbc.queryForObject("""
                SELECT COUNT(*) FROM billing_order o LEFT JOIN billing_checkout k ON k.order_id=o.id
                LEFT JOIN billing_contract_quote q ON q.id=o.id
                WHERE o.type<>'POINT_RECHARGE' AND o.paid_at IS NOT NULL
                  AND NOT (o.cancellation_requested_at IS NOT NULL
                           AND COALESCE(q.status,'') IN ('VOID_REVIEW','VOID_REFUND','REFUNDED'))
                  AND (k.actor_user_id=? OR q.buyer_id=? OR q.new_team_owner_id=? OR o.tenant_id=?
                       OR EXISTS (SELECT 1 FROM account_closure c JOIN sys_user u ON u.phone=c.closed_phone
                            WHERE c.status='COMPLETED' AND c.user_id=k.actor_user_id AND u.id=?))
                  AND (COALESCE(q.term,'MONTH')<>'TRIAL' OR ?='TRIAL_7D')
                """,Integer.class,actor,actor,actor,tenant,actor,campaign);
        if(previous!=0)return false;
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM billing_offer_claim c LEFT JOIN billing_order o ON o.id=c.quote_id
                WHERE (c.subject_key=? OR c.actor_id=?) AND c.campaign=?
                AND (c.redeemed_at IS NOT NULL OR o.paid_at IS NOT NULL OR o.status='PENDING_PAY'
                    OR (o.id IS NULL AND c.tenant_id<>? AND c.reserved_until>?))
                """,Integer.class,subject(actor),actor,campaign,tenant,Timestamp.from(now))==0;
    }
    void bind(String tenant,String actor,String quote,String campaign,Instant expires,Instant now){
        jdbc.update("UPDATE billing_contract_quote SET buyer_id=?,offer_campaign=? WHERE id=? AND tenant_id=?",actor,campaign,quote,tenant);
        if(campaign==null)return;
        String key=subject(actor);
        jdbc.update("""
                DELETE FROM billing_offer_claim WHERE subject_key=? AND campaign=? AND redeemed_at IS NULL AND
                ((NOT EXISTS(SELECT 1 FROM billing_order o WHERE o.id=billing_offer_claim.quote_id)
                  AND (tenant_id=? OR reserved_until<=?)) OR EXISTS(SELECT 1 FROM billing_order o
                  WHERE o.id=billing_offer_claim.quote_id AND o.status='CLOSED' AND o.paid_at IS NULL))
                """,key,campaign,tenant,Timestamp.from(now));
        jdbc.update("""
            INSERT INTO billing_offer_claim(subject_key,campaign,actor_id,tenant_id,quote_id,reserved_until)
            VALUES(?,?,?,?,?,?)
            """,key,campaign,actor,tenant,quote,Timestamp.from(expires));
    }
    void verify(String tenant,String id,String actor) {
        var valid=jdbc.queryForList("""
                SELECT q.id FROM billing_contract_quote q
                JOIN tenant_member m ON m.tenant_id=q.tenant_id AND m.user_id=q.buyer_id
                LEFT JOIN billing_offer_claim c ON c.quote_id=q.id AND c.campaign=q.offer_campaign
                WHERE q.tenant_id=? AND q.id=? AND m.member_role='OWNER' AND m.status='ACTIVE'
                AND q.buyer_id=COALESCE(?,q.buyer_id)
                AND (q.offer_campaign IS NULL OR (c.actor_id=q.buyer_id AND c.redeemed_at IS NULL))
                """,String.class,tenant,id,actor);
        if(valid.isEmpty())throw new BizException(409,"购买人或优惠资格已变化，请重新报价");
    }
    void releaseVoided(String id){
        jdbc.update("DELETE FROM billing_offer_claim WHERE quote_id=? AND redeemed_at IS NULL",id);
    }
    void redeem(String id){
        jdbc.update("UPDATE billing_offer_claim SET redeemed_at=? WHERE quote_id=? AND redeemed_at IS NULL",Timestamp.from(Instant.now()),id);
    }
}
