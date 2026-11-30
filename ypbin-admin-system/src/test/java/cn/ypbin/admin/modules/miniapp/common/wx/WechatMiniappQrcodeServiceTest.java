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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import cn.binarywang.wx.miniapp.api.WxMaQrcodeService;
import cn.binarywang.wx.miniapp.api.WxMaService;
import cn.ypbin.admin.modules.auth.config.WechatMiniappMultiProperties.Account;
import cn.ypbin.admin.modules.auth.service.WechatMiniappServiceManager;
import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import me.chanjar.weixin.common.error.WxError;
import me.chanjar.weixin.common.error.WxErrorException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * {@link WechatMiniappQrcodeService} 单元测试。
 *
 * <p>锁定的不变量（都是线上真会踩的形态）：
 * <ol>
 *   <li>凭据缺失时<b>显式失败</b>，不得返回空串或占位图；</li>
 *   <li>微信错误的 errcode 必须转成可读、可操作的提示（页面未发布 / 限流 / 其他）；</li>
 *   <li>同 scene/page 结果命中缓存，不重复调用微信接口；</li>
 *   <li>PNG（透明底）与 JPEG 的 data URI 前缀正确。</li>
 * </ol>
 *
 * <p>微信调用由 mock 的 WxJava 服务承接，测试不发任何外网请求。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
class WechatMiniappQrcodeServiceTest {

    private static final String APPID = "wx-test-appid";

    private static final byte[] IMAGE = "fake-jpeg".getBytes(StandardCharsets.UTF_8);

    private static final String DATA_URI_PREFIX = "data:image/jpeg;base64,";

    private static final String PNG_DATA_URI_PREFIX = "data:image/png;base64,";

    private WechatMiniappServiceManager serviceManager;
    private WxMaService wxMaService;
    private WxMaQrcodeService wxMaQrcodeService;
    private WechatMiniappQrcodeService service;

    @BeforeEach
    void setUp() {
        serviceManager = mock(WechatMiniappServiceManager.class);
        wxMaService = mock(WxMaService.class);
        wxMaQrcodeService = mock(WxMaQrcodeService.class);
        when(serviceManager.requireAccountByAppId(any())).thenReturn(account());
        when(serviceManager.getServiceByAppId(any())).thenReturn(wxMaService);
        when(wxMaService.getQrcodeService()).thenReturn(wxMaQrcodeService);
        service = new WechatMiniappQrcodeService(serviceManager);
    }

    private Account account() {
        Account account = new Account();
        account.setAppid(APPID);
        account.setSecret("test-secret");
        return account;
    }

    private void givenWechatReturns(byte[] image) throws WxErrorException {
        when(wxMaQrcodeService.createWxaCodeUnlimitBytes(anyString(), anyString(), anyBoolean(),
            anyString(), anyInt(), anyBoolean(), any(), anyBoolean())).thenReturn(image);
    }

    @Test
    void shouldFailExplicitlyWhenCredentialsMissing() {
        when(serviceManager.requireAccountByAppId(any()))
            .thenThrow(new BusinessException("微信小程序未配置（缺少 appid/secret）：miniapp"));

        assertThatThrownBy(() -> service.getQrcode("invite-token", "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("未配置");
    }

    @Test
    void shouldReturnDataUriOnSuccess() throws WxErrorException {
        givenWechatReturns(IMAGE);
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            String url = service.getQrcode("invite-token", "pages/join/index", APPID);

            assertThat(url).startsWith(DATA_URI_PREFIX);
            assertThat(Base64.getDecoder().decode(url.substring(DATA_URI_PREFIX.length()))).isEqualTo(IMAGE);
            // 结果必须落缓存：同一房间反复出示二维码不该重复调用微信接口
            cache.verify(() -> CacheUtils.set(org.mockito.ArgumentMatchers.startsWith("miniapp:wx:qrcode:"), any(), any()));
        }
    }

    @Test
    void shouldReuseCachedQrcodeWithoutCallingWechat() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            cache.when(() -> CacheUtils.get(anyString(), eq(String.class)))
                .thenReturn(DATA_URI_PREFIX + "AAAA");

            String url = service.getQrcode("invite-token", "pages/join/index", APPID);

            assertThat(url).isEqualTo(DATA_URI_PREFIX + "AAAA");
        }
    }

    @Test
    void shouldEncodePngWithPngPrefix() throws WxErrorException {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G'};
        givenWechatReturns(png);
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            assertThat(service.getQrcode("invite-token", "pages/join/index", APPID))
                .startsWith(PNG_DATA_URI_PREFIX);
        }
    }

    @Test
    void shouldRejectSceneLongerThanWechatLimit() {
        assertThatThrownBy(() -> service.getQrcode("x".repeat(33), "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("场景值");
    }

    @Test
    void shouldRejectBlankScene() {
        assertThatThrownBy(() -> service.getQrcode(" ", "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("场景值不能为空");
    }

    @Test
    void shouldRejectPageWithLeadingSlash() {
        assertThatThrownBy(() -> service.getQrcode("invite-token", "/pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("不能以斜杠开头");
    }

    @Test
    void shouldExposePageNotPublishedError() throws WxErrorException {
        givenWechatFails(41030, "invalid page");

        withCacheStub(() -> assertThatThrownBy(() -> service.getQrcode("invite-token", "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("未发布"));
    }

    @Test
    void shouldExposeRateLimitError() throws WxErrorException {
        givenWechatFails(45009, "reach max api daily quota limit");

        withCacheStub(() -> assertThatThrownBy(() -> service.getQrcode("invite-token", "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("频率超限"));
    }

    @Test
    void shouldCarryErrcodeForOtherWechatErrors() throws WxErrorException {
        givenWechatFails(40001, "invalid credential");

        withCacheStub(() -> assertThatThrownBy(() -> service.getQrcode("invite-token", "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("40001"));
    }

    @Test
    void shouldFailWhenWechatReturnsEmptyImage() throws WxErrorException {
        givenWechatReturns(new byte[0]);

        withCacheStub(() -> assertThatThrownBy(() -> service.getQrcode("invite-token", "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("未返回图片"));
    }

    @Test
    void shouldFailWhenWechatCallThrowsRuntimeException() throws WxErrorException {
        when(wxMaQrcodeService.createWxaCodeUnlimitBytes(anyString(), anyString(), anyBoolean(),
            anyString(), anyInt(), anyBoolean(), any(), anyBoolean()))
            .thenThrow(new IllegalStateException("connection reset"));

        withCacheStub(() -> assertThatThrownBy(() -> service.getQrcode("invite-token", "pages/join/index", APPID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("暂时不可用"));
    }

    private void givenWechatFails(int errcode, String errmsg) throws WxErrorException {
        when(wxMaQrcodeService.createWxaCodeUnlimitBytes(anyString(), anyString(), anyBoolean(),
            anyString(), anyInt(), anyBoolean(), any(), anyBoolean()))
            .thenThrow(new WxErrorException(new WxError(errcode, errmsg)));
    }

    /**
     * 在「缓存静态桩」下执行待测逻辑：微信错误路径也会先读缓存，而 CacheUtils 依赖 Spring 上下文。
     *
     * @param action 待执行逻辑（抛出的异常由调用方断言）
     */
    private void withCacheStub(Runnable action) {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            action.run();
        }
    }
}
