package com.lynx.ad.modules.billing.application;

import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Durable queue and one immutable provider request number per captured payment. No provider call in a DB transaction. */
@Component
public class PaymentRefundWorker {
    private static final Logger log=LoggerFactory.getLogger(PaymentRefundWorker.class);
    private final JdbcTemplate jdbc;
    private final PaymentAfterSales cases;
    private final PaymentRefundGateway gateway;
    public PaymentRefundWorker(JdbcTemplate jdbc,PaymentAfterSales cases,PaymentRefundGateway gateway) {
        this.jdbc=jdbc;this.cases=cases;this.gateway=gateway;
    }

    @Scheduled(fixedDelayString="${lynx.ad.billing.refund-poll-ms:30000}")
    public void tick() {
        for(var channel:PayChannel.values()) {
            if(!gateway.enabled(channel))continue;
            var due=jdbc.queryForList("""
                    SELECT payment_id FROM billing_payment_receipt
                    WHERE status IN ('REFUND_QUEUED','REFUND_PROCESSING') AND channel=? AND next_check_at<=?
                    ORDER BY next_check_at,payment_id LIMIT 30
                    """,String.class,channel.name(),PaymentAfterSales.ts(Instant.now()));
            for(String id:due)try{process(id);}
            catch(RuntimeException ex){log.warn("Refund reconciliation deferred for payment {} ({})",id,ex.getClass().getSimpleName());}
        }
    }

    void process(String id) {
        var receipt=cases.claimRefund(id);
        if(receipt==null)return;
        var request=new OriginalRefund.Request(receipt.payment(),receipt.trade(),receipt.refund(),receipt.fen());
        var next=Instant.now().plusSeconds(Math.min(3600,60L*Math.max(1,receipt.attempt())));
        try {
            var result=receipt.attempt()==1?gateway.submit(receipt.channel(),request):gateway.query(receipt.channel(),request);
            if(result.status()==OriginalRefund.Status.NOT_FOUND)result=gateway.submit(receipt.channel(),request);
            switch(result.status()) {
                case SUCCEEDED -> cases.refundResult(receipt,"REFUNDED",result.providerReference(),null);
                case REVIEW -> cases.refundResult(receipt,"REFUND_REVIEW",result.providerReference(),null);
                default -> cases.refundResult(receipt,"REFUND_PROCESSING",result.providerReference(),next);
            }
        } catch(RuntimeException ex) {
            // Unknown outcome: the next attempt queries the original refund, never a fresh refund number.
            cases.refundResult(receipt,"REFUND_PROCESSING",null,next);
        }
    }
}
