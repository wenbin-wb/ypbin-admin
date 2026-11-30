/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.miniapp.cardtab.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.ypbin.admin.modules.miniapp.cardtab.entity.CardtabRoom;
import cn.ypbin.admin.modules.miniapp.cardtab.entity.CardtabRoomMember;
import cn.ypbin.admin.modules.miniapp.cardtab.mapper.CardtabExpenseMapper;
import cn.ypbin.admin.modules.miniapp.cardtab.mapper.CardtabRoomEventMapper;
import cn.ypbin.admin.modules.miniapp.cardtab.mapper.CardtabRoomMapper;
import cn.ypbin.admin.modules.miniapp.cardtab.mapper.CardtabRoomMemberMapper;
import cn.ypbin.admin.modules.miniapp.cardtab.model.req.CardtabRoomJoinReq;
import cn.ypbin.admin.modules.miniapp.cardtab.support.CardtabInviteSupport;
import cn.ypbin.admin.modules.miniapp.cardtab.support.CardtabRoomAccessSupport;
import cn.ypbin.admin.modules.miniapp.common.ws.RoomSocketRegistry;
import cn.ypbin.admin.modules.miniapp.common.ws.WsTicketService;
import cn.ypbin.admin.modules.system.service.SysUserService;
import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import cn.ypbin.starter.security.core.LoginUser;
import cn.ypbin.starter.security.identity.IdentityContext;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 牌账清-入房链路测试（邀请令牌 / 口令开关）。
 *
 * <p><b>为什么必须测</b>：扫码入房是「房间被邀请」的唯一入口，这里错一条就会出现两类事故——
 * 要么新成员永远进不来（原先的详情接口要求已是成员，非成员必拒），要么口令开关被绕过、
 * 任何人枚举房间号即可入房。两条都只在真实入房路径上体现，故用真实守卫 + mock Mapper 覆盖。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
class CardtabRoomJoinTest {

    private static final Long ROOM_ID = 100L;

    private static final Long USER_ID = 1L;

    private static final String INVITE_TOKEN = "abc123token";

    private CardtabRoomMapper roomMapper;
    private CardtabRoomMemberMapper memberMapper;
    private CardtabRoomEventMapper eventMapper;
    private CardtabInviteSupport inviteSupport;
    private CardtabRoomServiceImpl service;

    @BeforeEach
    void setUp() {
        roomMapper = mock(CardtabRoomMapper.class);
        memberMapper = mock(CardtabRoomMemberMapper.class);
        eventMapper = mock(CardtabRoomEventMapper.class);
        inviteSupport = mock(CardtabInviteSupport.class);
        service = spy(new CardtabRoomServiceImpl(
            memberMapper,
            eventMapper,
            mock(CardtabExpenseMapper.class),
            mock(SysUserService.class),
            new CardtabRoomAccessSupport(roomMapper, memberMapper),
            inviteSupport,
            mock(WsTicketService.class),
            mock(RoomSocketRegistry.class)));
        IdentityContext.setLoginUser(new LoginUser(USER_ID, "u" + USER_ID));
    }

    @AfterEach
    void tearDown() {
        IdentityContext.clear();
    }

    private CardtabRoom ongoingRoom(int allowPasscodeJoin) {
        CardtabRoom room = new CardtabRoom();
        room.setId(ROOM_ID);
        room.setName("周末牌局");
        room.setRoomCode("1001");
        room.setRoomStatus("ONGOING");
        room.setAllowPasscodeJoin(allowPasscodeJoin);
        return room;
    }

    private CardtabRoomJoinReq inviteReq() {
        CardtabRoomJoinReq req = new CardtabRoomJoinReq();
        req.setJoinType("QRCODE");
        req.setInviteToken(INVITE_TOKEN);
        req.setNickname("小明");
        return req;
    }

    /**
     * 按房间号查询走的是 MyBatis-Plus 的 {@code getOne}（BaseServiceImpl 从 baseMapper 派生），
     * 单测无 Spring 上下文，直接桩掉。
     *
     * @param room 查询结果
     */
    private void givenRoomFoundByCode(CardtabRoom room) {
        doReturn(room).when(service).getOne(any(), eq(false));
    }

    @Test
    @DisplayName("扫码入房：凭有效邀请令牌可直接加入，无需先读房间详情（修复非成员必失败）")
    void inviteJoinShouldAddNewMemberWithoutReadingDetail() {
        when(inviteSupport.resolve(INVITE_TOKEN)).thenReturn(ROOM_ID);
        when(roomMapper.selectById(ROOM_ID)).thenReturn(ongoingRoom(0));
        when(memberMapper.selectOne(any())).thenReturn(null);

        Map<String, Object> result = service.joinRoom(inviteReq());

        ArgumentCaptor<CardtabRoomMember> captor = ArgumentCaptor.forClass(CardtabRoomMember.class);
        verify(memberMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(captor.getValue().getRoomId()).isEqualTo(ROOM_ID);
        assertThat(result.get("joined")).isEqualTo(true);
        assertThat(result.get("roomId")).isEqualTo(ROOM_ID);
    }

    @Test
    @DisplayName("口令开关只拦非令牌入房：房主关掉口令后，持令牌仍可进房")
    void inviteJoinShouldBypassPasscodeSwitchButCodeJoinShouldNot() {
        when(inviteSupport.resolve(INVITE_TOKEN)).thenReturn(ROOM_ID);
        when(roomMapper.selectById(ROOM_ID)).thenReturn(ongoingRoom(0));
        when(memberMapper.selectOne(any())).thenReturn(null);
        givenRoomFoundByCode(ongoingRoom(0));

        assertThat(service.joinRoom(inviteReq())).containsKey("roomId");

        CardtabRoomJoinReq codeReq = new CardtabRoomJoinReq();
        codeReq.setJoinType("PASSCODE");
        codeReq.setRoomCode("1001");
        // 没有令牌时，口令入口必须被 allowPasscodeJoin=0 拦下
        assertThatThrownBy(() -> service.joinRoom(codeReq))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("已关闭口令加入");
    }

    @Test
    @DisplayName("扫码/分享入房（joinType=QRCODE + 房间号）不受口令开关限制——旧端侧的实际调用形态")
    void qrcodeJoinWithRoomCodeShouldBypassPasscodeSwitch() {
        givenRoomFoundByCode(ongoingRoom(0));
        when(memberMapper.selectOne(any())).thenReturn(null);

        CardtabRoomJoinReq req = new CardtabRoomJoinReq();
        req.setJoinType("QRCODE");
        req.setRoomCode("1001");

        // 与产品文案一致：「仅允许分享卡片或扫码加入」意味着扫码不该被口令开关拦住
        assertThat(service.joinRoom(req)).containsKey("roomId");
        verify(inviteSupport, never()).resolve(any());
    }

    @Test
    @DisplayName("扫码入房携带 roomId 时按 ID 解析，支持未被邀请（非成员）的新用户")
    void qrcodeJoinWithRoomIdShouldResolveById() {
        when(roomMapper.selectById(ROOM_ID)).thenReturn(ongoingRoom(0));
        when(memberMapper.selectOne(any())).thenReturn(null);

        CardtabRoomJoinReq req = new CardtabRoomJoinReq();
        req.setJoinType("QRCODE");
        req.setRoomId(ROOM_ID);

        assertThat(service.joinRoom(req)).containsKey("roomId");
        verify(memberMapper).insert(any(CardtabRoomMember.class));
    }

    @Test
    @DisplayName("邀请令牌无效时直接失败，不会回退成按房间号查找")
    void invalidInviteTokenShouldFailWithoutFallback() {
        when(inviteSupport.resolve(INVITE_TOKEN))
            .thenThrow(new BusinessException("邀请已失效，请让房主重新出示二维码"));

        assertThatThrownBy(() -> service.joinRoom(inviteReq()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("邀请已失效");
        verify(roomMapper, never()).selectById(anyLong());
    }

    @Test
    @DisplayName("房间已结算或关闭时，持令牌也不能加入")
    void inviteJoinShouldRejectClosedRoom() {
        CardtabRoom closed = ongoingRoom(1);
        closed.setRoomStatus("SETTLED");
        when(inviteSupport.resolve(INVITE_TOKEN)).thenReturn(ROOM_ID);
        when(roomMapper.selectById(ROOM_ID)).thenReturn(closed);

        assertThatThrownBy(() -> service.joinRoom(inviteReq()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("已结算或关闭");
    }

    @Test
    @DisplayName("邀请令牌签发/解析走缓存正反查：同一房间复用同一令牌")
    void inviteTokensShouldBeStablePerRoom() {
        try (MockedStatic<CacheUtils> cache = mockStatic(CacheUtils.class)) {
            String token = new CardtabInviteSupport().issue(ROOM_ID);
            cache.when(() -> CacheUtils.get(eq("miniapp:cardtab:invite:room:" + ROOM_ID), eq(String.class)))
                .thenReturn(token);

            assertThat(new CardtabInviteSupport().issue(ROOM_ID)).isEqualTo(token);
        }
    }
}
