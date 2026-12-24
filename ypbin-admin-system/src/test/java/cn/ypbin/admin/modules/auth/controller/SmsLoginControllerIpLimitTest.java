/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.auth.controller;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.ypbin.admin.modules.auth.config.SmsLimitProperties;
import cn.ypbin.admin.modules.auth.core.LoginStrategyFactory;
import cn.ypbin.admin.modules.auth.service.SmsCodeService;
import cn.ypbin.admin.modules.system.service.SysConfigService;
import cn.ypbin.starter.core.blocklist.ClientIpResolver;
import cn.ypbin.starter.tools.limiter.RateLimitException;
import cn.ypbin.starter.tools.limiter.RateLimiterStore;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * 发码 IP 维度限流的单元用例。
 *
 * <p>只测可隔离的判定逻辑（{@code checkIpLimit}），不覆盖 {@code sendCode} 的开关与发码副作用
 * （那需要请求上下文与短信通道，属集成测试范围）。</p>
 *
 * @author wenbin
 * @since 2026-11-24
 */
class SmsLoginControllerIpLimitTest {

    private final RateLimiterStore rateLimiterStore = mock(RateLimiterStore.class);
    private final SmsLimitProperties properties = new SmsLimitProperties();
    private final SmsLoginController controller = new SmsLoginController(
        mock(SmsCodeService.class), mock(SysConfigService.class),
        mock(LoginStrategyFactory.class), mock(ClientIpResolver.class),
        rateLimiterStore, properties);

    @Test
    void allowsWhenCountNotExceededLimit() {
        when(rateLimiterStore.incrementAndGet(anyString(), any(Duration.class))).thenReturn(1L);

        assertThatCode(() -> controller.checkIpLimit("10.0.0.8")).doesNotThrowAnyException();
        verify(rateLimiterStore).incrementAndGet("ypbin:auth:sms:ip:10.0.0.8",
            Duration.ofSeconds(properties.getIpLimitWindowSeconds()));
    }

    @Test
    void rejectsWhenCountExceedsLimit() {
        when(rateLimiterStore.incrementAndGet(anyString(), any(Duration.class)))
            .thenReturn((long) properties.getIpLimitCount() + 1L);

        assertThatThrownBy(() -> controller.checkIpLimit("10.0.0.8"))
            .isInstanceOf(RateLimitException.class)
            .hasMessageContaining("验证码发送过于频繁");
    }

    @Test
    void skipsWhenIpLimitDisabled() {
        properties.setIpLimitCount(0);

        assertThatCode(() -> controller.checkIpLimit("10.0.0.8")).doesNotThrowAnyException();
        verify(rateLimiterStore, never()).incrementAndGet(anyString(), any(Duration.class));
    }

    @Test
    void skipsWhenClientIpMissing() {
        assertThatCode(() -> controller.checkIpLimit(" ")).doesNotThrowAnyException();
        verify(rateLimiterStore, never()).incrementAndGet(anyString(), any(Duration.class));
    }
}
