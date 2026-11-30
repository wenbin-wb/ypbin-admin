/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.miniapp.cardtab.support;

import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 牌账清-房间邀请凭证（扫码/分享入房的凭据）。
 *
 * <p><b>为什么需要它</b>：二维码与分享卡片只携带房间 ID 或房间口令，都无法表达「房主确实邀请了你」。
 * 若允许客户端自行声明 {@code joinType=QRCODE} 就绕过 {@code allowPasscodeJoin}，该开关形同虚设
 * （任何人枚举 4 位房间号即可入房）。邀请凭证是服务端随机签发、与房间绑定、有有效期的不可猜串，
 * 只有拿到它的端（扫到码/收到卡片）才能入房。</p>
 *
 * <p><b>为什么同时缓存「房间→令牌」与「令牌→房间」</b>：前者让同一房间重复出示二维码时复用同一张码
 * （微信小程序码按 scene 缓存，令牌变化会让缓存失效并重复调用微信接口），后者用于入房时反查房间。</p>
 *
 * <p>令牌过期后扫码入房会失败并提示重新出示二维码；房间已结算/关闭由入房逻辑另行校验。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
@Component
@RequiredArgsConstructor
public class CardtabInviteSupport {

    private static final Logger log = LoggerFactory.getLogger(CardtabInviteSupport.class);

    /** 令牌有效期：覆盖一场聚会前后发码/分享的常见跨度 */
    private static final Duration TTL = Duration.ofDays(7);

    /** 正查 key 前缀（令牌 → 房间 ID） */
    private static final String TOKEN_KEY_PREFIX = "miniapp:cardtab:invite:token:";

    /** 反查 key 前缀（房间 ID → 令牌） */
    private static final String ROOM_KEY_PREFIX = "miniapp:cardtab:invite:room:";

    /** 令牌字节数：24 位十六进制 = 12 字节随机数，场景值上限 32 字符内 */
    private static final int TOKEN_BYTES = 12;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final HexFormat HEX = HexFormat.of();

    /**
     * 为房间签发（或复用）邀请令牌。
     *
     * @param roomId 房间 ID
     * @return 邀请令牌
     */
    public String issue(Long roomId) {
        String roomKey = ROOM_KEY_PREFIX + roomId;
        String existing = CacheUtils.get(roomKey, String.class);
        if (StringUtils.hasText(existing)) {
            // 续期：仍在使用中的房间延长令牌与反查映射的寿命，避免中途失效
            CacheUtils.set(roomKey, existing, TTL);
            CacheUtils.set(TOKEN_KEY_PREFIX + existing, roomId, TTL);
            return existing;
        }

        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String token = HEX.formatHex(bytes);
        CacheUtils.set(roomKey, token, TTL);
        CacheUtils.set(TOKEN_KEY_PREFIX + token, roomId, TTL);
        return token;
    }

    /**
     * 解析邀请令牌对应的房间 ID。
     *
     * @param token 邀请令牌
     * @return 房间 ID
     */
    public Long resolve(String token) {
        if (!StringUtils.hasText(token)) {
            throw new BusinessException("邀请凭证不能为空");
        }
        Object cached = CacheUtils.get(TOKEN_KEY_PREFIX + token.trim(), Object.class);
        if (cached == null) {
            // 不区分「不存在 / 已过期 / 房间已结束」，避免成为探测面
            throw new BusinessException("邀请已失效，请让房主重新出示二维码");
        }
        // 缓存值的数值类型随序列化器可能为 Long/Integer/String，统一按字符串转回 Long
        try {
            return Long.valueOf(cached.toString());
        } catch (NumberFormatException e) {
            log.error("邀请凭证缓存值非法：token={}，value={}", token, cached, e);
            throw new BusinessException("邀请已失效，请让房主重新出示二维码");
        }
    }
}
