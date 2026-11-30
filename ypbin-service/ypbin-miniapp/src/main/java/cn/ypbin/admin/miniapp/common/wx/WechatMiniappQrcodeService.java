/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.miniapp.common.wx;

import cn.binarywang.wx.miniapp.api.WxMaService;
import cn.ypbin.admin.common.config.WechatMiniappMultiProperties.Account;
import cn.ypbin.admin.common.config.WechatMiniappServiceManager;
import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import me.chanjar.weixin.common.error.WxErrorException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 微信小程序码生成服务（基于 WxJava 的 {@code createWxaCodeUnlimitBytes}）。
 *
 * <p><b>为什么用接口 B（unlimited）</b>：接口 A/C 生成的码总量上限 10 万个，而房间码按房间下发，
 * 长期必然耗尽额度；unlimited 码无数量上限、长期有效，是邀请入房的正确选择。</p>
 *
 * <p>凭据的获取与刷新完全交给 WxJava（{@code WxMaService} + Redis 共享 token + 稳定版凭据），
 * 本类只负责参数校验、结果缓存与错误语义转换，不再自研 token 交换逻辑。</p>
 *
 * <p><b>失败一律显式抛出</b>：微信错误由 {@code WxErrorException} 携带 errcode/errmsg，
 * 这里转换成可操作的业务提示并落日志，不得回落成空串或占位图——那会让调用方把「没有码」
 * 当成正常状态。</p>
 *
 * @author wenbin
 * @since 2026-11-30
 */
@Component
@RequiredArgsConstructor
public class WechatMiniappQrcodeService {

    private static final Logger log = LoggerFactory.getLogger(WechatMiniappQrcodeService.class);

    /** 小程序码缓存 key 前缀（同一 scene/page 重复出示时直接复用，避免重复消耗调用额度） */
    private static final String QRCODE_KEY_PREFIX = "miniapp:wx:qrcode:";

    /** 小程序码缓存有效期：房间为短生命周期对象，一天足够覆盖同一场牌局的反复展示 */
    private static final Duration QRCODE_TTL = Duration.ofDays(1);

    /** scene 最大长度（微信限制为 32 个可见字符） */
    private static final int SCENE_MAX_LENGTH = 32;

    /** page 最大长度（微信限制为 128 字节） */
    private static final int PAGE_MAX_LENGTH = 128;

    /** 小程序码宽度（微信允许 280~1280） */
    private static final int QRCODE_WIDTH = 430;

    /** 是否自动着色（false 时用默认黑色线条，更适合房间码的打印/转发场景） */
    private static final boolean AUTO_COLOR = false;

    /** 是否生成透明底（false 时保留白色背景，避免深色主题下扫码识别率下降） */
    private static final boolean HYALINE = false;

    /** 微信判定「页面不存在/未发布」的错误码（check_path=true 时常见） */
    private static final int ERRCODE_PAGE_NOT_EXIST = 41030;

    /** 微信判定「调用频率超限」的错误码 */
    private static final int ERRCODE_RATE_LIMIT = 45009;

    private static final String DATA_URI_PREFIX = "data:image/jpeg;base64,";

    /** PNG 文件头首字节（微信透明的码返回 PNG） */
    private static final byte PNG_SIGNATURE_FIRST_BYTE = (byte) 0x89;

    private static final String PNG_DATA_URI_PREFIX = "data:image/png;base64,";

    private final WechatMiniappServiceManager wechatMiniappServiceManager;

    /**
     * 生成小程序码。
     *
     * @param scene 场景值（微信限制 32 个可见字符；房间邀请令牌直接放入）
     * @param page  扫码打开的页面路径，不带前导斜杠，例如 {@code pages/join/index}
     * @param appId 请求方传入的 appid（用于选择小程序账号；为空用默认账号）
     * @return 可直接用于图片展示的 base64 data URI
     */
    public String getQrcode(String scene, String page, String appId) {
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

        Account account = wechatMiniappServiceManager.requireAccountByAppId(appId);
        String cacheKey = QRCODE_KEY_PREFIX + account.getAppid() + ":" + pageValue + ":" + sceneValue;
        String cached = CacheUtils.get(cacheKey, String.class);
        if (StringUtils.hasText(cached)) {
            return cached;
        }

        byte[] image = requestQrcode(sceneValue, pageValue, account);
        if (image.length == 0) {
            log.error("微信小程序码接口返回空图片：appid={}，scene={}，page={}",
                account.getAppid(), sceneValue, pageValue);
            throw new BusinessException("小程序码生成失败：微信接口未返回图片");
        }

        String dataUri = toDataUri(image);
        CacheUtils.set(cacheKey, dataUri, QRCODE_TTL);
        return dataUri;
    }

    /**
     * 调用微信生成小程序码（独立方法以便单测替换，不在测试里发真实外网请求）。
     *
     * @param scene   场景值
     * @param page    页面路径
     * @param account 小程序账号配置
     * @return 图片字节
     */
    byte[] requestQrcode(String scene, String page, Account account) {
        WxMaService service = wechatMiniappServiceManager.getServiceByAppId(account.getAppid());
        try {
            return service.getQrcodeService().createWxaCodeUnlimitBytes(
                scene, page, account.isCheckPath(), account.getEnvVersion(), QRCODE_WIDTH,
                AUTO_COLOR, null, HYALINE);
        } catch (WxErrorException e) {
            throw toBusinessException(e, account, scene, page);
        } catch (RuntimeException e) {
            log.error("请求微信小程序码接口异常：appid={}，scene={}，page={}", account.getAppid(), scene, page, e);
            throw new BusinessException("小程序码生成失败：微信接口暂时不可用，请稍后重试");
        }
    }

    /**
     * 把微信错误转成可操作的业务异常。
     *
     * <p>errcode/errmsg 必须落日志：否则线上只能看到一句「生成失败」，无从判断是页面未发布、
     * 限流还是凭据问题。</p>
     *
     * @param e       微信异常
     * @param account 小程序账号配置
     * @param scene   场景值（日志用）
     * @param page    页面路径（日志用）
     * @return 业务异常
     */
    private BusinessException toBusinessException(WxErrorException e, Account account, String scene, String page) {
        int errcode = e.getError() == null ? 0 : e.getError().getErrorCode();
        String errmsg = e.getError() == null ? "" : e.getError().getErrorMsg();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("errcode", errcode);
        detail.put("errmsg", errmsg);
        detail.put("appid", account.getAppid());
        detail.put("scene", scene);
        detail.put("page", page);
        log.error("微信小程序码生成失败：{}", detail, e);

        if (errcode == ERRCODE_PAGE_NOT_EXIST) {
            return new BusinessException("小程序码生成失败：小程序页面未发布或路径不存在（errcode " + errcode + "）");
        }
        if (errcode == ERRCODE_RATE_LIMIT) {
            return new BusinessException("小程序码生成失败：微信接口调用频率超限，请稍后重试");
        }
        return new BusinessException("小程序码生成失败（errcode " + errcode + "：" + errmsg + "）");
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

    private String requireText(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw new BusinessException(message);
        }
        return value.trim();
    }
}
