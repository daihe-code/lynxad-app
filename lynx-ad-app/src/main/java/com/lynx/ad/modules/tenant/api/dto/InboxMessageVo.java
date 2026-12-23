package com.lynx.ad.modules.tenant.api.dto;

import java.time.Instant;
import com.lynx.ad.modules.agentops.application.OptimizationInboxAdvice.Decision;
import com.lynx.ad.modules.tenant.domain.model.InboxResult;

public record InboxMessageVo(
        String id, String title, String body, String bizType, String bizId, boolean unread, Instant sentAt,
        InboxResult result, Decision decision) {
    public InboxMessageVo(String id, String title, String body, String bizType, String bizId, boolean unread,
                          Instant sentAt, InboxResult result) {
        this(id, title, body, bizType, bizId, unread, sentAt, result, null);
    }
}
