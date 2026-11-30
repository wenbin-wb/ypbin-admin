/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.miniapp.common.controller;

import cn.ypbin.admin.miniapp.common.model.req.UserProfileUpdateReq;
import cn.ypbin.admin.miniapp.common.model.resp.MiniappUserResp;
import cn.ypbin.admin.miniapp.common.wx.WechatMiniappQrcodeService;
import cn.ypbin.admin.system.api.feign.ISystemClient;
import cn.ypbin.admin.system.model.dto.SysUserDto;
import cn.ypbin.starter.core.exception.BusinessException;
import cn.ypbin.starter.core.model.R;
import cn.ypbin.starter.security.identity.IdentityContext;
import cn.ypbin.starter.storage.core.FileStorageService;
import cn.ypbin.starter.storage.model.FileInfo;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 微信小程序公共基础接口（用户资料、文件上传、小程序码）。
 *
 * @author wenbin
 * @since 2026-09-08
 */
@RestController
@RequiredArgsConstructor
public class MiniappCommonController {

    private static final Logger log = LoggerFactory.getLogger(MiniappCommonController.class);

    private final ISystemClient systemClient;
    private final FileStorageService fileStorageService;
    private final WechatMiniappQrcodeService wechatMiniappQrcodeService;

    /**
     * 获取当前登录用户资料。
     */
    @GetMapping("/user/me")
    public R<MiniappUserResp> getMyProfile() {
        Long userId = currentUserId();
        R<SysUserDto> userRes = systemClient.getUserById(userId);
        if (userRes == null || !userRes.isSuccess() || userRes.getData() == null) {
            throw new BusinessException("获取当前用户信息失败");
        }
        return R.ok(toUserResp(userRes.getData()));
    }

    /**
     * 更新当前用户昵称、头像。
     */
    @PostMapping("/user/me")
    public R<MiniappUserResp> updateMyProfile(@RequestBody UserProfileUpdateReq req) {
        Long userId = currentUserId();
        R<SysUserDto> updateRes =
            systemClient.updateUserProfile(userId, req.getNickname(), req.getAvatarUrl(), req.getPhone());
        if (updateRes == null || !updateRes.isSuccess() || updateRes.getData() == null) {
            throw new BusinessException("更新用户信息失败");
        }
        return R.ok(toUserResp(updateRes.getData()));
    }

    /**
     * 上传图片/凭证。
     */
    @PostMapping("/file/upload")
    public R<Map<String, Object>> uploadFile(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("上传文件不能为空");
        }
        try {
            FileInfo fileInfo = fileStorageService.upload(file.getInputStream(), file.getOriginalFilename())
                .path("miniapp")
                .execute();
            Map<String, Object> res = new HashMap<>();
            res.put("link", fileInfo.getUrl());
            res.put("url", fileInfo.getUrl());
            res.put("name", fileInfo.getFileName());
            return R.ok(res);
        } catch (IOException e) {
            log.error("小程序上传文件异常", e);
            throw new BusinessException("文件上传失败: " + e.getMessage());
        }
    }

    /**
     * 获取小程序码。
     *
     * <p>返回的 {@code qrcodeUrl} 是 {@code data:image/jpeg;base64,...} 形式的 data URI，调用方可直接作为
     * 图片地址展示；同一 scene/page 一天内复用缓存，避免重复消耗微信调用额度。</p>
     *
     * <p>失败一律抛业务异常（凭据缺失、页面未发布、频率超限等），<b>不再返回空串</b>：空串会让调用方把
     * 「没有码」当成正常结果渲染成占位图，调用方无从区分「生成失败」与「尚未实现」。</p>
     */
    @GetMapping("/wx/qrcode")
    public R<Map<String, String>> getQrcode(
        @RequestParam("scene") String scene,
        @RequestParam(value = "page", required = false) String page,
        @RequestParam(value = "appId", required = false) String appId) {
        wechatMiniappQrcodeService.checkAppId(appId);
        Map<String, String> res = new HashMap<>();
        res.put("scene", scene);
        res.put("page", page != null ? page : "");
        res.put("qrcodeUrl", wechatMiniappQrcodeService.getQrcode(scene, page));
        return R.ok(res);
    }

    private Long currentUserId() {
        return IdentityContext.getUserId()
            .orElseThrow(() -> new BusinessException("当前用户未登录"));
    }

    private MiniappUserResp toUserResp(SysUserDto user) {
        MiniappUserResp resp = new MiniappUserResp();
        resp.setId(user.getId());
        String username = user.getUsername() != null ? user.getUsername() : "";
        resp.setOpenid(username.startsWith("wx_") ? username.substring(3) : username);
        resp.setNickname(StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getRealName());
        resp.setAvatarUrl(user.getAvatar());
        String name = resp.getNickname();
        resp.setAvatarText(StringUtils.hasText(name) ? name.substring(name.length() - 1) : "我");
        resp.setPhone(user.getPhone());
        return resp;
    }
}
