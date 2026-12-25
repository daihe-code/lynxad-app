package com.lynx.ad.modules.tenant.domain.model;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.exception.DomainException;
import com.lynx.ad.common.security.MemberRole;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class Tenant {

    private final TenantId id;
    private final String name;
    private final String status;
    private final List<TenantMember> members;

    public Tenant(TenantId id, String name, String status, List<TenantMember> members) {
        this.id = id;
        this.name = name;
        this.status = status;
        this.members = members == null ? List.of() : List.copyOf(members);
    }

    public static Tenant createForFirstOnboarding(UserId ownerId, String companyName) {
        if (companyName == null || companyName.isBlank()) {
            throw new DomainException(1001, "公司名称不能为空");
        }
        return new Tenant(new TenantId(UUID.randomUUID().toString()), companyName.trim(), "ACTIVE",
                List.of(new TenantMember(ownerId, MemberRole.OWNER, Instant.now())));
    }

    public Optional<TenantMember> memberOf(UserId userId) {
        return members.stream().filter(m -> m.userId().equals(userId)).findFirst();
    }

    public List<TenantMember> members() {
        return members;
    }

    public TenantId id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String status() {
        return status;
    }
}
