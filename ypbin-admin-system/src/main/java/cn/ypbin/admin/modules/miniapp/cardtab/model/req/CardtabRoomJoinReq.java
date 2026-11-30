/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.miniapp.cardtab.model.req;

import lombok.Getter;
import lombok.Setter;

/**
 * 加入房间请求。
 *
 * @author wenbin
 * @since 2026-09-08
 */
@Getter
@Setter
public class CardtabRoomJoinReq {

    /** 加入类型：PASSCODE（房间口令）/ QRCODE（扫码或分享卡片） */
    private String joinType;

    /** 房间 ID（扫码/分享入房时携带；来自小程序码 scene 或分享卡片链接） */
    private Long roomId;

    /** 房间口令/房间号 */
    private String roomCode;

    /** 入房邀请令牌（扫码/分享入房时携带；与房间绑定，服务端签发） */
    private String inviteToken;

    /** 昵称（可选） */
    private String nickname;
}
