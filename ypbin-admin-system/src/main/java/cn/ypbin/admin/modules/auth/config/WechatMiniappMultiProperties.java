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

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 微信小程序多账号配置。
 *
 * <p>一个应用可同时接入多个小程序（如牌账清 CardTab、家庭菜单 FamilyMenu）。配置按
 * <b>小程序客户端 ID</b>（{@code sys_client.client_id}，同时是登录路由与公告投放的归属键）索引，
 * 每个账号各自持有 appid/secret 与小程序码参数；请求方传入的 appid 只做一致性校验，绝不参与换取凭据。</p>
 *
 * <p>改造前是「单账号 + 硬编码 appid」，两个小程序只能有一个可用——登录时另一个会被
 * 「appid 与平台配置不一致」拒掉。多账号后由 {@code WechatMiniappServiceManager} 按客户端 ID
 * 注册到 WxJava 的 {@code WxMaService} 多配置里，{@code switchoverTo} 切换。</p>
 *
 * <p>凭据属密钥，部署时经环境变量注入（{@code WECHAT_MINIAPP_<客户端ID大写>_APPID/SECRET}），
 * 不落库、不入仓。</p>
 *
 * @author wenbin
 * @since 2026-09-08
 */
@Getter
@Setter
@ConfigurationProperties(prefix = WechatMiniappMultiProperties.PREFIX)
public class WechatMiniappMultiProperties {

    public static final String PREFIX = "ypbin.wechat.miniapp";

    /** 小程序码打开的正式版 */
    public static final String ENV_VERSION_RELEASE = "release";

    /** 小程序码打开的体验版 */
    public static final String ENV_VERSION_TRIAL = "trial";

    /** 小程序码打开的开发版 */
    public static final String ENV_VERSION_DEVELOP = "develop";

    /** 默认小程序客户端 ID（未显式指定时使用；与内置客户端登记保持一致） */
    private String defaultClientId = "miniapp";

    /** 是否允许本地 Mock 登录：默认关闭；生产环境必须保持关闭 */
    private boolean mockEnabled;

    /** 是否使用微信「稳定版」接口调用凭据（推荐开启，避免多实例互相顶掉凭据） */
    private boolean stableAccessToken = true;

    /** 小程序账号配置：键 = 小程序客户端 ID */
    private Map<String, Account> accounts = new LinkedHashMap<>();

    /**
     * 单个小程序账号配置。
     *
     * @author wenbin
     * @since 2026-11-30
     */
    @Getter
    @Setter
    public static class Account {

        /** 小程序 AppID（服务端配置，不采信请求入参） */
        private String appid;

        /** 小程序 AppSecret（换取 openid / access_token 用，属密钥） */
        private String secret;

        /** 小程序码打开的版本：release / trial / develop */
        private String envVersion = ENV_VERSION_RELEASE;

        /**
         * 是否校验 page 已存在于小程序的发布版本中。
         *
         * <p>微信默认 {@code true}：页面未发布时返回 errcode 41030。开发/体验版联调可置为
         * {@code false}，生产必须保持 {@code true}。</p>
         */
        private boolean checkPath = true;

        /**
         * 凭据是否齐备。
         *
         * @return appid 与 secret 均已配置时为 true
         */
        public boolean credentialsConfigured() {
            return appid != null && !appid.isBlank() && secret != null && !secret.isBlank();
        }
    }
}
