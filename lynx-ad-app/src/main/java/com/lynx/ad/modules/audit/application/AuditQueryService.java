package com.lynx.ad.modules.audit.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.audit.api.dto.AuditPageVo;
import com.lynx.ad.modules.audit.api.dto.AuditRecordVo;
import com.lynx.ad.modules.audit.domain.model.AuditActionType;
import com.lynx.ad.modules.audit.domain.port.AuditRecordRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class AuditQueryService {

    private final AuditRecordRepository repository;

    public AuditQueryService(AuditRecordRepository repository) {
        this.repository = repository;
    }

    public AuditPageVo page(String actionType, String from, String to, String q, int pageNum, int pageSize) {
        TenantId tenantId = TenantContext.tenantId().orElseThrow(() -> new BizException(1602, "未开通公司，不能查看操作日志"));
        if (pageNum < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(1603, "分页或时间范围不合法");
        }
        Instant fromTs = parseTime(from);
        Instant toTs = parseTime(to);
        if (fromTs != null && toTs != null && fromTs.isAfter(toTs)) {
            throw new BizException(1603, "分页或时间范围不合法");
        }
        AuditActionType type = parseType(actionType);
        int offset = (pageNum - 1) * pageSize;
        AuditRecordRepository.Page page = repository.pageByTenant(tenantId, type, fromTs, toTs, q, offset, pageSize);
        List<AuditRecordVo> list = page.records().stream()
                .map(r -> new AuditRecordVo(
                        r.id(),
                        r.createdAt(),
                        r.actorName(),
                        r.actionType().name(),
                        r.objectLabel(),
                        r.ipMasked(),
                        "GENERATION_TASK".equals(r.objectType()) ? "小灵" : null,
                        authority(r.objectType()),
                        r.result()))
                .toList();
        return new AuditPageVo(list, page.total(), pageNum, pageSize);
    }

    private static String authority(String type) {
        return switch (type == null ? "" : type) {
            case "VIEW_TEAM_PLANS" -> "团队管理查看权限";
            case "JOIN_SMS" -> "手机号、团队与角色专用验证";
            case "OFFER_OWNERSHIP", "CANCEL_OWNERSHIP" -> "团队所有者权限";
            case "ACCEPT_OWNERSHIP" -> "接收人本人确认";
            case "UPDATE_MEMBER", "DISABLE_MEMBER", "RESTORE_MEMBER", "REMOVE_MEMBER" -> "团队成员管理权限";
            case "STOP_ACCOUNT_SERVICE" -> "团队账户管理权限";
            case "ACCOUNT_HANDOFF" -> "账户交接权限";
            case "LEAVE_TEAM" -> "成员本人操作";
            case "GENERATION_TASK" -> "当前服务计费任务";
            case "OAUTH_ACCOUNT" -> "本人平台授权";
            case "USER" -> "本人身份验证";
            default -> null;
        };
    }

    private static Instant parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ex) {
            throw new BizException(1603, "分页或时间范围不合法");
        }
    }

    private static AuditActionType parseType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return AuditActionType.valueOf(raw);
        } catch (Exception ex) {
            throw new BizException(1603, "分页或时间范围不合法");
        }
    }
}
