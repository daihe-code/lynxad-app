package com.lynx.ad.modules.tenant.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.AbstractLambdaWrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.lynx.ad.common.domain.Ids.NotificationId;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.tenant.domain.model.BizRef;
import com.lynx.ad.modules.tenant.domain.model.InboxMessage;
import com.lynx.ad.modules.tenant.domain.port.InboxMessageRepository;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.time.Instant;
import static com.lynx.ad.modules.billing.application.BillingExpiryReminders.*;
import org.springframework.stereotype.Repository;

@Repository
public class MpInboxMessageRepository implements InboxMessageRepository {

    private final NotificationMapper mapper;

    public MpInboxMessageRepository(NotificationMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void save(InboxMessage msg) {
        NotificationPo po = mapper.selectById(msg.id().value());
        boolean insert = po == null;
        if (insert) {
            po = new NotificationPo();
            po.setId(msg.id().value());
            po.setTenantId(msg.tenantId().value());
            po.setChannel("INBOX");
            po.setSentAt(msg.sentAt());
        }
        po.setTitle(msg.title());
        po.setBody(msg.body());
        if (msg.ref() != null) {
            po.setBizType(msg.ref().bizType());
            po.setBizId(msg.ref().bizId());
            po.setResultJson(InboxResultJson.write(msg.ref().result()));
        }
        po.setReadAt(msg.readAt());
        if (insert) {
            mapper.insert(po);
        } else {
            mapper.updateById(po);
        }
    }

    @Override
    public List<InboxMessage> listByTenant(TenantId id) {
        var query = new LambdaQueryWrapper<NotificationPo>()
                        .eq(NotificationPo::getTenantId, id.value())
                        .eq(NotificationPo::getChannel, "INBOX")
                        .orderByDesc(NotificationPo::getSentAt);
        scopeRemakes(query, id);
        return mapper.selectList(query)
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public Optional<InboxMessage> findById(TenantId tenantId, NotificationId id) {
        var query = new LambdaQueryWrapper<NotificationPo>().eq(NotificationPo::getId, id.value())
                .eq(NotificationPo::getTenantId, tenantId.value()).eq(NotificationPo::getChannel, "INBOX");
        scopeRemakes(query, tenantId);
        return Optional.ofNullable(mapper.selectOne(query)).map(this::toDomain);
    }

    @Override
    public int markAllRead(TenantId tenantId, Instant before) {
        return markAllRead(tenantId,before,Set.of(PLAN_NOTICE,POINT_NOTICE,LOW_NOTICE,AUTH_NOTICE));
    }

    @Override
    public int markAllRead(TenantId tenantId, Instant before, Set<String> hiddenTypes) {
        var query=new LambdaUpdateWrapper<NotificationPo>()
                .eq(NotificationPo::getTenantId, tenantId.value()).eq(NotificationPo::getChannel, "INBOX")
                .isNull(NotificationPo::getReadAt).le(NotificationPo::getSentAt, before)
                .set(NotificationPo::getReadAt, Instant.now());
        if(!hiddenTypes.isEmpty())query.and(q->q.isNull(NotificationPo::getBizType).or().notIn(NotificationPo::getBizType,hiddenTypes));
        scopeRemakes(query, tenantId);
        return mapper.update(null,query);
    }

    // Remakes are private to their creator even for owners. Apply the same binding restriction
    // as VideoRemakeService.owned to listing, individual reads and the bulk read update.
    private static void scopeRemakes(AbstractLambdaWrapper<NotificationPo, ?> query, TenantId tenant) {
        query.and(q -> {
            q.isNull(NotificationPo::getBizType).or().notIn(NotificationPo::getBizType,
                    "VIDEO_REMAKE_COMPLETED", "VIDEO_REMAKE_FAILED");
            if (TenantContext.tenantId().filter(tenant::equals).isEmpty()) return;
            var role = TenantContext.require().memberRole().orElse(null);
            if (role == null || role == MemberRole.VIEWER || role == MemberRole.FINANCE) return;
            String binding = role == MemberRole.OWNER ? "" :
                    " AND binding_id IN (SELECT id FROM ad_account_binding WHERE tenant_id={0} AND bound_user_id={1})";
            q.or().apply("biz_id IN (SELECT id FROM creative_video_remake WHERE tenant_id={0} AND actor_id={1}"
                    + binding + ")", tenant.value(), TenantContext.userId().value());
        });
    }

    private InboxMessage toDomain(NotificationPo po) {
        return new InboxMessage(
                new NotificationId(po.getId()),
                new TenantId(po.getTenantId()),
                po.getTitle(),
                po.getBody(),
                new BizRef(po.getBizType(), po.getBizId(), InboxResultJson.read(po.getResultJson())),
                po.getReadAt(),
                po.getSentAt());
    }
}
