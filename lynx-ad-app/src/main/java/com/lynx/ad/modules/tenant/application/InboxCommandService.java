package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.domain.Ids.NotificationId;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.RequestMeta;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.agentops.application.OptimizationInboxNotice;
import com.lynx.ad.modules.agentops.application.OptimizationInboxAdvice;
import com.lynx.ad.modules.audit.application.AuditRecorder;
import com.lynx.ad.modules.audit.application.SuccessAuditCommand;
import com.lynx.ad.modules.audit.domain.model.AuditActionType;
import com.lynx.ad.modules.tenant.api.dto.InboxMessageVo;
import com.lynx.ad.modules.tenant.domain.model.BizRef;
import com.lynx.ad.modules.tenant.domain.model.InboxMessage;
import com.lynx.ad.modules.tenant.domain.port.InboxMessageRepository;
import java.util.List;
import java.util.Set;
import java.time.Instant;
import static com.lynx.ad.modules.billing.application.BillingExpiryReminders.*;
import org.springframework.stereotype.Service;

@Service
public class InboxCommandService {

    private final InboxMessageRepository repository;
    private final AuditRecorder auditRecorder;
    private InboxDeliveryJob deliveries;
    private OptimizationInboxAdvice advice;
    @org.springframework.beans.factory.annotation.Autowired public void inboxAdvice(OptimizationInboxAdvice value){advice=value;}
    @org.springframework.beans.factory.annotation.Autowired public void deliveryJob(InboxDeliveryJob value){deliveries=value;}
    private AccountClosureInbox closureInbox;
    @org.springframework.beans.factory.annotation.Autowired public void closureInbox(AccountClosureInbox value){closureInbox=value;}
    private WorkspaceAccess workspace;
    @org.springframework.beans.factory.annotation.Autowired public void workspaceAccess(WorkspaceAccess value){workspace=value;}
    private static final Set<String> BILLING_NOTICES=Set.of(PLAN_NOTICE,POINT_NOTICE);

    public InboxCommandService(InboxMessageRepository repository, AuditRecorder auditRecorder) {
        this.repository = repository;
        this.auditRecorder = auditRecorder;
    }

    public void post(TenantId tenantId, String title, String body, BizRef ref) {
        repository.save(InboxMessage.post(tenantId, title, body, ref));
        String label = title == null ? "系统通知" : (title.length() > 32 ? title.substring(0, 32) : title);
        auditRecorder.record(new SuccessAuditCommand(
                tenantId,
                null,
                "系统",
                AuditActionType.SYSTEM_NOTICE,
                "INBOX",
                null,
                label,
                RequestMeta.ip().orElse(null),
                null,
                RequestMeta.userAgent().orElse(null),
                null));
    }

    public void markRead(TenantId tenantId, NotificationId id, UserId reader) {
        if (id.value().startsWith("closure:")) {
            if (closureInbox==null || closureInbox.markRead(tenantId.value(),reader.value(),id.value().substring(8))==0)
                throw new BizException(1001,"通知不存在");
            return;
        }
        InboxMessage msg = repository.findById(tenantId, id).orElseThrow(() -> new BizException(1001, "通知不存在"));
        if(hiddenReminder(msg,hiddenReminders(tenantId)))throw new BizException(1001,"通知不存在");
        msg.markRead();
        repository.save(msg);
    }

    public List<InboxMessageVo> list(TenantId tenantId) {
        if(deliveries!=null)deliveries.recover(tenantId);
        var hidden=hiddenReminders(tenantId);
        var inbox = repository.listByTenant(tenantId);
        var decisions = advice != null && inbox.stream().anyMatch(m -> m.ref()!=null && "OPTIMIZATION_ADVICE".equals(m.ref().bizType()))
                ? advice.decisions(tenantId.value()) : java.util.Map.<String, OptimizationInboxAdvice.Decision>of();
        var messages = inbox.stream()
                .filter(m -> !isCollectionNotice(m)&&!hiddenReminder(m,hidden))
                .map(m -> {
                    var ref=m.ref();
                    var type=ref==null?null:ref.bizType();
                    var copy=OptimizationInboxNotice.display(type,m.title(),m.body());
                    return new InboxMessageVo(m.id().value(),copy.title(),copy.body(),type,ref==null?null:ref.bizId(),
                            m.unread(),m.sentAt(),ref==null?null:ref.result(),decisions.get(m.id().value()));
                })
                .toList();
        if (closureInbox==null || TenantContext.current().isEmpty()) return messages;
        return java.util.stream.Stream.concat(closureInbox.list(tenantId.value(),
                        TenantContext.userId().value()).stream(),messages.stream())
                .sorted(java.util.Comparator.comparing(InboxMessageVo::sentAt).reversed()).toList();
    }

    private Set<String> hiddenReminders(TenantId tenant) {
        if(workspace==null||TenantContext.tenantId().filter(tenant::equals).isEmpty())return BILLING_NOTICES;
        try {
            var member=workspace.current();
            if(member.role()==MemberRole.OWNER)return Set.of();
            if(member.roles().contains(MemberRole.FINANCE))return Set.of(PLAN_NOTICE);
        } catch(BizException revoked){/* Expired or revoked membership cannot see billing reminders. */}
        return BILLING_NOTICES;
    }

    private static boolean hiddenReminder(InboxMessage message,Set<String> hidden){
        return message.ref()!=null&&message.ref().bizType()!=null&&hidden.contains(message.ref().bizType());
    }

    private static boolean isCollectionNotice(InboxMessage message) {
        if (message.ref() == null) return false;
        String type = message.ref().bizType();
        // Historical collection and authorization recovery messages share this type.
        return "OPTIMIZATION_ERROR".equals(type)
                || ("OPTIMIZATION_RECOVERED".equals(type) && "盯盘采集已恢复".equals(message.title()));
    }

    public int markAllRead(TenantId tenantId, Instant before) {
        Instant now = Instant.now();
        Instant boundary = before == null || before.isAfter(now) ? now : before;
        var hidden=hiddenReminders(tenantId);
        int count=hidden.equals(BILLING_NOTICES)?repository.markAllRead(tenantId,boundary):repository.markAllRead(tenantId,boundary,hidden);
        if (closureInbox!=null && TenantContext.current().isPresent())
            count += closureInbox.markAllRead(tenantId.value(),TenantContext.userId().value(),boundary);
        return count;
    }
}
