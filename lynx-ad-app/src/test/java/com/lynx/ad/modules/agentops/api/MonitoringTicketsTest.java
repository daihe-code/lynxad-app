package com.lynx.ad.modules.agentops.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.agentops.application.OptimizationRules;
import com.lynx.ad.modules.agentops.infrastructure.OptimizationExecutionGateway;
import com.lynx.ad.modules.delivery.domain.model.AdPlan;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

class MonitoringTicketsTest {
    final StringRedisTemplate redis=mock(StringRedisTemplate.class);
    final OptimizationExecutionGateway gateway=mock(OptimizationExecutionGateway.class);
    final MonitoringTickets tickets=new MonitoringTickets(redis,gateway);

    private void actor(String user) {
        TenantContext.set(new TenantPrincipal(new UserId(user),Optional.of(new TenantId("t")),
                Optional.of(MemberRole.OWNER),SysRole.USER,Optional.empty()));
    }
    @AfterEach void clear(){TenantContext.clear();}

    @Test void operatorPlanAndAccountAreCheckedForEveryUse(){
        var plan=mock(AdPlan.class);
        when(gateway.rulePlan(eq("t"),anyString())).thenReturn(plan);
        when(plan.accountId()).thenReturn(new AccountId("a"));
        actor("first");
        var scope=tickets.scope("plan","edit");
        assertNotEquals(scope,tickets.scope("another","edit"));
        assertNotEquals(scope,tickets.scope("plan","resume"));
        actor("second");
        assertNotEquals(scope,tickets.scope("plan","edit"));
        verify(gateway,times(4)).requireRuleOperator(plan);
        doThrow(new BizException(403,"只读")).when(gateway).requireRuleOperator(plan);
        assertThrows(BizException.class,()->tickets.scope("plan","edit"));
        verifyNoInteractions(redis);
    }

    @Test @SuppressWarnings({"unchecked","rawtypes"})
    void expiresAndCannotBeConsumedTwice(){
        ValueOperations<String,String> ops=mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        String token=tickets.issue("scope");
        String key="monitor:confirm:"+token;
        verify(ops).set(key,"scope",Duration.ofSeconds(90));
        when(redis.execute(any(RedisScript.class),eq(List.of(key)),eq("scope"))).thenReturn(1L,0L);
        tickets.consume(token,"scope");
        assertEquals(1804,assertThrows(BizException.class,()->tickets.consume(token,"scope")).code());
        assertThrows(BizException.class,()->tickets.consume(token,"changed"));
        assertThrows(BizException.class,()->tickets.consume(null,"scope"));
    }
    private static String binding(String amount){
        var one=BigDecimal.ONE;
        return MonitoringTickets.amounts(new OptimizationRules(one,one,new BigDecimal(amount),
                OptimizationRules.CONFIRM,5,one,one,one));
    }
    @Test void normalizesExactAmountsButDoesNotAcceptAnExtraCent(){
        assertEquals(binding("12"),binding("12.00"));
        assertNotEquals(binding("12"),binding("12.01"));
    }
}
