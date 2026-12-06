package com.lynx.ad.common.security;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.exception.BizException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.Mac;
import java.security.MessageDigest;
import java.util.HexFormat;
import com.lynx.ad.modules.tenant.domain.port.UserRepository;
import com.lynx.ad.modules.tenant.domain.model.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private final LynxAdProperties properties;
    private final UserRepository users;
    private com.lynx.ad.modules.tenant.application.WorkspaceAccess memberships;

    @Autowired public void memberships(com.lynx.ad.modules.tenant.application.WorkspaceAccess value) { memberships = value; }

    public JwtService(LynxAdProperties properties) {
        this(properties, null);
    }

    @Autowired
    public JwtService(LynxAdProperties properties, UserRepository users) {
        this.properties = properties;
        this.users = users;
    }

    public String issue(UserId userId, Optional<TenantId> tenantId, MemberRole memberRole, SysRole sysRole) {
        return issue(userId, tenantId, memberRole, sysRole,
                sysRole == SysRole.USER ? credentialVersion(userId) : null, null,false);
    }

    public String issueForUser(User user, Optional<TenantId> tenantId, MemberRole memberRole) {
        // Bind login to the exact credential that was authenticated, even if a reset races with issuance.
        return issue(user.id(), tenantId, memberRole, SysRole.USER, credentialVersion(user), null,false);
    }

    /** Only the SMS login command calls this after consuming the login challenge. */
    public String issueForSmsLogin(User user, Optional<TenantId> tenantId, MemberRole memberRole, Instant smsVerifiedAt) {
        return issue(user.id(), tenantId, memberRole, SysRole.USER, credentialVersion(user), smsVerifiedAt,false);
    }

    public String issueForWorkspaceAftercare(User user,TenantId tenant,Instant smsVerifiedAt) {
        return issue(user.id(),Optional.of(tenant),MemberRole.OWNER,SysRole.USER,credentialVersion(user),smsVerifiedAt,true);
    }

    private String issue(UserId userId, Optional<TenantId> tenantId, MemberRole memberRole, SysRole sysRole, String version, Instant smsVerifiedAt,boolean aftercare) {
        Instant now = Instant.now();
        var builder = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(userId.value())
                .claim("srole", sysRole.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(aftercare?300:properties.getJwt().getTtlSec())))
                .signWith(key());
        tenantId.ifPresent(id -> builder.claim("tid", id.value()));
        if (memberRole != null) {
            builder.claim("mrole", memberRole.name());
        }
        if (sysRole == SysRole.USER) {
            builder.claim("cv", version);
            if (smsVerifiedAt != null) builder.claim("sms_login_at", smsVerifiedAt.getEpochSecond());
            if(aftercare)builder.claim("workspace_aftercare",true);
            if (memberships != null) tenantId.ifPresent(id -> builder.claim("mid", aftercare
                    ? memberships.sessionMembershipForAftercare(id.value(),userId.value()).id()
                    : memberships.sessionMembership(id.value(),userId.value()).id()));
        }
        return builder.compact();
    }

    public TenantPrincipal parse(String token) {
        return parse(token,false,false);
    }

    TenantPrincipal parseForWorkspaceAftercare(String token,boolean selfClosure) {return parse(token,true,selfClosure);}

    private TenantPrincipal parse(String token,boolean aftercare,boolean selfClosure) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            UserId userId = new UserId(claims.getSubject());
            Optional<TenantId> tenantId = Optional.ofNullable(claims.get("tid", String.class)).map(TenantId::new);
            Optional<MemberRole> memberRole = Optional.ofNullable(claims.get("mrole", String.class)).map(MemberRole::valueOf);
            SysRole sysRole = SysRole.valueOf(Optional.ofNullable(claims.get("srole", String.class)).orElse(SysRole.USER.name()));
            Optional<TenantPrincipal.SmsLoginVerification> smsLogin = Optional.empty();
            if (sysRole == SysRole.USER) {
                if(Boolean.TRUE.equals(claims.get("workspace_aftercare",Boolean.class))&&!selfClosure)throw new BizException(401,"该会话仅可用于注销后续处理");
                String version = claims.get("cv", String.class);
                if (version == null || !MessageDigest.isEqual(version.getBytes(StandardCharsets.UTF_8),
                        credentialVersion(userId).getBytes(StandardCharsets.UTF_8))) {
                    throw new BizException(401, "未登录");
                }
                if (memberships != null && tenantId.isPresent()) {
                    var membership = aftercare
                            ? memberships.sessionMembershipForAftercare(tenantId.get().value(),userId.value())
                            : memberships.sessionMembership(tenantId.get().value(), userId.value());
                    String issuedMembership = claims.get("mid", String.class);
                    if (issuedMembership != null ? !issuedMembership.equals(membership.id()) : membership.previouslyLeft())
                        throw new BizException(401, "工作空间会话已失效，请重新登录");
                }
                var verified = claims.get("sms_login_at", Long.class);
                if (verified != null) smsLogin = Optional.of(new TenantPrincipal.SmsLoginVerification(Instant.ofEpochSecond(verified),version));
            }
            Optional<String> sessionId = Optional.ofNullable(claims.getId());
            return new TenantPrincipal(userId, tenantId, memberRole, sysRole, sessionId, smsLogin);
        } catch (Exception ex) {
            throw new BizException(401, "未登录");
        }
    }

    /** Recheck the signed proof while the caller holds the account lock. */
    public boolean matchesCurrentSmsLogin(TenantPrincipal actor, Instant now) {
        if (actor.recentSmsLoginUntil(now).isEmpty()) return false;
        String signed = actor.smsLoginVerification().orElseThrow().credentialVersion();
        return MessageDigest.isEqual(signed.getBytes(StandardCharsets.UTF_8),
                credentialVersion(actor.userId()).getBytes(StandardCharsets.UTF_8));
    }

    private String credentialVersion(UserId userId) {
        if (users == null) {
            throw new BizException(401, "未登录");
        }
        return credentialVersion(users.findById(userId).orElseThrow(() -> new BizException(401, "未登录")));
    }

    private String credentialVersion(User user) {
        if (!user.isActive()) throw new BizException(401, "未登录");
        try {
            // Bind sessions to the durable credential without exposing its password hash in the JWT.
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key().getEncoded(), "HmacSHA256"));
            String credential = user.id().value() + ":" + Optional.ofNullable(user.passwordHash()).orElse("");
            if (user.sessionVersion() > 0) credential += ":" + user.sessionVersion();
            return HexFormat.of().formatHex(mac.doFinal(credential.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to bind session credential", ex);
        }
    }

    private SecretKey key() {
        byte[] bytes = properties.getJwt().getSecret().getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            byte[] padded = new byte[32];
            System.arraycopy(bytes, 0, padded, 0, bytes.length);
            bytes = padded;
        }
        return Keys.hmacShaKeyFor(bytes);
    }
}
