/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.auth.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 短信验证码的 IP 维度限流配置。
 *
 * <p>背景：{@code @RateLimit(key = "#phone")} 只按手机号计数，同一来源 IP 轮换号码即可无限发码
 * （短信轰炸与费用消耗）。这里补一层 IP 维度窗口计数，与手机号维度叠加生效；
 * 计数存储用 starter 的 {@code RateLimiterStore}（Redis 实现时集群共享）。</p>
 *
 * @author wenbin
 * @since 2026-11-24
 */
@Getter
@Setter
@ConfigurationProperties(prefix = SmsLimitProperties.PREFIX)
public class SmsLimitProperties {

    public static final String PREFIX = "ypbin.admin.auth.sms";

    /** 同一 IP 在窗口内最多发码次数，默认 20；{@code <=0} 关闭 IP 维度限制（手机号维度仍生效）。 */
    private int ipLimitCount = 20;

    /** IP 维度限流窗口（秒），默认 600（10 分钟）。 */
    private long ipLimitWindowSeconds = Duration.ofMinutes(10).toSeconds();
}
