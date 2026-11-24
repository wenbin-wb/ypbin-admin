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

import cn.ypbin.admin.modules.auth.config.SmsLimitProperties;
import cn.ypbin.admin.modules.auth.core.LoginStrategyFactory;
import cn.ypbin.admin.modules.auth.core.PhoneLoginReq;
import cn.ypbin.admin.modules.system.model.resp.LoginResp;
import cn.ypbin.admin.modules.auth.service.SmsCodeService;
import cn.ypbin.admin.modules.system.service.SysConfigService;
import cn.ypbin.starter.core.blocklist.ClientIpResolver;
import cn.ypbin.starter.core.exception.BusinessException;
import cn.ypbin.starter.core.model.R;
import cn.ypbin.starter.log.annotation.Log;
import cn.ypbin.starter.tools.limiter.RateLimit;
import cn.ypbin.starter.tools.limiter.RateLimitException;
import cn.ypbin.starter.tools.limiter.RateLimiterStore;
import cn.ypbin.starter.web.util.WebRequestUtils;
import jakarta.validation.Valid;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 手机验证码登录接口。开关由 LOGIN_SMS_ENABLED 控制。
 *
 * @author wenbin
 * @since 2026-08-02
 */
@RestController
@RequiredArgsConstructor
public class SmsLoginController {

    private final SmsCodeService smsCodeService;
    private final SysConfigService configService;
    private final LoginStrategyFactory loginStrategyFactory;
    private final ClientIpResolver clientIpResolver;
    private final RateLimiterStore rateLimiterStore;
    private final SmsLimitProperties smsLimitProperties;

    /**
     * 发送验证码。
     *
     * <p>两层限流：手机号维度由 {@link RateLimit}（60 秒 5 次）拦；IP 维度由 {@link #checkIpLimit} 按
     * {@link SmsLimitProperties} 的窗口与阈值拦——只按手机号计数时，同一 IP 轮换号码即可无限发码。</p>
     */
    @PostMapping("/auth/sms/send")
    @RateLimit(key = "#phone", count = 5, window = 60, message = "验证码发送过于频繁，请稍后再试")
    public R<Void> sendCode(@RequestParam String phone) {
        if (!configService.getBoolean("LOGIN_SMS_ENABLED", false)) {
            throw new BusinessException("短信验证码登录未开启");
        }
        checkIpLimit(WebRequestUtils.clientIp(clientIpResolver));
        smsCodeService.sendCode(phone);
        return R.ok();
    }

    /** IP 维度限流键前缀（与手机号维度的 {@code @RateLimit} 叠加生效）。 */
    private static final String SMS_IP_LIMIT_KEY_PREFIX = "ypbin:auth:sms:ip:";

    /**
     * IP 维度窗口限流。
     *
     * @param clientIp 客户端 IP（解析不到时 starter 会返回 {@code unknown}，与其它未知来源共用同一计数桶）
     */
    void checkIpLimit(String clientIp) {
        int limit = smsLimitProperties.getIpLimitCount();
        long windowSeconds = smsLimitProperties.getIpLimitWindowSeconds();
        // 显式关闭或拿不到 IP（null/空白）时跳过；unknown 仍计数，避免绕过
        if (limit <= 0 || windowSeconds <= 0 || clientIp == null || clientIp.isBlank()) {
            return;
        }
        long count = rateLimiterStore.incrementAndGet(SMS_IP_LIMIT_KEY_PREFIX + clientIp,
            Duration.ofSeconds(windowSeconds));
        if (count > limit) {
            throw new RateLimitException("验证码发送过于频繁，请稍后再试");
        }
    }

    /**
     * 手机验证码登录。经登录策略工厂派发到 PHONE 策略。
     */
    @Log(value = "手机验证码登录", module = "认证")
    @PostMapping("/auth/sms/login")
    public R<LoginResp> smsLogin(@Valid @RequestBody PhoneLoginReq req) {
        return R.ok(loginStrategyFactory.get("PHONE").login(req, WebRequestUtils.clientIp(clientIpResolver)));
    }
}
