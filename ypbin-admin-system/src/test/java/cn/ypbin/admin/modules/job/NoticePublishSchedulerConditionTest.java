/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 公告本地调度与 XXL-JOB 的互斥门禁：XXL-JOB 关闭（默认）时本地调度生效，开启时让位。
 *
 * @author wenbin
 * @since 2026-11-24
 */
class NoticePublishSchedulerConditionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(NoticePublishScheduler.class)
        .withBean(NoticePublishJob.class, () -> mock(NoticePublishJob.class));

    @Test
    void activeWhenXxlJobDisabledByDefault() {
        runner.run(ctx -> assertThat(ctx).hasSingleBean(NoticePublishScheduler.class));
    }

    @Test
    void inactiveWhenXxlJobEnabled() {
        runner.withPropertyValues("ypbin.xxl-job.enabled=true")
            .run(ctx -> assertThat(ctx).doesNotHaveBean(NoticePublishScheduler.class));
    }
}
