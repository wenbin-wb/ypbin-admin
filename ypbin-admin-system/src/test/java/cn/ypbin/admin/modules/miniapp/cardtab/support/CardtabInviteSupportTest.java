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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;

import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * {@link CardtabInviteSupport} 单元测试。
 *
 * <p>邀请令牌是「关掉口令加入后仍能入房」的唯一凭据：若同一房间每次签发都不同，
 * 微信小程序码缓存会失效并重复调用微信接口；若反查不到房间，扫码入房会直接失败。
 * 这两条是这个类的全部职责。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
class CardtabInviteSupportTest {

    private final CardtabInviteSupport support = new CardtabInviteSupport();

    @Test
    void issueShouldReuseExistingTokenForSameRoom() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            cache.when(() -> CacheUtils.get(eq("miniapp:cardtab:invite:room:100"), eq(String.class)))
                .thenReturn("existing-token");

            assertThat(support.issue(100L)).isEqualTo("existing-token");
            // 复用同时续期正反查两个键，避免长期房间的令牌中途失效
            cache.verify(() -> CacheUtils.set(eq("miniapp:cardtab:invite:room:100"), eq("existing-token"), any()));
            cache.verify(() -> CacheUtils.set(eq("miniapp:cardtab:invite:token:existing-token"), eq(100L), any()));
        }
    }

    @Test
    void issueShouldCreateTokenAndBindBothDirections() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            String token = support.issue(100L);

            assertThat(token).isNotBlank().hasSize(24);
            cache.verify(() -> CacheUtils.set(eq("miniapp:cardtab:invite:room:100"), eq(token), any()));
            cache.verify(() -> CacheUtils.set(eq("miniapp:cardtab:invite:token:" + token), eq(100L), any()));
        }
    }

    @Test
    void resolveShouldReturnRoomId() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            cache.when(() -> CacheUtils.get(eq("miniapp:cardtab:invite:token:abc"), eq(Object.class)))
                .thenReturn(100L);

            assertThat(support.resolve("abc")).isEqualTo(100L);
        }
    }

    @Test
    void resolveShouldAcceptStringifiedRoomId() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            // 缓存序列化器可能把数值读成字符串，反查必须容错，否则合法邀请被判失效
            cache.when(() -> CacheUtils.get(anyString(), eq(Object.class))).thenReturn("100");

            assertThat(support.resolve("abc")).isEqualTo(100L);
        }
    }

    @Test
    void resolveShouldRejectUnknownToken() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            cache.when(() -> CacheUtils.get(anyString(), eq(Object.class))).thenReturn(null);

            assertThatThrownBy(() -> support.resolve("abc"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("邀请已失效");
        }
    }

    @Test
    void resolveShouldRejectBlankToken() {
        assertThatThrownBy(() -> support.resolve("  "))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("邀请凭证不能为空");
    }
}
