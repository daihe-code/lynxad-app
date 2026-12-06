package com.lynx.ad.common.security;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import java.time.Instant;
import java.util.Optional;

public record TenantPrincipal(
        UserId userId,
        Optional<TenantId> tenantId,
        Optional<MemberRole> memberRole,
        SysRole sysRole,
        Optional<String> sessionId,
        Optional<SmsLoginVerification> smsLoginVerification) {

    public record SmsLoginVerification(Instant verifiedAt, String credentialVersion) {
        @Override public String toString() { return "SmsLoginVerification[verifiedAt=" + verifiedAt + "]"; }
    }

    public TenantPrincipal(UserId userId, Optional<TenantId> tenantId, Optional<MemberRole> memberRole,
                           SysRole sysRole, Optional<String> sessionId) {
        this(userId, tenantId, memberRole, sysRole, sessionId, Optional.empty());
    }

    public TenantPrincipal(UserId userId, Optional<TenantId> tenantId, Optional<MemberRole> memberRole, SysRole sysRole) {
        this(userId, tenantId, memberRole, sysRole, Optional.empty());
    }

    public TenantPrincipal withMemberRole(MemberRole role) {
        return new TenantPrincipal(userId, tenantId, Optional.of(role), sysRole, sessionId, smsLoginVerification);
    }

    public Optional<Instant> recentSmsLoginUntil(Instant now) {
        if (sysRole != SysRole.USER || sessionId.isEmpty()) return Optional.empty();
        return smsLoginVerification.map(SmsLoginVerification::verifiedAt)
                .filter(verified -> !verified.isAfter(now))
                .map(verified -> verified.plusSeconds(300))
                .filter(now::isBefore);
    }
}
