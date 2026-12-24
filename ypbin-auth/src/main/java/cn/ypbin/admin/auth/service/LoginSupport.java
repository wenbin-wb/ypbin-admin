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

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.http.useragent.UserAgent;
import cn.ypbin.starter.core.util.UserAgentFormatter;
import cn.ypbin.starter.log.core.IpLocationResolver;
import cn.ypbin.admin.common.constant.AdminConstants;
import cn.ypbin.admin.common.support.PwdChangeKeys;
import cn.ypbin.admin.system.api.feign.ISystemClient;
import cn.ypbin.admin.system.api.cache.SysCache;
import cn.ypbin.admin.system.enums.UserStatusEnum;
import cn.ypbin.admin.system.model.dto.SysUserDto;
import cn.ypbin.admin.system.model.resp.LoginResp;
import cn.ypbin.starter.core.exception.BusinessException;
import cn.ypbin.starter.security.core.LoginHelper;
import cn.ypbin.starter.security.core.LoginUser;
import cn.ypbin.starter.security.core.UserContext;
import cn.ypbin.starter.security.online.OnlineUserHelper;
import cn.ypbin.starter.security.online.OnlineUserHelper.Terminal;
import java.util.HashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 登录收尾统一处理（微服务版）。
 *
 * <p>账号密码、手机验证码、第三方登录三种入口共用本方法：建立 sa-token 会话 → 构建并写入
 * {@link LoginUser}（含 clientId/authType，供网关签发身份头与操作日志取客户端信息）→
 * 把登录终端信息（IP/浏览器/操作系统/登录时间）写入 Token-Session → 回写最后登录时间 → 返回令牌。</p>
 *
 * <p><strong>为什么必须写终端信息：</strong>在线用户接口的 IP/归属地/浏览器/操作系统四个字段
 * <strong>只</strong>来自 {@link OnlineUserHelper#record} 写入 Token-Session 的记录
 * （starter 的 {@code DefaultOnlineUserService} 经 {@code OnlineUserHelper.getByToken} 读取）；
 * 此前本仓无任何一处调用 {@code record}，因此这四个字段恒为空。写入方在 auth、
 * 读取方在 ypbin-system，两者共用 {@code sa-token-redis-template} 会话存储（见 {@code ypbin-common}
 * 的依赖注释），跨服务可读。</p>
 *
 * @author wenbin
 * @since 2026-08-02
 */
@Component
@RequiredArgsConstructor
public class LoginSupport {

    private static final Logger log = LoggerFactory.getLogger(LoginSupport.class);

    private final ISystemClient systemClient;

    private final LoginEventTracker loginEventTracker;

    /** IP 归属地解析（ip2region 离线库，见 {@code IpLocationConfiguration}） */
    private final IpLocationResolver ipLocationResolver;

    /**
     * 完成登录并返回令牌。
     *
     * @param user      已校验通过的用户
     * @param authType  认证方式（ACCOUNT/PHONE/SOCIAL）
     * @param ip        客户端 IP
     * @param userAgent 客户端 User-Agent 原始串，可空
     * @return 登录结果
     */
    public LoginResp completeLogin(SysUserDto user, String authType, String ip, @Nullable String userAgent) {
        // 禁用校验放在唯一收尾处：账号/手机入口各自校验过，但新增登录入口（如社交登录）
        // 很容易漏掉，导致被禁用用户换一条链路就能继续登录
        if (UserStatusEnum.DISABLED.getCode().equals(user.getStatus())) {
            throw new BusinessException("账号已被禁用");
        }
        LoginHelper.login(user.getId(), AdminConstants.CLIENT_WEB_ADMIN, authType);
        LoginUser loginUser = new LoginUser(user.getId(), user.getUsername());
        loginUser.setNickname(user.getRealName());
        loginUser.setTenantId(user.getTenantId());
        loginUser.setDeptId(user.getDeptId());
        loginUser.setClientId(AdminConstants.CLIENT_WEB_ADMIN);
        loginUser.setClientType("WEB");
        loginUser.setAuthType(authType);
        // 角色码走 SysCache 缓存（system 侧角色变更时主动清缓存）
        try {
            List<String> roles = SysCache.getUserRoleCodes(user.getId());
            if (!roles.isEmpty()) {
                loginUser.setRoles(new HashSet<>(roles));
            }
        } catch (RuntimeException e) {
            // system-svc 不可用时降级为空角色（登录不受阻，权限由网关身份头 X-Roles 决定）
            log.error("登录时获取角色码失败，userId={}", user.getId(), e);
        }
        // 登录态写入 sa-token 会话（网关从会话读身份信息签发身份头）
        StpUtil.getSession().set(UserContext.KEY_LOGIN_USER, loginUser);
        boolean mustChangePassword = Integer.valueOf(PwdChangeKeys.REQUIRED_YES)
            .equals(user.getPwdChangeRequired());
        StpUtil.getSession().set(PwdChangeKeys.REQUIRED, mustChangePassword);
        recordLoginTerminal(ip, userAgent);
        updateLastLoginTime(user.getId());
        // 先取令牌再上报：埋点真出问题时（如取令牌本身失败）不会先产出一条「登录成功」事件，
        // 事件与业务结果保持同源；上报侧自身已保证不抛（见 LoginEventTracker）
        LoginResp resp = new LoginResp(LoginHelper.getTokenValue(), mustChangePassword);
        // 回带端侧渲染所需的最小身份信息：避免端侧登录后再发一次「取当前用户」，
        // 也就不存在「已登录但无身份」的空窗态（该空窗会让端侧缓存判空误判为未登录而重复登录）
        resp.setUserId(user.getId());
        resp.setNickname(StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getRealName());
        resp.setAvatarUrl(user.getAvatar());
        loginEventTracker.recordLogin(user, authType, ip, userAgent);
        return resp;
    }

    /**
     * 记录登录终端信息（在线用户列表的 IP/归属地/浏览器/操作系统来源）。
     *
     * <p>与 {@link #updateLastLoginTime} 同策略：终端信息属展示型附加数据，写失败不应阻断登录成功，
     * 但必须记录完整堆栈暴露问题（不静默吞掉）。归属地由 {@link IpLocationResolver}
     * （ip2region 离线库）解析，解析失败时留空，与单体版同一口径。</p>
     *
     * @param ip        客户端 IP
     * @param userAgent 客户端 User-Agent 原始串，可空
     */
    private void recordLoginTerminal(String ip, @Nullable String userAgent) {
        UserAgent ua = parseUserAgent(userAgent);
        try {
            Terminal terminal = new Terminal();
            terminal.setIp(ip);
            terminal.setLocation(ipLocationResolver.resolve(ip));
            terminal.setBrowser(UserAgentFormatter.formatBrowser(ua));
            terminal.setOs(ua == null || ua.getOs() == null ? null : ua.getOs().getName());
            OnlineUserHelper.record(terminal);
        } catch (RuntimeException e) {
            log.error("登录后记录终端信息失败，在线用户的 IP/归属地/浏览器/操作系统将为空，ip={}", ip, e);
        }
    }

    /**
     * 解析 User-Agent；口径统一由 starter 的 {@link UserAgentFormatter} 提供。
     *
     * @param userAgent 原始 UA
     * @return 解析结果；入参为空时 {@code null}
     */
    @Nullable
    private UserAgent parseUserAgent(@Nullable String userAgent) {
        return UserAgentFormatter.parse(userAgent);
    }


    /**
     * 回写最后登录时间（经 Feign 调 system-svc）。回写失败不影响登录成功，记录日志暴露问题。
     *
     * @param userId 用户 ID
     */
    private void updateLastLoginTime(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            systemClient.updateLastLoginTime(userId);
        } catch (RuntimeException e) {
            log.error("登录后回写最后登录时间失败，userId={}", userId, e);
        }
    }
}
