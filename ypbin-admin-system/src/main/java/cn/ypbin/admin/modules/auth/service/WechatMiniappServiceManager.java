/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.auth.service;

import cn.binarywang.wx.miniapp.api.WxMaService;
import cn.binarywang.wx.miniapp.api.impl.WxMaServiceImpl;
import cn.binarywang.wx.miniapp.config.WxMaConfig;
import cn.binarywang.wx.miniapp.config.impl.WxMaDefaultConfigImpl;
import cn.ypbin.admin.modules.auth.config.WechatMiniappMultiProperties;
import cn.ypbin.admin.modules.auth.config.WechatMiniappMultiProperties.Account;
import cn.ypbin.starter.core.exception.BusinessException;
import java.util.LinkedHashMap;
import java.util.Map;
import me.chanjar.weixin.common.redis.RedisTemplateWxRedisOps;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 微信小程序账号注册表：按客户端 ID 路由到对应的 {@link WxMaService} 配置。
 *
 * <p>用 WxJava 自带的多配置能力（{@code setMultiConfigs} + {@code switchoverTo}）承载多小程序，
 * 不再自研 appid/secret 交换与 token 缓存：</p>
 * <ul>
 *   <li><b>凭据缓存</b>：{@code WxMaDefaultConfigImpl} 负责 token 生命周期，这里把
 *       {@code access_token} 落到 Redis（{@link RedisTemplateWxRedisOps}），多实例共享、
 *       并带分布式锁，避免并发重复换取；</li>
 *   <li><b>稳定凭据</b>：默认开启 {@code useStableAccessToken}。旧的 {@code /cgi-bin/token}
 *       每调一次就让旧凭据失效，多实例各取各的会互相顶掉，表现为 40001 甚至 HTTP 412。</li>
 * </ul>
 *
 * <p><b>线程安全</b>：{@code switchoverTo} 通过 ThreadLocal 记住「当前线程用哪个账号」，
 * 因此每次取服务都必须在同一线程内先切换、后调用，不能把 {@link WxMaService} 缓存到字段上跨线程复用。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
@Component
public class WechatMiniappServiceManager {

    private static final Logger log = LoggerFactory.getLogger(WechatMiniappServiceManager.class);

    /** 凭据在 Redis 中的键前缀（按 appid 区分账号） */
    private static final String REDIS_KEY_PREFIX = "miniapp:wx";

    private final WechatMiniappMultiProperties properties;

    private final WxMaService wxMaService;

    /**
     * 构造时注册全部已配置凭据的小程序账号。
     *
     * @param properties 多账号配置
     * @param stringRedisTemplate 用于跨实例共享 access_token
     */
    public WechatMiniappServiceManager(WechatMiniappMultiProperties properties,
                                       StringRedisTemplate stringRedisTemplate) {
        this.properties = properties;
        this.wxMaService = new WxMaServiceImpl();

        Map<String, WxMaConfig> configs = new LinkedHashMap<>();
        properties.getAccounts().forEach((clientId, account) -> {
            if (!account.credentialsConfigured()) {
                // 缺凭据的账号不注册：调用时按「未配置」显式拒绝，不静默退化成 Mock 身份
                log.warn("[wechat] 小程序 {} 缺少 appid/secret，已跳过注册（调用将显式失败）", clientId);
                return;
            }
            WxMaDefaultConfigImpl config = new WxMaDefaultConfigImpl();
            config.setAppid(account.getAppid());
            config.setSecret(account.getSecret());
            // token 存 Redis：多实例共享 + 分布式锁，避免各自换取互相顶掉
            RedisTemplateWxRedisOps redisOps = new RedisTemplateWxRedisOps(stringRedisTemplate);
            config.setAccessTokenLock(redisOps.getLock(REDIS_KEY_PREFIX + ":lock:" + account.getAppid()));
            config.useStableAccessToken(properties.isStableAccessToken());
            configs.put(account.getAppid(), config);
        });

        if (!configs.isEmpty()) {
            wxMaService.setMultiConfigs(configs);
        }
        log.info("[wechat] 已注册 {} 个小程序账号：{}", configs.size(), configs.keySet());
    }

    /**
     * 取指定客户端的小程序服务（已切换到该账号，须在同一线程内立即使用）。
     *
     * @param clientId 小程序客户端 ID（如 miniapp / familymenu）
     * @return 已切换到该账号的 WxJava 服务
     */
    public WxMaService getService(String clientId) {
        Account account = requireAccount(clientId);
        return wxMaService.switchoverTo(account.getAppid());
    }

    /**
     * 取指定客户端的账号配置。
     *
     * @param clientId 小程序客户端 ID
     * @return 账号配置
     */
    public Account requireAccount(String clientId) {
        String id = StringUtils.hasText(clientId) ? clientId.trim() : properties.getDefaultClientId();
        Account account = properties.getAccounts().get(id);
        if (account == null) {
            throw new BusinessException("未配置该小程序客户端：" + id);
        }
        if (!account.credentialsConfigured()) {
            // 未配置凭据属部署缺口，必须显式暴露，不能退化成「任意 code 换身份」的伪登录
            throw new BusinessException("微信小程序未配置（缺少 appid/secret）：" + id);
        }
        return account;
    }

    /**
     * 按请求方传入的 appid 解析出对应账号（登录入口用，请求契约只带 appid）。
     *
     * <p>请求方自报的 appid 只能用来<b>选择</b>账号，不能用来提供凭据——Secret 始终取服务端配置。</p>
     *
     * @param appId 请求方传入的 appid（可为空，为空时用默认账号）
     * @return 账号配置
     */
    public Account resolveByAppId(String appId) {
        if (!StringUtils.hasText(appId)) {
            return requireAccount(properties.getDefaultClientId());
        }
        return properties.getAccounts().values().stream()
            .filter(account -> appId.equals(account.getAppid()))
            .findFirst()
            .orElseThrow(() -> new BusinessException("小程序 appid 与平台配置不一致"));
    }

    /**
     * 按请求方传入的 appid 取已切换到该账号的服务（登录/码生成入口用）。
     *
     * @param appId 请求方传入的 appid（可为空，为空时用默认账号）
     * @return 已切换到该账号的 WxJava 服务
     */
    public WxMaService getServiceByAppId(String appId) {
        return wxMaService.switchoverTo(resolveByAppId(appId).getAppid());
    }

    /**
     * 取指定账号小程序码的可选参数快照（值来自服务端配置，请求方不可覆盖）。
     *
     * @param appId 请求方传入的 appid（可为空，为空时用默认账号）
     * @return 账号配置
     */
    public Account requireAccountByAppId(String appId) {
        return resolveByAppId(appId);
    }

    /**
     * Mock 登录是否开启（仅本地开发允许）。
     *
     * @return mockEnabled
     */
    public boolean isMockEnabled() {
        return properties.isMockEnabled();
    }
}
