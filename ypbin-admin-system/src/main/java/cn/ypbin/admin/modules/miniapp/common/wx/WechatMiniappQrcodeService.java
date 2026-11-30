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

import cn.ypbin.admin.modules.auth.config.WechatMiniappProperties;
import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 微信小程序码生成服务（getwxacodeunlimit）。
 *
 * <p><b>为什么用接口 B（unlimited）</b>：接口 A/C 生成的码总量上限 10 万个，而房间码按房间下发，
 * 长期必然耗尽额度；unlimited 码无数量上限、长期有效，是邀请入房的正确选择。</p>
 *
 * <p><b>access_token 必须缓存</b>：微信对获取凭据接口有频率限制，且新旧凭据并存有失效窗口，
 * 每次请求都去换取会很快触发限流。这里缓存到 Redis（有效期比微信返回值提前 5 分钟），多实例共享；
 * 微信侧判定凭据失效（errcode 40001/40014/42001）时强制刷新并重试一次，避免缓存提前失效导致整段时间不可用。</p>
 *
 * <p><b>失败一律显式抛出</b>：微信成功时返回图片二进制、失败时返回 JSON（{@code errcode}/{@code errmsg}），
 * 两者靠 Content-Type 区分。失败不得回落成空串或占位图——那会让调用方把「没有码」当成正常状态。</p>
 *
 * <p>凭据取自 {@link WechatMiniappProperties}，请求方传入的 appid 只做一致性校验，不参与换取。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
@Component
@RequiredArgsConstructor
public class WechatMiniappQrcodeService {

    private static final Logger log = LoggerFactory.getLogger(WechatMiniappQrcodeService.class);

    /** 获取接口调用凭据 */
    private static final String WX_ACCESS_TOKEN_URL =
        "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid={appid}&secret={secret}";

    /** 获取不限制的小程序码 */
    private static final String WX_QRCODE_URL =
        "https://api.weixin.qq.com/wxa/getwxacodeunlimit?access_token={accessToken}";

    /** 凭据缓存 key 前缀（按 appid 区分，防止多小程序互串） */
    private static final String TOKEN_KEY_PREFIX = "miniapp:wx:access-token:";

    /** 小程序码缓存 key 前缀（同一 scene/page 重复出示时直接复用，避免重复消耗调用额度） */
    private static final String QRCODE_KEY_PREFIX = "miniapp:wx:qrcode:";

    /** 微信返回的 expires_in 提前量：留出提前失效的缓冲，避免临界时刻拿到刚过期的凭据 */
    private static final Duration TOKEN_EXPIRE_MARGIN = Duration.ofMinutes(5);

    /** 微信未返回 expires_in 时的兜底有效期（官方标称 7200 秒） */
    private static final Duration TOKEN_DEFAULT_TTL = Duration.ofMinutes(115);

    /** 微信返回的有效期不足提前量时的最短缓存时长 */
    private static final Duration TOKEN_MIN_TTL = Duration.ofSeconds(60);

    /** 小程序码缓存有效期：房间为短生命周期对象，一天足够覆盖同一场牌局的反复展示 */
    private static final Duration QRCODE_TTL = Duration.ofDays(1);

    /** scene 最大长度（微信限制为 32 个可见字符） */
    private static final int SCENE_MAX_LENGTH = 32;

    /** page 最大长度（微信限制为 128 字节） */
    private static final int PAGE_MAX_LENGTH = 128;

    /** 小程序码宽度（微信允许 280~1280） */
    private static final int QRCODE_WIDTH = 430;

    /** 微信判定「凭据无效/过期」的错误码：可刷新凭据后重试 */
    private static final int ERRCODE_INVALID_CREDENTIAL = 40001;

    private static final int ERRCODE_INVALID_ACCESS_TOKEN = 40014;

    private static final int ERRCODE_ACCESS_TOKEN_EXPIRED = 42001;

    /** 微信判定「页面不存在/未发布」的错误码（check_path=true 时常见） */
    private static final int ERRCODE_PAGE_NOT_EXIST = 41030;

    /** 微信判定「调用频率超限」的错误码 */
    private static final int ERRCODE_RATE_LIMIT = 45009;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    /** data URI 前缀（默认 JPEG；PNG 由 magic bytes 识别后替换，见 {@link #toDataUri(byte[])}） */
    private static final String DATA_URI_PREFIX = "data:image/jpeg;base64,";

    /** PNG 文件头首字节（微信透明的码返回 PNG） */
    private static final byte PNG_SIGNATURE_FIRST_BYTE = (byte) 0x89;

    /** PNG data URI 前缀 */
    private static final String PNG_DATA_URI_PREFIX = "data:image/png;base64,";

    /** JSON 对象首字节（微信失败响应兜底识别） */
    private static final byte JSON_FIRST_BYTE = '{';

    private final WechatMiniappProperties wechatMiniappProperties;

    private final ObjectMapper objectMapper;

    /**
     * 生成小程序码。
     *
     * @param scene 场景值（微信限制 32 个可见字符；房间码/邀请码直接放入）
     * @param page  扫码打开的页面路径，不带前导斜杠，例如 {@code pages/join/index}
     * @return 可直接用于图片展示的 base64 data URI
     */
    public String getQrcode(String scene, String page) {
        requireCredentials();
        String sceneValue = requireText(scene, "场景值不能为空");
        String pageValue = StringUtils.hasText(page) ? page.trim() : "";
        if (sceneValue.length() > SCENE_MAX_LENGTH) {
            throw new BusinessException("场景值超出微信小程序码上限（" + SCENE_MAX_LENGTH + " 个字符）");
        }
        if (pageValue.length() > PAGE_MAX_LENGTH) {
            throw new BusinessException("页面路径超出微信小程序码上限（" + PAGE_MAX_LENGTH + " 个字符）");
        }
        if (pageValue.startsWith("/")) {
            // 微信要求 page 不带前导斜杠，带了会直接报参数错误
            throw new BusinessException("页面路径不能以斜杠开头");
        }

        String cacheKey = QRCODE_KEY_PREFIX + wechatMiniappProperties.getAppid() + ":" + pageValue + ":" + sceneValue;
        String cached = CacheUtils.get(cacheKey, String.class);
        if (StringUtils.hasText(cached)) {
            return cached;
        }

        byte[] image = null;
        // 最多两轮：首轮用缓存凭据，凭据被微信判定失效时强制刷新重试一次
        for (int attempt = 0; attempt < 2 && image == null; attempt++) {
            String accessToken = resolveAccessToken(attempt > 0);
            try {
                image = requestQrcode(accessToken, sceneValue, pageValue);
            } catch (AccessTokenInvalidException e) {
                if (attempt == 1) {
                    log.error("微信小程序码生成失败：刷新凭据后仍判定无效；scene={}，page={}，errcode={}",
                        sceneValue, pageValue, e.getErrcode(), e);
                    throw new BusinessException("小程序码生成失败：微信接口凭据无效，请稍后重试");
                }
                log.warn("微信小程序码接口判定凭据失效，强制刷新后重试；errcode={}", e.getErrcode());
            }
        }
        if (image == null || image.length == 0) {
            throw new BusinessException("小程序码生成失败：微信接口未返回图片");
        }

        String dataUri = toDataUri(image);
        CacheUtils.set(cacheKey, dataUri, QRCODE_TTL);
        return dataUri;
    }

    /**
     * 判定微信响应是否为「错误 JSON」。
     *
     * <p>微信只承诺「成功返回图片、失败返回 JSON」，<b>未承诺失败响应的 Content-Type</b>；
     * 若只认 {@code application/json}，遇到缺省/错误头时会把 JSON 体当图片编码成 data URI，
     * 调用方渲染失败且看不出原因。故再按体首字节 {@code {} 兜底识别。</p>
     *
     * @param contentType 响应 Content-Type（可能为空）
     * @param body        响应体
     * @return 是 JSON 时 true
     */
    boolean isJsonResponse(MediaType contentType, byte[] body) {
        if (contentType != null && MediaType.APPLICATION_JSON.includes(contentType)) {
            return true;
        }
        return body != null && body.length > 0 && body[0] == JSON_FIRST_BYTE;
    }

    /**
     * 把图片字节编码成可直接展示的 data URI。
     *
     * <p>微信成功时返回 JPEG，开启透明底时返回 PNG；按文件头识别，避免调用方拿到错的 MIME 无法渲染。</p>
     *
     * @param image 图片字节
     * @return data URI
     */
    private String toDataUri(byte[] image) {
        String prefix = image[0] == PNG_SIGNATURE_FIRST_BYTE ? PNG_DATA_URI_PREFIX : DATA_URI_PREFIX;
        return prefix + Base64.getEncoder().encodeToString(image);
    }

    /**
     * 校验请求方传入的 appid 与服务端配置是否一致。
     *
     * <p>与小程序登录同口径：请求方自带 appid 只用于校验，不参与换取凭据——否则可用任意 appid
     * 让平台 Secret 去换别家小程序的码。</p>
     *
     * @param appId 请求方传入的 appid（可为空）
     */
    public void checkAppId(String appId) {
        if (!StringUtils.hasText(appId) || !StringUtils.hasText(wechatMiniappProperties.getAppid())) {
            return;
        }
        if (!appId.equals(wechatMiniappProperties.getAppid())) {
            throw new BusinessException("小程序 appid 与平台配置不一致");
        }
    }

    /**
     * 取可用的微信接口调用凭据（优先缓存）。
     *
     * @param forceRefresh 是否忽略缓存强制刷新
     * @return access_token
     */
    private String resolveAccessToken(boolean forceRefresh) {
        String tokenKey = TOKEN_KEY_PREFIX + wechatMiniappProperties.getAppid();
        if (!forceRefresh) {
            String cached = CacheUtils.get(tokenKey, String.class);
            if (StringUtils.hasText(cached)) {
                return cached;
            }
        }

        String body = requestAccessToken();
        JsonNode node = readJson(body, "获取微信接口调用凭据");
        int errcode = node.path("errcode").asInt(0);
        String accessToken = node.path("access_token").asString("");
        if (errcode != 0 || !StringUtils.hasText(accessToken)) {
            // 微信侧失败原因必须落日志，否则线上只能看到一句「生成失败」
            log.error("微信接口调用凭据获取失败：errcode={}，errmsg={}，appid={}",
                errcode, node.path("errmsg").asString(""), wechatMiniappProperties.getAppid());
            throw new BusinessException("小程序码生成失败：微信接口凭据获取失败（errcode " + errcode + "）");
        }

        long expiresIn = node.path("expires_in").asLong(0L);
        // 提前 5 分钟过期；微信未返回值时按官方标称兜底，返回值本身短于提前量时至少保留 60 秒可用
        Duration ttl;
        if (expiresIn <= 0) {
            ttl = TOKEN_DEFAULT_TTL;
        } else if (expiresIn > TOKEN_EXPIRE_MARGIN.toSeconds()) {
            ttl = Duration.ofSeconds(expiresIn).minus(TOKEN_EXPIRE_MARGIN);
        } else {
            ttl = TOKEN_MIN_TTL;
        }
        CacheUtils.set(tokenKey, accessToken, ttl);
        return accessToken;
    }

    /**
     * 调用微信获取凭据接口（包级可见以便单测替换，不在测试里发真实外网请求）。
     *
     * @return 响应原文
     */
    String requestAccessToken() {
        try {
            return restClient().get()
                .uri(WX_ACCESS_TOKEN_URL, wechatMiniappProperties.getAppid(), wechatMiniappProperties.getSecret())
                .retrieve()
                .body(String.class);
        } catch (RuntimeException e) {
            log.error("请求微信接口调用凭据异常：appid={}", wechatMiniappProperties.getAppid(), e);
            throw new BusinessException("小程序码生成失败：微信接口暂时不可用，请稍后重试");
        }
    }

    /**
     * 调用微信 getwxacodeunlimit 获取图片（包级可见以便单测替换）。
     *
     * @param accessToken 接口调用凭据
     * @param scene       场景值
     * @param page        页面路径
     * @return 图片字节
     */
    byte[] requestQrcode(String accessToken, String scene, String page) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("scene", scene);
        if (StringUtils.hasText(page)) {
            payload.put("page", page);
        }
        payload.put("check_path", wechatMiniappProperties.getQrcode().isCheckPath());
        payload.put("env_version", wechatMiniappProperties.getQrcode().getEnvVersion());
        payload.put("width", QRCODE_WIDTH);

        ResponseEntity<byte[]> response;
        try {
            response = restClient().post()
                .uri(WX_QRCODE_URL, accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toEntity(byte[].class);
        } catch (RuntimeException e) {
            log.error("请求微信小程序码接口异常：scene={}，page={}", scene, page, e);
            throw new BusinessException("小程序码生成失败：微信接口暂时不可用，请稍后重试");
        }

        byte[] body = response.getBody();
        MediaType contentType = response.getHeaders().getContentType();
        if (isJsonResponse(contentType, body)) {
            // 失败时微信同样返回 HTTP 200，错误只在 JSON 体内
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            throw fromWechatError(text, scene, page);
        }
        if (body == null || body.length == 0) {
            log.error("微信小程序码接口返回空图片：scene={}，page={}，contentType={}", scene, page, contentType);
            throw new BusinessException("小程序码生成失败：微信接口未返回图片");
        }
        return body;
    }

    /**
     * 解析微信错误响应并转成业务异常。
     *
     * @param responseBody 响应原文
     * @param scene        场景值（日志用）
     * @param page         页面路径（日志用）
     * @return 业务异常
     */
    BusinessException fromWechatError(String responseBody, String scene, String page) {
        JsonNode node = readJson(responseBody, "解析微信小程序码错误响应");
        int errcode = node.path("errcode").asInt(0);
        String errmsg = node.path("errmsg").asString("");
        log.error("微信小程序码生成失败：errcode={}，errmsg={}，scene={}，page={}",
            errcode, errmsg, scene, page);

        if (errcode == ERRCODE_PAGE_NOT_EXIST) {
            return new BusinessException("小程序码生成失败：小程序页面未发布或路径不存在（errcode " + errcode + "）");
        }
        if (errcode == ERRCODE_RATE_LIMIT) {
            return new BusinessException("小程序码生成失败：微信接口调用频率超限，请稍后重试");
        }
        if (isAccessTokenInvalid(errcode)) {
            return new AccessTokenInvalidException(errcode);
        }
        return new BusinessException("小程序码生成失败（errcode " + errcode + "：" + errmsg + "）");
    }

    private boolean isAccessTokenInvalid(int errcode) {
        return errcode == ERRCODE_INVALID_CREDENTIAL
            || errcode == ERRCODE_INVALID_ACCESS_TOKEN
            || errcode == ERRCODE_ACCESS_TOKEN_EXPIRED;
    }

    private JsonNode readJson(String body, String action) {
        if (!StringUtils.hasText(body)) {
            throw new BusinessException(action + "失败：微信接口返回为空");
        }
        try {
            return objectMapper.readTree(body);
        } catch (JacksonException e) {
            log.error("{}失败，响应无法解析：{}", action, body, e);
            throw new BusinessException(action + "失败：微信接口响应格式异常");
        }
    }

    private void requireCredentials() {
        if (!wechatMiniappProperties.credentialsConfigured()) {
            // 未配置凭据属部署缺口，必须显式暴露，不能返回空码让调用方以为「正在生成」
            throw new BusinessException("小程序码生成未配置（缺少 appid/secret）");
        }
    }

    private String requireText(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw new BusinessException(message);
        }
        return value.trim();
    }

    private RestClient restClient() {
        // 显式超时（本仓铁律：远程调用禁止无超时默认 Client）；RestClient 线程安全，构造一次复用
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder().requestFactory(requestFactory).build();
    }

    /**
     * 微信判定接口调用凭据失效（可刷新后重试）。
     *
     * <p>包级可见：单测替身需要抛出同一类型，才能走到真实的重试分支。</p>
     *
     * @author wenbin
     * @since 2026-11-30
     */
    static final class AccessTokenInvalidException extends BusinessException {

        /** 微信错误码 */
        private final int errcode;

        AccessTokenInvalidException(int errcode) {
            super("微信接口凭据无效（errcode " + errcode + "）");
            this.errcode = errcode;
        }

        int getErrcode() {
            return errcode;
        }
    }
}
