package com.lynx.ad.modules.agentops.api;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.agentops.application.OptimizationRules;
import com.lynx.ad.modules.agentops.infrastructure.OptimizationExecutionGateway;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
final class MonitoringTickets {
    private static final DefaultRedisScript<Long> CONSUME = new DefaultRedisScript<>(
        "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",Long.class);
    private final StringRedisTemplate redis;
    private final OptimizationExecutionGateway gateway;
    MonitoringTickets(StringRedisTemplate redis,OptimizationExecutionGateway gateway){
        this.redis=redis;
        this.gateway=gateway;
    }

    String scope(String plan,String operation){
        String tenant=TenantContext.requireTenantId().value();
        var p=gateway.rulePlan(tenant,plan);
        gateway.requireRuleOperator(p);
        return String.join(":",tenant,TenantContext.userId().value(),p.accountId().value(),plan,operation);
    }

    static String amounts(OptimizationRules rules){
        if(rules==null)return "";
        rules.validate();
        return rules.protectionAction()+":"+rules.runawayAction()+":"+rules.runawayMinutes()+":"+List.of(rules.roiFloor(),rules.spendReminder(),
            rules.spendProtection(),rules.runawaySpend(),rules.maxAddition(),rules.dailyAddition())
            .stream().map(v->v.movePointRight(2).longValueExact()).toList();
    }

    String issue(String scope){
        String token=UUID.randomUUID().toString();
        redis.opsForValue().set("monitor:confirm:"+token,scope,Duration.ofSeconds(90));
        return token;
    }
    void consume(String token,String scope){
        if(token==null || token.length()!=36 ||
            !Long.valueOf(1).equals(redis.execute(CONSUME,List.of("monitor:confirm:"+token),scope)))
            throw new BizException(1804,"确认已过期、已使用或内容已变化，请重新核对");
    }
}
