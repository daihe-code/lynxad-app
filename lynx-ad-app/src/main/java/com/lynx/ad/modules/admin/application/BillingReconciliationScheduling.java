package com.lynx.ad.modules.admin.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(prefix="lynx.ad.billing.reconciliation",name="enabled",havingValue="true")
class BillingReconciliationScheduling {
    @Bean(defaultCandidate=false)
    ThreadPoolTaskScheduler billingReconciliationScheduler(){
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("billing-reconciliation-");
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
