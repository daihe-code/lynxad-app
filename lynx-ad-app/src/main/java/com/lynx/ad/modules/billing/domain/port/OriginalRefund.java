package com.lynx.ad.modules.billing.domain.port;

/** A full refund of one verified payment, never a new charge or a change to an entitlement. */
public final class OriginalRefund {
    private OriginalRefund() {}
    public record Request(String paymentId,String tradeNo,String refundId,int amountFen) {}
    public enum Status { NOT_FOUND, PROCESSING, SUCCEEDED, REVIEW }
    public record Result(Status status,String providerReference) {}
}
