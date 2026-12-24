/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.system.feign;

import cn.ypbin.starter.core.util.LogSanitizer;
import cn.ypbin.admin.system.api.cache.SysCache;
import cn.ypbin.admin.system.api.feign.ISystemClient;
import cn.ypbin.admin.system.entity.SysConfig;
import cn.ypbin.admin.system.entity.SysUser;
import cn.ypbin.admin.system.entity.SysUserSocial;
import cn.ypbin.admin.system.enums.UserStatusEnum;
import cn.ypbin.admin.system.feign.support.SpaceViewConverter;
import java.time.LocalDateTime;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import cn.ypbin.starter.tenant.core.TenantContext;
import cn.ypbin.starter.messaging.mail.MailService;
import cn.ypbin.starter.messaging.sms.SmsService;
import cn.ypbin.starter.data.core.EntityStatus;
import cn.ypbin.admin.system.model.req.MailSendReq;
import cn.ypbin.admin.system.model.req.InboxMessageSendReq;
import cn.ypbin.admin.system.model.req.PasswordVerifyReq;
import cn.ypbin.admin.system.model.req.SocialBindSaveReq;
import cn.ypbin.admin.system.mapper.SysMessageMapper;
import cn.ypbin.admin.system.entity.SysMessage;
import cn.ypbin.admin.system.feign.support.UserViewConverter;
import cn.ypbin.admin.system.mapper.SysConfigMapper;
import cn.ypbin.admin.system.model.dto.ConfigValue;
import cn.ypbin.admin.system.model.dto.SocialAuthConfig;
import cn.ypbin.admin.system.model.dto.SysSpaceDto;
import cn.ypbin.admin.system.model.dto.SysSpaceRelationDto;
import cn.ypbin.admin.system.model.dto.SysUserDto;
import cn.ypbin.admin.system.model.dto.SysUserSocialDto;
import cn.ypbin.admin.system.model.query.SpaceRelationQuery;
import cn.ypbin.admin.system.model.req.SmsSendReq;
import cn.ypbin.admin.system.model.req.SpaceBindReq;
import cn.ypbin.admin.system.model.req.SpaceSyncReq;
import cn.ypbin.admin.system.model.req.UserRegisterReq;
import cn.ypbin.admin.system.model.resp.NoticeResp;
import cn.ypbin.admin.system.model.resp.RouteResp;
import cn.ypbin.admin.system.model.resp.SpaceRelationResp;
import cn.ypbin.admin.system.model.resp.SpaceResp;
import cn.ypbin.admin.system.service.SocialBindService;
import cn.ypbin.admin.system.service.SysMenuService;
import cn.ypbin.admin.system.service.SysNoticeService;
import cn.ypbin.admin.system.service.SysPermissionService;
import cn.ypbin.admin.system.service.SysSpaceRelationService;
import cn.ypbin.admin.system.service.SysSpaceService;
import cn.ypbin.admin.system.service.SysUserService;
import cn.ypbin.admin.system.service.support.ConfigValueMasker;
import cn.ypbin.admin.system.social.SocialConfigReader;
import cn.ypbin.starter.cache.util.CacheUtils;
import cn.ypbin.starter.core.exception.BusinessException;
import cn.ypbin.starter.core.exception.GlobalErrorCode;
import cn.ypbin.starter.core.model.R;
import cn.ypbin.starter.log.dao.LogDao;
import cn.ypbin.starter.log.model.LogRecord;
import cn.ypbin.starter.security.password.PasswordEncoderUtil;
import cn.ypbin.starter.tracking.core.TrackEvent;
import cn.ypbin.starter.tracking.core.TrackRecorder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.validation.Valid;
import java.time.Duration;
import java.util.UUID;
import org.springframework.util.StringUtils;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统管理服务 Feign 接口实现（内部端点）。
 *
 * <p>仅服务间调用使用（经网关内网），不对外暴露；供 auth/ai 经
 * {@link ISystemClient} 查询权限、角色、用户信息与系统参数。</p>
 *
 * @author wenbin
 * @since 2026-09-01
 */
@RestController
@RequestMapping("/internal")
@Slf4j
@RequiredArgsConstructor
public class SystemClientImpl implements ISystemClient {

    /** 密码校验限频键前缀（按用户维度，防任意 userId 在线口令爆破） */
    private static final String VERIFY_PASSWORD_LIMIT_KEY = "internal:verify:";

    /** 密码校验每分钟允许的最大尝试次数 */
    private static final long VERIFY_PASSWORD_MAX_PER_MINUTE = 10L;

    /** 密码校验限频窗口时长 */
    private static final Duration VERIFY_PASSWORD_WINDOW = Duration.ofMinutes(1);

    /** 站内信消息类型：1 = 系统通知（与公告站内信同一口径，见 NoticePublishServiceImpl） */
    private static final int MESSAGE_TYPE_SYSTEM_NOTICE = 1;

    /** 站内信未读状态 */
    private static final int MESSAGE_STATUS_UNREAD = 0;

    private final SysPermissionService permissionService;
    private final SysUserService userService;
    private final SysConfigMapper configMapper;
    private final SocialConfigReader socialConfigReader;
    private final SocialBindService socialBindService;
    private final SysMenuService menuService;

    private final SysSpaceService spaceService;

    private final SysSpaceRelationService spaceRelationService;

    /** 站内信落库（复用既有 sys_message，不新造通知存储） */
    private final SysMessageMapper messageMapper;

    /** 邮件发送（复用既有 JavaMail 能力与既有超时配置） */
    private final MailService mailService;

    /**
     * 短信发送（可选）：sms4j 是 starter 的可选依赖，未引入或厂商未配置时 Bean 不存在。
     * 用 {@link ObjectProvider} 允许 system 在未配置短信时正常启动，但取不到时不静默成功。
     */
    private final ObjectProvider<SmsService> smsServiceProvider;
    /** 日志落库端口：system 侧由 {@code DbLogProviders.DbLogDao} 提供，本类只做路由不做映射 */
    private final LogDao logDao;

    /**
     * 埋点采集门面（可选）：只有 {@code ypbin.tracking.enabled=true} 时 starter 才装配它。
     *
     * <p>刻意用 {@link ObjectProvider} 而不是直接注入：埋点开关关闭时本 Bean 不存在，
     * 直接注入会让整个 system 服务启动失败（把「可选能力」变成「启动硬依赖」）。
     * 但取不到时也<b>不能静默丢弃</b>事件——那样上报方会以为成功，故显式失败返回（见方法体）。</p>
     */
    private final ObjectProvider<TrackRecorder> trackRecorderProvider;

    /** 公告只读端点（端侧不直连 system 表）：可见性口径收口在 {@code SysNoticeService}。 */
    private final SysNoticeService noticeService;

    @Override
    @GetMapping("/permissions")
    public R<List<String>> listPermissions(@RequestParam("userId") Long userId) {
        return R.ok(permissionService.listPermissions(userId));
    }

    @Override
    @GetMapping("/role-codes")
    public R<List<String>> listRoleCodes(@RequestParam("userId") Long userId) {
        return R.ok(permissionService.listRoleCodes(userId));
    }

    /**
     * 平台用户判定（供 ai 的 {@code PlatformUserChecker} 实现复用）。
     *
     * <p>直接委托 {@code SysPermissionService#isPlatformUser}——判定口径（用户类型/启用/未删除）
     * 与租户忽略（该方法内部 {@code TenantContext.executeIgnore}）都在 service 一处，本端点只做路由，
     * 不在传输层重写一遍查询条件。</p>
     *
     * @param userId 用户 ID
     * @return 是平台用户返回 {@code true} 的统一响应体
     */
    @Override
    @GetMapping("/platform-user")
    public R<Boolean> isPlatformUser(@RequestParam("userId") Long userId) {
        return R.ok(permissionService.isPlatformUser(userId));
    }

    @Override
    @GetMapping("/routes")
    public R<List<RouteResp>> listRoutes(@RequestParam("userId") Long userId) {
        return R.ok(menuService.buildRoutes(userId));
    }

    @Override
    @GetMapping("/user-by-username")
    public R<SysUserDto> getUserByUsername(@RequestParam("username") String username) {
        return R.ok(UserViewConverter.toDto(userService.getByUsername(username)));
    }

    /**
     * 按 ID 取用户（供 auth 的第三方回调等<b>匿名</b>链路使用）。
     *
     * <p>匿名链路必然没有网关签发的 {@code X-Tenant-Id}（{@code SaTokenGatewayAuthProvider}
     * 仅在登录后签发），而 {@code /auth/social/callback/**} 又在网关白名单内，故这里必须走
     * {@code getByIdGlobal}（内部 {@code TenantContext.executeIgnore}）——否则租户拦截器
     * fail-closed 会抛「缺少租户上下文」，第三方登录直接失败。与同文件其余 6 个端点一致：
     * 租户忽略留在 service 一处，本端点只做路由。</p>
     *
     * @param userId 用户 ID
     * @return 用户统一响应体
     */
    @Override
    @GetMapping("/user-by-id")
    public R<SysUserDto> getUserById(@RequestParam("userId") Long userId) {
        return R.ok(UserViewConverter.toDto(userService.getByIdGlobal(userId)));
    }

    @Override
    @GetMapping("/user-by-phone")
    public R<SysUserDto> getUserByPhone(@RequestParam("phone") String phone) {
        return R.ok(UserViewConverter.toDto(userService.getByPhone(phone)));
    }

    @Override
    @GetMapping("/update-last-login")
    public R<Void> updateLastLoginTime(@RequestParam("userId") Long userId) {
        userService.updateLastLoginTime(userId);
        return R.ok();
    }

    @Override
    @GetMapping("/search-users")
    public R<List<SysUserDto>> searchUsers(@RequestParam("keyword") String keyword,
            @RequestParam("tenantId") Long tenantId) {
        return R.ok(UserViewConverter.toUserDtoList(userService.searchUsers(keyword, tenantId)));
    }

    @Override
    @GetMapping("/user-count")
    public R<Long> countUsers(@RequestParam("tenantId") Long tenantId) {
        return R.ok(userService.countUsers(tenantId));
    }

    @Override
    @GetMapping("/config-by-key")
    public R<ConfigValue> getConfigByKey(@RequestParam("configKey") String configKey) {
        ConfigValue value = new ConfigValue();
        value.setConfigKey(configKey);
        SysConfig config = configMapper.selectOne(new LambdaQueryWrapper<SysConfig>()
            .eq(SysConfig::getConfigKey, configKey), false);
        if (config == null) {
            // 参数缺失是合法的读侧默认值（调用方据此走缺省），但配置键写错时表现完全相同，
            // 留一条 debug 便于定位「开关怎么都不生效」
            log.debug("内部读取系统参数不存在，按空值返回：configKey={}",
                LogSanitizer.sanitize(configKey));
        }
        String rawValue = config == null ? "" : config.getConfigValue();
        // 密钥/口令类参数禁止经 internal 出网（纵深防御：即使凭证被泄露，密钥也不得明文返回）。
        // 判据与形态统一由 ConfigValueMasker 提供，与列表页完全一致（详见该类注释的选择理由）。
        // 已核验 auth 经本接口仅读取非敏感键（LOGIN_*/SMS_CODE_*/SMS_TEMPLATE_ID），不受影响；
        // 短信/邮件等密钥由 system 本地缓存直读，不走本接口。
        value.setConfigValue(ConfigValueMasker.mask(configKey, rawValue));
        return R.ok(value);
    }

    @Override
    @PostMapping("/verify-password")
    public R<Boolean> verifyPassword(@Valid @RequestBody PasswordVerifyReq req) {
        requireVerifyNotExceeded(req.getUserId());
        return R.ok(userService.verifyPassword(req.getUserId(), req.getRawPassword()));
    }

    /**
     * 密码校验频控：INCR + 首次设置过期时间。INCR 与 EXPIRE 非原子，
     * 极端并发下可能少设一次过期（键更早过期，窗口变短），仅放宽限制方向，
     * 不会出现超窗累积，可接受；不做 Lua 以保持最小改动。
     *
     * @param userId 用户 ID
     */
    private void requireVerifyNotExceeded(Long userId) {
        String key = VERIFY_PASSWORD_LIMIT_KEY + userId;
        long attempts = CacheUtils.increment(key, 1);
        if (attempts == 1L) {
            CacheUtils.expire(key, VERIFY_PASSWORD_WINDOW);
        }
        if (attempts > VERIFY_PASSWORD_MAX_PER_MINUTE) {
            throw new BusinessException(GlobalErrorCode.TOO_MANY_REQUESTS,
                "密码校验过于频繁，请稍后重试");
        }
    }

    @Override
    @GetMapping("/social-auth-config")
    public R<SocialAuthConfig> getSocialAuthConfig(@RequestParam("source") String source) {
        return R.ok(socialConfigReader.read(source));
    }

    @Override
    @GetMapping("/social-auth-configs")
    public R<List<SocialAuthConfig>> listSocialAuthConfigs() {
        return R.ok(socialConfigReader.listEnabled());
    }

    @Override
    @GetMapping("/social-binding")
    public R<SysUserSocialDto> getSocialBinding(@RequestParam("platform") String platform,
        @RequestParam("openId") String openId) {
        return R.ok(UserViewConverter.toDto(socialBindService.getByPlatformAndOpenId(platform, openId)));
    }

    @Override
    @GetMapping("/social-user-bound")
    public R<Boolean> isSocialUserBound(@RequestParam("userId") Long userId,
        @RequestParam("platform") String platform) {
        return R.ok(socialBindService.isUserBound(userId, platform));
    }

    @Override
    @GetMapping("/social-account-bound")
    public R<Boolean> isSocialAccountBound(@RequestParam("platform") String platform,
        @RequestParam("openId") String openId) {
        return R.ok(socialBindService.isAccountBound(platform, openId));
    }

    @Override
    @PostMapping("/social-bind-save")
    public R<Void> saveSocialBinding(@Valid @RequestBody SocialBindSaveReq req) {
        SysUserSocial social = new SysUserSocial();
        social.setUserId(req.getUserId());
        social.setPlatform(req.getPlatform());
        social.setOpenId(req.getOpenId());
        social.setNickname(req.getNickname());
        social.setAvatar(req.getAvatar());
        social.setAccessToken(req.getAccessToken());
        socialBindService.save(social);
        return R.ok();
    }

    @Override
    @PostMapping("/social-unbind")
    public R<Void> unbindSocial(@RequestParam("userId") Long userId,
        @RequestParam("platform") String platform) {
        socialBindService.unbind(userId, platform);
        return R.ok();
    }

    @Override
    @GetMapping("/social-bindings")
    public R<List<SysUserSocialDto>> listSocialBindings(@RequestParam("userId") Long userId) {
        return R.ok(UserViewConverter.toSocialDtoList(socialBindService.listByUserId(userId)));
    }

    /**
     * 接收 auth/ai 上报的操作/登录日志并落 {@code sys_log}。
     *
     * <p>直接委托容器内的 {@link LogDao}（system 侧为 {@code DbLogProviders.DbLogDao}），
     * 因此 {@code LogRecord → sys_log} 的字段映射全仓只有一份，本端点不做任何二次映射。
     * 刻意不加 {@code @Log}：否则上报一条日志会再触发一条日志采集，形成自反馈放大。</p>
     *
     * <p>异常不吞：{@code LogDao} 落库失败直接上抛，由全局异常处理器转成 HTTP 200 + {@code R.code}，
     * 调用方（{@code RemoteLogDao}）据 {@code success=false} 上抛并记完整堆栈。</p>
     */
    @Override
    @PostMapping("/log-ingest")
    public R<Void> ingestLog(@RequestBody LogRecord logRecord) {
        logDao.add(logRecord);
        return R.ok();
    }

    /**
     * 接收 auth 等无落库能力的服务上报的后端业务埋点事件。
     *
     * <p>只把事件交给容器内的 {@link TrackRecorder}（starter 的唯一写入口，未登记事件码在此被拒绝），
     * 因此「事件码登记校验 → 有界队列 → 消费者线程 → {@code SysTrackEventSink} 落库」全仓只有一份实现，
     * 本端点不做任何二次映射。刻意不加 {@code @Log}：否则一次埋点上报会再触发一条操作日志采集。</p>
     *
     * <p>异常不吞：埋点未启用时显式抛错（{@code R.success=false}），由调用方记完整堆栈——
     * 若静默返回成功，「登录事件没落库」将没有任何痕迹。</p>
     */
    @Override
    @PostMapping("/track-ingest")
    public R<Void> ingestTrackEvents(@RequestBody List<TrackEvent> events) {
        TrackRecorder recorder = trackRecorderProvider.getIfAvailable();
        if (recorder == null) {
            throw new BusinessException("埋点未启用，无法接收事件上报（请检查 ypbin.tracking.enabled）");
        }
        recorder.record(events);
        return R.ok();
    }

    @Override
    @PostMapping("/user-register")
    public R<SysUserDto> registerUser(@Valid @RequestBody UserRegisterReq req) {
        return R.ok(UserViewConverter.toDto(userService.registerUser(req)));
    }

    @Override
    @PostMapping("/user-get-or-create")
    public R<SysUserDto> getOrCreateUserByUsername(@RequestParam("username") String username,
        @RequestParam(value = "nickname", required = false) String nickname,
        @RequestParam(value = "avatar", required = false) String avatar,
        @RequestParam("userType") String userType,
        @RequestParam("defaultRealName") String defaultRealName) {
        // 内部链路无租户身份头：显式忽略租户过滤，否则插件 fail-closed 会直接抛「缺少租户上下文」
        SysUser user = TenantContext.executeIgnore(() -> userService.getOne(
            new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)));
        if (user == null) {
            // 端侧标识与展示名必须由调用方显式给出：**不做静默默认**。
            // 理由（2026-09-18 复核教训）：默认值会静默决定落库语义，调用方漏传时表现为
            // 「展示名变成了内部账号名」这类对外可见的回归，而构建与用例都不会发现。
            if (!StringUtils.hasText(userType)) {
                throw new BusinessException("userType 不能为空：新建用户的端侧标识必须由调用方显式给出");
            }
            if (!StringUtils.hasText(defaultRealName)) {
                throw new BusinessException(
                    "defaultRealName 不能为空：新建用户在未传昵称时的展示名必须由调用方显式给出");
            }
            user = new SysUser();
            user.setUsername(username);
            user.setRealName(StringUtils.hasText(nickname) ? nickname : defaultRealName);
            user.setNickname(nickname);
            user.setAvatar(avatar);
            user.setUserType(userType);
            user.setPassword(PasswordEncoderUtil.encode(UUID.randomUUID().toString()));
            user.setStatus(UserStatusEnum.ENABLED.getCode());
            // 写入同样必须忽略租户：sys_user 不在 ignore-tables，匿名内部链路没有身份头，
            // 漏掉这一层会在 INSERT 时被租户插件 fail-closed 拒绝（查询成功、写入失败）
            SysUser created = user;
            if (!TenantContext.executeIgnore(() -> userService.save(created))) {
                throw new BusinessException("用户创建失败：username=" + username);
            }
            // 内部直插绕过 SysUserServiceImpl 的写路径，必须自行失效永久缓存（含「不存在」哨兵）
            SysCache.evictUser(created.getId(), username);
            if (StringUtils.hasText(created.getPhone())) {
                SysCache.evictUserByPhone(created.getPhone());
            }
        } else {
            boolean updated = false;
            if (StringUtils.hasText(nickname) && !nickname.equals(user.getNickname())) {
                user.setNickname(nickname);
                user.setRealName(nickname);
                updated = true;
            }
            if (StringUtils.hasText(avatar) && !avatar.equals(user.getAvatar())) {
                user.setAvatar(avatar);
                updated = true;
            }
            SysUser changed = user;
            if (updated && !TenantContext.executeIgnore(() -> userService.updateById(changed))) {
                throw new BusinessException("用户资料更新失败：userId=" + user.getId());
            }
            if (updated) {
                SysCache.evictUser(user.getId(), user.getUsername());
                if (StringUtils.hasText(user.getPhone())) {
                    SysCache.evictUserByPhone(user.getPhone());
                }
            }
        }
        return R.ok(UserViewConverter.toDto(user));
    }

    @Override
    @PostMapping("/user-update-profile")
    public R<SysUserDto> updateUserProfile(@RequestParam("userId") Long userId,
        @RequestParam(value = "nickname", required = false) String nickname,
        @RequestParam(value = "avatar", required = false) String avatar,
        @RequestParam(value = "phone", required = false) String phone) {
        // 同上：内部链路无租户上下文，必须显式忽略租户过滤
        SysUser user = TenantContext.executeIgnore(() -> userService.getById(userId));
        if (user == null) {
            return R.fail("用户不存在");
        }
        String oldPhone = user.getPhone();
        boolean updated = false;
        if (StringUtils.hasText(nickname)) {
            user.setNickname(nickname.trim());
            user.setRealName(nickname.trim());
            updated = true;
        }
        if (StringUtils.hasText(avatar)) {
            user.setAvatar(avatar.trim());
            updated = true;
        }
        if (StringUtils.hasText(phone)) {
            user.setPhone(phone.trim());
            updated = true;
        }
        if (updated) {
            if (!TenantContext.executeIgnore(() -> userService.updateById(user))) {
                return R.fail("用户资料更新失败");
            }
            // 内部更新绕过 SysUserServiceImpl 的写路径：旧/新手机号与用户快照都必须失效
            SysCache.evictUser(user.getId(), user.getUsername());
            if (StringUtils.hasText(oldPhone)) {
                SysCache.evictUserByPhone(oldPhone);
            }
            if (StringUtils.hasText(user.getPhone())) {
                SysCache.evictUserByPhone(user.getPhone());
            }
        }
        return R.ok(UserViewConverter.toDto(user));
    }

    // ---------- 空间：跨服务只读/写入通道 ----------
    //
    // 这几个端点的职责边界：**只做投影与参数装配**，业务校验全部由 spaceService /
    // spaceRelationService 承担（空间存在性、租户隔离、类型合法性、主空间唯一、防成环）。
    // 内部端点重复一遍校验会形成第二套口径——两处漂移后「管理页能建、内部调用能越界」。

    @Override
    public R<SysSpaceDto> getSpaceById(Long spaceId) {
        if (spaceId == null) {
            return R.fail("空间 ID 不能为空");
        }
        SpaceResp space;
        try {
            space = spaceService.getSpace(spaceId);
        } catch (BusinessException e) {
            // 空间不存在按失败返回（调用方要能区分「查询失败」与「确实没有空间」）
            return R.fail(e.getMessage());
        }
        return R.ok(SpaceViewConverter.toDto(space));
    }

    @Override
    public R<List<SysSpaceDto>> listSpaces() {
        return R.ok(flattenTree(spaceService.tree()).stream()
            .map(SpaceViewConverter::toDto)
            .toList());
    }

    @Override
    public R<Integer> syncSpaceRelations(SpaceSyncReq req) {
        if (req == null || req.getTargetId() == null) {
            return R.fail("同步请求缺少业务对象 ID");
        }
        return R.ok(spaceRelationService.syncTargetSpaces(req));
    }

    @Override
    public R<Map<Long, List<SysSpaceRelationDto>>> listSpaceRelationsByTargets(String targetType,
        List<Long> targetIds) {
        // 复用 service 的批量分组结果，再逐条转 DTO（转换只做字段投影，不再查库）
        Map<Long, List<SpaceRelationResp>> grouped =
            spaceRelationService.listByTargets(targetType, targetIds);
        Map<Long, List<SysSpaceRelationDto>> result = new LinkedHashMap<>();
        grouped.forEach((targetId, list) -> result.put(targetId,
            list.stream().map(SpaceViewConverter::toDto).toList()));
        return R.ok(result);
    }

    @Override
    public R<List<SysSpaceRelationDto>> listSpaceRelationsByTarget(String targetType,
        Long targetId) {
        SpaceRelationQuery query = new SpaceRelationQuery();
        query.setTargetType(targetType);
        query.setTargetId(targetId);
        try {
            List<SpaceRelationResp> relations = spaceRelationService.listByTarget(query);
            return R.ok(relations.stream().map(SpaceViewConverter::toDto).toList());
        } catch (BusinessException e) {
            return R.fail(e.getMessage());
        }
    }

    @Override
    public R<List<Long>> listSpaceSubtreeIds(Long spaceId) {
        if (spaceId == null) {
            return R.fail("空间 ID 不能为空");
        }
        return R.ok(spaceService.listSubtreeIds(spaceId));
    }

    @Override
    public R<List<Long>> listSpaceTargetIdsBySpace(Long spaceId, String targetType) {
        if (spaceId == null) {
            return R.fail("空间 ID 不能为空");
        }
        return R.ok(spaceRelationService.listTargetIdsBySpaceTree(spaceId, targetType));
    }

    @Override
    public R<Map<Long, Map<String, Long>>> countSpaceRelationsBySpaceTrees(List<Long> spaceIds) {
        return R.ok(spaceRelationService.countBySpaceTrees(spaceIds));
    }

    @Override
    public R<Void> sendInboxMessage(InboxMessageSendReq req) {
        // 收件人必须是**该租户下真实存在的用户**：否则站内信会写进库而收件人永远看不到
        // （投递记录却标成 SENT）——那是「静默失效」。这里显式校验并返回失败 R，由调用方记为失败。
        SysUser receiver = TenantContext.executeWithTenant(req.getTenantId(),
            () -> userService.getById(req.getReceiverUserId()));
        if (receiver == null) {
            log.warn("站内信收件人不存在（或被逻辑删除）：tenantId={} receiverUserId={}",
                req.getTenantId(), req.getReceiverUserId());
            return R.fail("收件人不存在或不属于该租户：userId=" + req.getReceiverUserId());
        }
        SysMessage message = new SysMessage();
        message.setId(IdWorker.getId());
        message.setTenantId(req.getTenantId());
        message.setReceiverUserId(req.getReceiverUserId());
        message.setTitle(req.getTitle());
        message.setContent(req.getContent());
        message.setMessageType(MESSAGE_TYPE_SYSTEM_NOTICE);
        message.setReadStatus(MESSAGE_STATUS_UNREAD);
        LocalDateTime now = LocalDateTime.now();
        message.setCreateTime(now);
        message.setUpdateTime(now);
        message.setStatus(EntityStatus.ENABLED.getCode());
        message.setIsDeleted(0);
        try {
            TenantContext.runWithTenant(req.getTenantId(),
                () -> messageMapper.insertNoticeMessage(message));
        } catch (RuntimeException ex) {
            // 记完整堆栈：否则「站内信一直收不到」只能靠猜
            log.error("站内信写入失败：tenantId={} receiverUserId={} title={}",
                req.getTenantId(), req.getReceiverUserId(), LogSanitizer.sanitize(req.getTitle()), ex);
            return R.fail("站内信写入失败：" + ex.getMessage());
        }
        return R.ok();
    }

    @Override
    public R<Void> sendMail(MailSendReq req) {
        try {
            mailService.sendText(req.getTo(), req.getSubject(), req.getContent());
        } catch (RuntimeException ex) {
            // 邮件网关 500 / SMTP 超时等：原样把原因带回给调用方（它是唯一知道重试策略的一方），
            // 这里仍记完整堆栈——两处都要留痕，否则排障时只能看到「投递失败了」而不知道为什么
            log.error("邮件发送失败：to={} subject={}",
                LogSanitizer.sanitize(req.getTo()), LogSanitizer.sanitize(req.getSubject()), ex);
            return R.fail("邮件发送失败：" + ex.getMessage());
        }
        return R.ok();
    }

    @Override
    public R<Integer> bindSpaceRelations(Long spaceId, String targetType, List<Long> targetIds,
        Integer isPrimary, Boolean clearOthers, String remark) {
        SpaceBindReq req = new SpaceBindReq();
        req.setTargetType(targetType);
        req.setTargetIds(targetIds);
        req.setIsPrimary(isPrimary);
        req.setClearOthers(clearOthers);
        req.setRemark(remark);
        try {
            return R.ok(spaceRelationService.bind(spaceId, req));
        } catch (BusinessException e) {
            return R.fail(e.getMessage());
        }
    }

    @Override
    public R<Integer> unbindSpaceRelations(Long spaceId, String targetType,
        List<Long> targetIds) {
        try {
            return R.ok(spaceRelationService.unbind(spaceId, targetType, targetIds));
        } catch (BusinessException e) {
            return R.fail(e.getMessage());
        }
    }

    @Override
    @PostMapping("/sms-send")
    public R<Void> sendSms(@RequestBody SmsSendReq req) {
        if (req == null || !StringUtils.hasText(req.getPhone())
            || !StringUtils.hasText(req.getTemplateId())) {
            return R.fail("短信发送参数不完整：手机号与模板不能为空");
        }
        SmsService smsService = smsServiceProvider.getIfAvailable();
        if (smsService == null) {
            // 厂商依赖/配置缺失必须暴露：返回成功会让调用方把验证码留在缓存，用户永远收不到短信
            log.error("短信服务未配置（sms4j 未引入或厂商未配置），拒绝发送：phone={}",
                LogSanitizer.sanitize(maskPhone(req.getPhone())));
            return R.fail("短信服务未配置，请先完成短信厂商配置");
        }
        Map<String, String> variables = req.getVariables() == null ? Map.of() : req.getVariables();
        boolean sent = smsService.sendByTemplate(req.getPhone(), req.getTemplateId(), variables);
        if (!sent) {
            log.error("短信发送失败（厂商返回 false）：phone={}, templateId={}",
                LogSanitizer.sanitize(maskPhone(req.getPhone())), LogSanitizer.sanitize(req.getTemplateId()));
            return R.fail("短信发送失败，请检查短信厂商配置");
        }
        return R.ok();
    }

    /**
     * 手机号脱敏（日志用）：保留前 3 位与后 4 位。
     *
     * @param phone 手机号
     * @return 脱敏后的手机号
     */
    private static String maskPhone(String phone) {
        return phone.length() <= 7 ? "****"
            : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    /**
     * 把空间树拍平成列表（父在前、子在后，**先序**）。
     *
     * <p><b>为什么用显式栈而不是递归</b>：递归版本每次调用都新建一个 {@code ArrayList}
     * 再 {@code addAll}，深层树上是 O(n²) 的拷贝；且一旦数据异常成环会直接
     * {@code StackOverflowError}（基座 {@code TreeUtils.flatten} 的注释正是为此改用迭代）。
     * 这里用显式栈 + 逆序入栈保证先序输出，与基座口径一致。</p>
     *
     * @param roots 树的根节点列表
     * @return 拍平后的列表（父在前、子在后）
     */
    private List<SpaceResp> flattenTree(List<SpaceResp> roots) {
        List<SpaceResp> result = new ArrayList<>();
        if (roots == null || roots.isEmpty()) {
            return result;
        }
        Deque<SpaceResp> stack = new ArrayDeque<>();
        // 逆序入栈：保证出栈顺序与 roots 原序一致
        for (int i = roots.size() - 1; i >= 0; i--) {
            stack.push(roots.get(i));
        }
        Set<Long> visited = new HashSet<>();
        while (!stack.isEmpty()) {
            SpaceResp node = stack.pop();
            // 防成环：树理论上不成环，但脏数据下也不能让本方法死循环
            if (node == null || (node.getId() != null && !visited.add(node.getId()))) {
                continue;
            }
            result.add(node);
            List<SpaceResp> children = node.getChildren();
            if (children == null || children.isEmpty()) {
                continue;
            }
            for (int i = children.size() - 1; i >= 0; i--) {
                stack.push(children.get(i));
            }
        }
        return result;
    }

    @Override
    @GetMapping("/notice-published-list")
    public R<List<NoticeResp>> listPublishedNotices(
        @RequestParam(value = "clientId", required = false) String clientId) {
        // 可见性口径（已发布 + 未过期 + 客户端投放）收口在 SysNoticeService，本端点只做路由
        return R.ok(noticeService.listPublishedNotices(clientId));
    }

    @Override
    @GetMapping("/notice-published-detail")
    public R<NoticeResp> getPublishedNotice(@RequestParam("id") Long id,
        @RequestParam(value = "clientId", required = false) String clientId) {
        return R.ok(noticeService.getPublishedNotice(id, clientId));
    }
}
