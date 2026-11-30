/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.miniapp.cardtab.model.resp;

import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * 房间详情出参。
 *
 * @author wenbin
 * @since 2026-09-08
 */
@Getter
@Setter
public class CardtabRoomDetailResp {

    /** 房间 ID */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    /** 房间名称 */
    private String name;

    /** 房间口令 */
    private String roomCode;

    /** 玩法类型 */
    private String gameType;

    /** 计分单位 */
    private String unit;

    /** 记账方式 */
    private String bookkeepingMode;

    /** 是否允许口令加入 */
    private Boolean allowPasscodeJoin;

    /** 房间状态：ONGOING/SETTLED/CLOSED */
    private String roomStatus;

    /** 房主用户 ID */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long ownerUserId;

    /** 当前登录用户是否为本房间房主：前端据此显示房间设置/结束本场入口 */
    private Boolean owner;

    /** 房间人数 */
    private Integer memberCount;

    /** 房间成员列表 */
    private List<CardtabRoomMemberResp> members;

    /** 最近流水事件 */
    private List<CardtabEventResp> recentEvents;

    /** 已记支出笔数（统计值，无对应落库列） */
    private Integer expenseCount;

    /** 我在本房间的积分（统计值）：无成员记录或积分缺失时为 0；已退出成员返回退出时的终值 */
    private BigDecimal myScore;

    /** 创建时间（与 {@code create_time} 列同名） */
    private LocalDateTime createTime;

    /** 入房邀请令牌（扫码/分享进房用；仅成员视图下发，匿名预览恒为空） */
    private String inviteToken;
}
