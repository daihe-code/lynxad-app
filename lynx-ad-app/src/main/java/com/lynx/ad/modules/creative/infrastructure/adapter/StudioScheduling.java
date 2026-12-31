package com.lynx.ad.modules.creative.infrastructure.adapter;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
public class StudioScheduling {
    @Bean(defaultCandidate = false)
    public ThreadPoolTaskScheduler studioScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("creative-studio-");
        return scheduler;
    }
}
