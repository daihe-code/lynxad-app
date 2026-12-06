package com.lynx.ad.modules.billing.domain.port;

/** A refund of one verified payment, never a new charge or a change to an entitlement. */
public final class OriginalRefund {
    private OriginalRefund() {}
    public record Request(String paymentId,String tradeNo,String refundId,int amountFen,int originalFen) {
        public Request(String paymentId,String tradeNo,String refundId,int amountFen) {
            this(paymentId,tradeNo,refundId,amountFen,amountFen);
        }
        public Request {
            if(amountFen<=0||originalFen<amountFen)throw new IllegalArgumentException("Invalid refund amount");
        }
    }
    public enum Status { NOT_FOUND, PROCESSING, SUCCEEDED, REVIEW }
    public record Result(Status status,String providerReference) {}
}
