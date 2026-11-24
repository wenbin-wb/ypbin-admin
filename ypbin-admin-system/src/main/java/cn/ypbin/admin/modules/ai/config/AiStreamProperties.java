/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.ai.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 流式与匿名问答的超时配置。
 *
 * <p>背景：SSE 使用 {@code new SseEmitter(0L)} 表示「永不超时」，模型侧挂起时连接会一直占用；
 * 匿名分享/挂件问答的 {@code .block()} 没有任何截止时间，上游卡住时请求线程被无限期占用。
 * 两项都需要可配置的硬上限，且上限必须大于正常回答的最长时长，故不写死在代码里。</p>
 *
 * @author wenbin
 * @since 2026-11-24
 */
@Getter
@Setter
@ConfigurationProperties(prefix = AiStreamProperties.PREFIX)
public class AiStreamProperties {

    public static final String PREFIX = "ypbin.admin.ai.stream";

    /** SSE 连接最长保持时间（毫秒），默认 10 分钟；{@code <=0} 表示不超时（与旧行为一致）。 */
    private long sseTimeoutMs = Duration.ofMinutes(10).toMillis();

    /** 匿名分享/挂件同步问答的最长等待（毫秒），默认 60 秒；{@code <=0} 表示不设上限。 */
    private long anonBlockTimeoutMs = Duration.ofMinutes(1).toMillis();
}
