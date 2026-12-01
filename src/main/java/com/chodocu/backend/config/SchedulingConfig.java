package com.chodocu.backend.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Bật các job nền (xem {@link com.chodocu.backend.service.MaintenanceJobs}).
 *
 * - Tắt bằng app.jobs.enabled=false (test tích hợp tắt để tự gọi job thủ công).
 * - Job chạy trên một luồng riêng, không dùng chung scheduler của WebSocket broker
 *   (và không đăng ký thêm bean TaskScheduler để tránh nhập nhằng với messageBrokerTaskScheduler).
 */
@Slf4j
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig implements SchedulingConfigurer, DisposableBean {

    private final ThreadPoolTaskScheduler jobScheduler;

    public SchedulingConfig() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("chodocu-job-");
        scheduler.setErrorHandler(t -> log.error("Job nền gặp lỗi", t));
        scheduler.initialize();
        this.jobScheduler = scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(jobScheduler);
    }

    @Override
    public void destroy() {
        jobScheduler.shutdown();
    }
}
