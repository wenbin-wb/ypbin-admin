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

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 公告定时发布与投递扫描的本地调度（没有 XXL-JOB 时的默认触发方式）。
 *
 * <p>背景：公告的发布与投递只有 {@code @XxlJob("noticePublishScan")} 一个触发点，而部署模板把
 * {@code ypbin.xxl-job.enabled} 默认设为 {@code false}——单体部署下定时公告永不发布、通知永久
 * PENDING 且没有任何告警。本调度在 XXL-JOB 关闭时补上同一套扫描逻辑；开启 XXL-JOB 的部署由调度中心
 * 触发，本类自动退让，避免两边同时扫描（重复执行是安全的：发布用 {@code publish_version} 做 CAS、
 * 投递用记录状态抢占，但没必要浪费一轮扫描）。</p>
 *
 * <p>触发周期默认每分钟一次，可用 {@code ypbin.admin.notice-publish-scan-cron} 覆盖。</p>
 *
 * <p>注意：{@code ypbin.xxl-job.enabled} 若被设为空串，Spring 的条件匹配会把本调度与执行器都视为关闭；
 * 部署模板请显式写 {@code true} / {@code false}。</p>
 *
 * @author wenbin
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ypbin.xxl-job", name = "enabled", havingValue = "false",
    matchIfMissing = true)
public class NoticePublishScheduler {

    private static final Logger log = LoggerFactory.getLogger(NoticePublishScheduler.class);

    private final NoticePublishJob noticePublishJob;

    /** 复用 XXL-JOB 任务的扫描逻辑（到期待发布公告 + 恢复滞留投递 + 派发待投递）。 */
    @Scheduled(cron = "${ypbin.admin.notice-publish-scan-cron:0 * * * * ?}")
    public void scan() {
        try {
            noticePublishJob.execute();
        } catch (Exception e) {
            // 定时任务异常不能逃逸到调度线程（会让后续触发停摆），但必须可见
            log.error("公告定时扫描失败，将在下一个周期重试", e);
        }
    }
}
