/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.binarywang.wx.miniapp.api.WxMaService;
import cn.binarywang.wx.miniapp.bean.WxMaJscode2SessionResult;
import cn.ypbin.admin.auth.dto.MiniappLoginReq;
import cn.ypbin.admin.common.config.WechatMiniappMultiProperties.Account;
import cn.ypbin.admin.common.config.WechatMiniappServiceManager;
import cn.ypbin.admin.system.api.feign.ISystemClient;
import cn.ypbin.admin.system.model.dto.SysUserDto;
import cn.ypbin.admin.system.model.resp.LoginResp;
import cn.ypbin.starter.core.exception.BusinessException;
import cn.ypbin.starter.core.model.R;
import me.chanjar.weixin.common.error.WxError;
import me.chanjar.weixin.common.error.WxErrorException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link MiniappLoginService} 单元测试。
 *
 * <p><b>为什么必须先测这里</b>：openid 是小程序侧全部接口的身份根——一旦出现「换取失败就
 * 退化成 Mock/默认身份」的静默降级，等于任何人可用任意 code 登录成他人。本测试把该行为钉死为
 * 「失败必须显式抛出」。</p>
 *
 * <p>微信调用由 mock 的 WxJava 服务承接，不发起真实外网请求。</p>
 *
 * @author wenbin
 * @since 2026-10-15
 */
class MiniappLoginServiceTest {

    private static final String APPID = "wx-app";

    private ISystemClient systemClient;
    private LoginSupport loginSupport;
    private WechatMiniappServiceManager serviceManager;
    private WxMaService wxMaService;
    private MiniappLoginService service;

    @BeforeEach
    void setUp() {
        systemClient = mock(ISystemClient.class);
        loginSupport = mock(LoginSupport.class);
        serviceManager = mock(WechatMiniappServiceManager.class);
        wxMaService = mock(WxMaService.class);
        when(serviceManager.resolveByAppId(any())).thenReturn(account());
        when(serviceManager.getServiceByAppId(any())).thenReturn(wxMaService);
        service = new MiniappLoginService(systemClient, loginSupport, serviceManager);
    }

    private Account account() {
        Account account = new Account();
        account.setAppid(APPID);
        account.setSecret("wx-secret");
        return account;
    }

    private MiniappLoginReq req(String code) {
        MiniappLoginReq req = new MiniappLoginReq();
        req.setCode(code);
        return req;
    }

    private void givenWechatReturnsOpenid(String openid) throws WxErrorException {
        WxMaJscode2SessionResult result = new WxMaJscode2SessionResult();
        result.setOpenid(openid);
        when(wxMaService.jsCode2SessionInfo(anyString())).thenReturn(result);
    }

    private void givenWechatFails(int errcode, String errmsg) throws WxErrorException {
        when(wxMaService.jsCode2SessionInfo(anyString()))
            .thenThrow(new WxErrorException(new WxError(errcode, errmsg)));
    }

    private void mockUserAndLogin() {
        SysUserDto user = new SysUserDto();
        user.setId(99L);
        user.setUsername("wx_openid-abc");
        user.setNickname("微信用户");
        when(systemClient.getOrCreateUserByUsername(anyString(), any(), any(), anyString(), anyString()))
            .thenReturn(R.ok(user));
        when(loginSupport.completeLogin(any(), anyString(), any(), any()))
            .thenReturn(new LoginResp("token-xyz", false));
    }

    @Test
    @DisplayName("未配置 appid/secret：拒绝登录，绝不退化为 mock 身份（防身份伪造）")
    void missingCredentialsShouldFailClosed() {
        when(serviceManager.resolveByAppId(any()))
            .thenThrow(new BusinessException("微信小程序未配置（缺少 appid/secret）：miniapp"));

        assertThatThrownBy(() -> service.login(req("any-code"), "1.1.1.1", null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("未配置");
        // 关键反证：绝不能走到「建号/发令牌」，也不能把 code 变成身份
        verify(systemClient, never()).getOrCreateUserByUsername(
            anyString(), any(), any(), anyString(), anyString());
        verify(loginSupport, never()).completeLogin(any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("code 为空：显式拒绝（不生成随机 Mock openid）")
    void blankCodeShouldThrow() {
        assertThatThrownBy(() -> service.login(req("  "), "1.1.1.1", null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("code");
    }

    @Test
    @DisplayName("请求 appid 未在服务端登记：拒绝登录（appid 只用于选账号，凭据始终取服务端）")
    void unknownAppidShouldThrow() {
        when(serviceManager.resolveByAppId(any()))
            .thenThrow(new BusinessException("小程序 appid 与平台配置不一致"));
        MiniappLoginReq req = req("code-1");
        req.setAppid("wx-attacker-app");

        assertThatThrownBy(() -> service.login(req, "1.1.1.1", null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("appid");
    }

    @Test
    @DisplayName("凭据齐备且微信返回 openid：正常建号并签发令牌")
    void validCredentialsShouldLoginWithRealOpenid() throws WxErrorException {
        givenWechatReturnsOpenid("openid-abc");
        mockUserAndLogin();

        LoginResp resp = service.login(req("good-code"), "1.1.1.1", "ua");

        assertThat(resp.getAccessToken()).isEqualTo("token-xyz");
        // 端侧契约：登录响应必须带 openid（由换取结果回填），且**不得**回填为 mock_ 前缀
        assertThat(resp.getOpenid()).isEqualTo("openid-abc");
        assertThat(resp.getOpenid()).doesNotStartWith("mock_");
        // username 必须由真实 openid 派生，不得是 mock_
        verify(systemClient).getOrCreateUserByUsername(
            eq("wx_openid-abc"), any(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("微信返回 code 失效：提示可重新授权（端侧可换新 code 重试）")
    void wechatInvalidCodeShouldThrow() throws WxErrorException {
        givenWechatFails(40029, "invalid code");

        assertThatThrownBy(() -> service.login(req("bad-code"), "1.1.1.1", null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("微信登录凭证已失效");
        verify(systemClient, never()).getOrCreateUserByUsername(
            anyString(), any(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("微信频控错误：提示稍后重试，不引导端侧立刻重试")
    void wechatFrequencyLimitShouldNotEncourageRetry() throws WxErrorException {
        givenWechatFails(45011, "api minute-quota reach limit");

        assertThatThrownBy(() -> service.login(req("busy-code"), "1.1.1.1", null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("过于频繁");
    }

    @Test
    @DisplayName("微信返回空 openid：显式失败，不建号")
    void blankOpenidShouldThrow() throws WxErrorException {
        givenWechatReturnsOpenid("  ");

        assertThatThrownBy(() -> service.login(req("code-x"), "1.1.1.1", null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("获取微信用户身份失败");
        verify(systemClient, never()).getOrCreateUserByUsername(
            anyString(), any(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("登录链路网络异常：显式失败，不回退 Mock")
    void networkFailureShouldThrow() throws WxErrorException {
        when(wxMaService.jsCode2SessionInfo(anyString()))
            .thenThrow(new IllegalStateException("connection reset"));

        assertThatThrownBy(() -> service.login(req("code-y"), "1.1.1.1", null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("暂时不可用");
    }

    @Test
    @DisplayName("Mock 显式开启：返回 mock_ 前缀 openid（仅本地开发）")
    void mockEnabledShouldReturnMockOpenid() {
        when(serviceManager.isMockEnabled()).thenReturn(true);
        mockUserAndLogin();

        service.login(req("any-code"), "1.1.1.1", null);

        verify(systemClient).getOrCreateUserByUsername(
            startsWith("wx_mock_"), any(), any(), anyString(), anyString());
    }
}
