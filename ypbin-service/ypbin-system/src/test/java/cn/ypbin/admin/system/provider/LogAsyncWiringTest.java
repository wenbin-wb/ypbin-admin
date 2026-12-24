/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.system.provider;

import static org.assertj.core.api.Assertions.assertThat;

import cn.ypbin.starter.log.autoconfigure.LogExecutorHolder;
import cn.ypbin.starter.log.autoconfigure.LogAutoConfiguration;
import cn.ypbin.starter.log.dao.LogDao;
import cn.ypbin.starter.log.event.LogEvent;
import cn.ypbin.starter.log.event.LogEventListener;
import cn.ypbin.starter.log.model.LogRecord;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 异步落库装配测试：证明 starter 的 {@code LogEventListener} 真的提交到 log 模块自管的
 * 有界执行器（{@code ypbin-log-*} 线程），而不是在调用线程同步落库。
 *
 * <p>starter 4.5.0 起 {@code LogEventListener} 不再依赖宿主的 {@code @EnableAsync}，而是提交到
 * log 模块自管的 {@code LogExecutorHolder}（线程名 {@code ypbin-log-*}）。本测试不依赖"注解存在"这种间接证据，
 * 而是实地量线程名：落库回调必须跑在 starter 的 {@code ypbin-log-*} 线程上，且不是调用线程。</p>
 *
 * @author wenbin
 * @since 2026-09-16
 */
class LogAsyncWiringTest {

    @Test
    void logPersistenceShouldRunOnStarterAsyncExecutorInsteadOfCallerThread() {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> persistThread = new AtomicReference<>();
        LogDao recordingDao = logRecord -> {
            persistThread.set(Thread.currentThread().getName());
            done.countDown();
        };

        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(LogAutoConfiguration.class))
            .withBean(LogDao.class, () -> recordingDao)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(LogExecutorHolder.class);
                LogEventListener listener = context.getBean(LogEventListener.class);

                String callerThread = Thread.currentThread().getName();
                listener.onLogEvent(new LogEvent(new LogRecord()));

                // 虚拟线程模式下任务在新线程执行，主线程立即返回：不阻塞即为"没占用业务线程"
                assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(persistThread.get())
                    .isNotEqualTo(callerThread)
                    .startsWith("ypbin-log-");
            });
    }
}
