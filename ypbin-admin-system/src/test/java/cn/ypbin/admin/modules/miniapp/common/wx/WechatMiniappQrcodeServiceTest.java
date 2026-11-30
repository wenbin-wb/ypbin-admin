/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.miniapp.common.wx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mockStatic;

import cn.ypbin.admin.modules.auth.config.WechatMiniappProperties;
import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.http.MediaType;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link WechatMiniappQrcodeService} 单元测试。
 *
 * <p>锁定的不变量（都是线上真会踩的形态）：
 * <ol>
 *   <li>凭据缺失时<b>显式失败</b>，不得返回空串或占位图（端侧会把空码当正常状态渲染）；</li>
 *   <li>微信失败时同样返回 HTTP 200，错误只在 JSON 体内，必须解析出 errcode 并抛出可读错误；</li>
 *   <li>凭据被判定失效（40001/40014/42001）时刷新重试，且只重试一次；</li>
 *   <li>同 scene/page 结果命中缓存，不重复调用微信接口。</li>
 * </ol>
 *
 * <p>微信调用本身经包级方法覆写为替身，测试不发任何外网请求；错误解析走<b>生产同一份</b>
 * {@code fromWechatError}，避免替身自造一套与线上不一致的异常语义。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
class WechatMiniappQrcodeServiceTest {

    private static final String APPID = "wx-test-appid";

    private static final String SECRET = "test-secret";

    private static final String TOKEN_JSON = "{\"access_token\":\"token-1\",\"expires_in\":7200}";

    private static final byte[] IMAGE = "fake-jpeg".getBytes(StandardCharsets.UTF_8);

    private static final String DATA_URI_PREFIX = "data:image/jpeg;base64,";

    private WechatMiniappProperties properties;

    @BeforeEach
    void setUp() {
        properties = new WechatMiniappProperties();
        properties.setAppid(APPID);
        properties.setSecret(SECRET);
    }

    /**
     * 构造被测服务：微信接口以替身响应，错误解析复用生产实现。
     *
     * @param stub 微信响应替身
     * @return 被测服务
     */
    private WechatMiniappQrcodeService service(Stub stub) {
        return new WechatMiniappQrcodeService(properties, new ObjectMapper()) {
            @Override
            String requestAccessToken() {
                return stub.tokenResponse();
            }

            @Override
            byte[] requestQrcode(String accessToken, String scene, String page) {
                if (!stub.qrcodeError.isEmpty()) {
                    throw fromWechatError(stub.qrcodeError, scene, page);
                }
                if (stub.shouldFailToken()) {
                    throw fromWechatError("{\"errcode\":40001,\"errmsg\":\"invalid credential\"}", scene, page);
                }
                return IMAGE;
            }
        };
    }

    @Test
    void shouldFailExplicitlyWhenCredentialsMissing() {
        properties.setSecret("");

        assertThatThrownBy(() -> service(new Stub()).getQrcode("invite-token", "pages/join/index"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("未配置");
    }

    @Test
    void shouldReturnDataUriOnSuccess() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            String url = service(new Stub()).getQrcode("invite-token", "pages/join/index");

            assertThat(url).startsWith(DATA_URI_PREFIX);
            assertThat(Base64.getDecoder().decode(url.substring(DATA_URI_PREFIX.length()))).isEqualTo(IMAGE);
            // 结果必须落缓存：同一房间反复出示二维码不该重复调用微信接口
            // （凭据也会写缓存，故按小程序码的 key 前缀精确断言）
            cache.verify(() -> CacheUtils.set(startsWith("miniapp:wx:qrcode:"), any(), any()));
        }
    }

    @Test
    void shouldReuseCachedQrcodeWithoutCallingWechat() {
        Stub stub = new Stub();
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            cache.when(() -> CacheUtils.get(anyString(), eq(String.class)))
                .thenReturn(DATA_URI_PREFIX + "AAAA");

            String url = service(stub).getQrcode("invite-token", "pages/join/index");

            assertThat(url).isEqualTo(DATA_URI_PREFIX + "AAAA");
            assertThat(stub.tokenCalls()).isZero();
        }
    }

    @Test
    void shouldRejectSceneLongerThanWechatLimit() {
        assertThatThrownBy(() -> service(new Stub()).getQrcode("x".repeat(33), "pages/join/index"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("场景值");
    }

    @Test
    void shouldRejectBlankScene() {
        assertThatThrownBy(() -> service(new Stub()).getQrcode(" ", "pages/join/index"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("场景值不能为空");
    }

    @Test
    void shouldRejectPageWithLeadingSlash() {
        assertThatThrownBy(() -> service(new Stub()).getQrcode("invite-token", "/pages/join/index"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("不能以斜杠开头");
    }

    @Test
    void shouldRefreshTokenAndRetryOnceWhenTokenInvalid() {
        Stub stub = new Stub();
        stub.failFirstWithTokenInvalid = true;
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            String url = service(stub).getQrcode("invite-token", "pages/join/index");

            assertThat(url).startsWith(DATA_URI_PREFIX);
            // 首轮 + 刷新后重试 = 两次换取凭据
            assertThat(stub.tokenCalls()).isEqualTo(2);
        }
    }

    @Test
    void shouldGiveUpWhenTokenStillInvalidAfterRefresh() {
        Stub stub = new Stub();
        stub.alwaysTokenInvalid = true;
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            assertThatThrownBy(() -> service(stub).getQrcode("invite-token", "pages/join/index"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("凭据无效");
            assertThat(stub.tokenCalls()).isEqualTo(2);
        }
    }

    @Test
    void shouldExposePageNotPublishedError() {
        Stub stub = new Stub();
        stub.qrcodeError = "{\"errcode\":41030,\"errmsg\":\"invalid page\"}";
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            assertThatThrownBy(() -> service(stub).getQrcode("invite-token", "pages/join/index"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未发布");
        }
    }

    @Test
    void shouldExposeRateLimitError() {
        Stub stub = new Stub();
        stub.qrcodeError = "{\"errcode\":45009,\"errmsg\":\"reach max api daily quota limit\"}";
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            assertThatThrownBy(() -> service(stub).getQrcode("invite-token", "pages/join/index"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("频率超限");
        }
    }

    @Test
    void shouldDetectJsonErrorEvenWithoutJsonContentType() {
        // 微信未承诺失败响应的 Content-Type：缺头/错误头时也必须按 JSON 处理，不能当图片编码
        WechatMiniappQrcodeService service = new WechatMiniappQrcodeService(properties, new ObjectMapper());

        assertThat(service.isJsonResponse(null, "{\"errcode\":41030}".getBytes(StandardCharsets.UTF_8))).isTrue();
        assertThat(service.isJsonResponse(MediaType.TEXT_PLAIN, "{\"errcode\":41030}".getBytes(StandardCharsets.UTF_8)))
            .isTrue();
        assertThat(service.isJsonResponse(MediaType.APPLICATION_JSON, IMAGE)).isTrue();
        assertThat(service.isJsonResponse(MediaType.IMAGE_JPEG, IMAGE)).isFalse();
    }

    @Test
    void shouldEncodePngWithPngPrefix() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G'};
        WechatMiniappQrcodeService service = new WechatMiniappQrcodeService(properties, new ObjectMapper()) {
            @Override
            String requestAccessToken() {
                return TOKEN_JSON;
            }

            @Override
            byte[] requestQrcode(String accessToken, String scene, String page) {
                return png;
            }
        };
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            assertThat(service.getQrcode("invite-token", "pages/join/index")).startsWith("data:image/png;base64,");
        }
    }

    @Test
    void shouldRejectAppIdMismatchWithConfigured() {
        WechatMiniappQrcodeService service = service(new Stub());

        assertThatThrownBy(() -> service.checkAppId("wx-other-appid"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("appid 与平台配置不一致");
        // 未传 appid 时不做校验（保持历史调用方兼容）
        service.checkAppId(null);
        service.checkAppId(APPID);
    }

    /**
     * 微信接口替身：不发外网请求。
     */
    private static final class Stub {

        private final AtomicInteger tokenCalls = new AtomicInteger();

        private boolean failFirstWithTokenInvalid;

        private boolean alwaysTokenInvalid;

        private String qrcodeError = "";

        private String tokenResponse() {
            tokenCalls.incrementAndGet();
            return TOKEN_JSON;
        }

        private boolean shouldFailToken() {
            return alwaysTokenInvalid || (failFirstWithTokenInvalid && tokenCalls.get() == 1);
        }

        private int tokenCalls() {
            return tokenCalls.get();
        }
    }
}
