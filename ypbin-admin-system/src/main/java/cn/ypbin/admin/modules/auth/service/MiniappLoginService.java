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
import cn.binarywang.wx.miniapp.bean.WxMaJscode2SessionResult;
import cn.ypbin.admin.modules.auth.core.LoginSupport;
import cn.ypbin.admin.modules.auth.core.MiniappLoginReq;
import cn.ypbin.admin.modules.auth.model.resp.MiniappLoginResp;
import cn.ypbin.admin.modules.system.entity.SysUser;
import cn.ypbin.admin.modules.system.enums.UserStatusEnum;
import cn.ypbin.admin.modules.system.model.resp.LoginResp;
import cn.ypbin.admin.modules.system.service.SysUserService;
import cn.ypbin.starter.core.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import me.chanjar.weixin.common.error.WxErrorException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 微信小程序登录服务。
 *
 * <p>以微信授权凭证 code 换取 openid（WxJava {@code jsCode2SessionInfo}），自动创建或更新系统用户，
 * 并由 {@link LoginSupport} 完成会话建立与令牌签发。</p>
 *
 * <p><b>失败一律显式抛出（fail-closed）</b>：openid 是后续所有接口的身份根，这里绝不能出现
 * 「换取失败就退化成 Mock/默认身份」的静默降级——那等于把「登录」变成任何人可自选身份的入口。</p>
 *
 * <p><b>多账号</b>：按请求方传入的 appid 选择服务端已配置的小程序账号（Secret 始终取服务端配置，
 * 不接受请求方提供），从而同时支持多个小程序。</p>
 *
 * @author wenbin
 * @since 2026-09-08
 */
@Service
@RequiredArgsConstructor
public class MiniappLoginService {

    private static final Logger log = LoggerFactory.getLogger(MiniappLoginService.class);

    /** 端侧标识：小程序（基础契约不写死，由本端侧传入）。 */
    private static final String USER_TYPE_MINIAPP = "MINIAPP";

    /** Mock 场景 openid 前缀（仅 mock-enabled=true 时使用，便于线上排查误开）。 */
    private static final String MOCK_OPENID_PREFIX = "mock_";

    /** 微信错误码：code 无效 */
    private static final int ERRCODE_INVALID_CODE = 40029;

    /** 微信错误码：code 已被使用 */
    private static final int ERRCODE_CODE_USED = 40163;

    /** 微信错误码：调用频率超限 */
    private static final int ERRCODE_FREQUENCY_LIMIT = 45011;

    private final SysUserService userService;
    private final LoginSupport loginSupport;
    private final WechatMiniappServiceManager wechatMiniappServiceManager;

    /**
     * 微信小程序登录。
     *
     * @param req 登录请求参数
     * @return 登录令牌与端侧渲染所需的最小身份信息
     */
    public MiniappLoginResp login(MiniappLoginReq req) {
        // 请求方 appid 只用于选择账号：与任一已配置账号匹配即可，不参与换取凭据
        wechatMiniappServiceManager.resolveByAppId(req.getAppid());

        String openid = resolveOpenid(req);
        String username = "wx_" + openid;
        SysUser user = userService.getOrCreateMiniappUser(username, req.getNickname(), req.getAvatarUrl());
        // 与账号密码登录保持一致：被禁用的账号不得建立会话
        if (UserStatusEnum.DISABLED.getCode().equals(user.getStatus())) {
            throw new BusinessException("账号已被禁用");
        }

        LoginResp loginResp = loginSupport.completeLogin(user, USER_TYPE_MINIAPP);
        MiniappLoginResp resp = new MiniappLoginResp();
        resp.setAccessToken(loginResp.getAccessToken());
        resp.setUserId(user.getId());
        // OpenID 仅小程序登录可知（落库时以 wx_ 前缀存为 username，此处剥前缀还原为契约字段）
        resp.setOpenid(openid);
        resp.setNickname(StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getRealName());
        resp.setAvatarUrl(user.getAvatar());
        return resp;
    }

    /**
     * 解析微信 OpenID。
     *
     * <p>两种去向，均为显式行为：Mock 已显式开启→记录 WARN 后返回 Mock openid（仅本地开发）；
     * 否则调微信官方接口，失败即抛（fail-closed）。</p>
     *
     * @param req 登录请求（含 code 与 appid）
     * @return openid
     */
    private String resolveOpenid(MiniappLoginReq req) {
        String code = req.getCode();
        if (!StringUtils.hasText(code)) {
            throw new BusinessException("微信登录凭证 code 不能为空");
        }
        if (wechatMiniappServiceManager.isMockEnabled()) {
            // 不给出「静默 Mock」这条后路：未显式开启时登录必须走真实换取，否则任何人可用任意 code
            // 换取一个稳定账号（同一 code 恒等同一身份），等同于免鉴权登录他人账号
            log.warn("微信小程序登录运行在 Mock 模式（仅限本地开发；生产必须配置 appid/secret "
                + "并保持 ypbin.wechat.miniapp.mock-enabled=false）");
            return MOCK_OPENID_PREFIX + Math.abs(code.hashCode());
        }

        WxMaService service = wechatMiniappServiceManager.getServiceByAppId(req.getAppid());
        try {
            WxMaJscode2SessionResult result = service.jsCode2SessionInfo(code);
            if (result == null || !StringUtils.hasText(result.getOpenid())) {
                log.error("微信 code2Session 未返回 openid：appid={}", req.getAppid());
                throw new BusinessException("获取微信用户身份失败");
            }
            return result.getOpenid();
        } catch (BusinessException e) {
            // 业务异常必须原样抛出：否则会被下面的 RuntimeException 兜底改写成「服务不可用」，
            // 丢失「未返回 openid」等可定位的原因
            throw e;
        } catch (WxErrorException e) {
            int errcode = e.getError() == null ? 0 : e.getError().getErrorCode();
            // 微信侧失败原因（errcode/errmsg）必须落日志：不然线上只看到一句「登录失败」
            log.error("微信 code2Session 换取 openid 失败：errcode={}，errmsg={}，appid={}",
                errcode, e.getError() == null ? "" : e.getError().getErrorMsg(), req.getAppid(), e);
            if (errcode == ERRCODE_INVALID_CODE || errcode == ERRCODE_CODE_USED) {
                throw new BusinessException("微信登录凭证已失效，请重新授权");
            }
            if (errcode == ERRCODE_FREQUENCY_LIMIT) {
                throw new BusinessException("微信登录过于频繁，请稍后重试");
            }
            throw new BusinessException("获取微信用户身份失败");
        } catch (RuntimeException e) {
            // 网络/初始化类异常：显式失败，绝不回退 Mock（回退＝把网络故障变成身份伪造入口）
            log.error("请求微信 code2Session 接口异常：appid={}", req.getAppid(), e);
            throw new BusinessException("微信登录服务暂时不可用，请稍后重试");
        }
    }
}
