/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.modules.ai.service.impl;

import cn.ypbin.admin.modules.ai.config.AiStreamProperties;
import cn.ypbin.admin.modules.ai.entity.AiKnowledgeBase;
import cn.ypbin.admin.modules.ai.mapper.AiKnowledgeBaseMapper;
import cn.ypbin.admin.modules.ai.service.AiWidgetService;
import cn.ypbin.starter.ai.chat.AiChatService;
import cn.ypbin.starter.core.exception.BusinessException;
import cn.ypbin.starter.tenant.core.TenantContext;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

import reactor.core.publisher.Mono;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 网页挂件服务实现。
 *
 * @author wenbin
 * @since 2026-08-18
 */
@Service
@RequiredArgsConstructor
public class AiWidgetServiceImpl implements AiWidgetService {

    private static final Logger log = LoggerFactory.getLogger(AiWidgetServiceImpl.class);

    private static final int TOKEN_BYTES = 16;

    private final AiKnowledgeBaseMapper kbMapper;
    private final ObjectProvider<AiChatService> aiChatServiceProvider;

    /** SSE/匿名问答超时配置 */
    private final AiStreamProperties aiStreamProperties;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String setWidgetEnabled(Long knowledgeBaseId, boolean enabled) {
        AiKnowledgeBase kb = kbMapper.selectById(knowledgeBaseId);
        if (kb == null) {
            throw new BusinessException("知识库不存在");
        }
        // 用 UpdateWrapper 显式 set（含 null），否则 MyBatis-Plus 默认字段策略会忽略
        // null 字段，导致停用时令牌不被清除（残留旧值）。
        LambdaUpdateWrapper<AiKnowledgeBase> uw = new LambdaUpdateWrapper<>();
        uw.eq(AiKnowledgeBase::getId, knowledgeBaseId);
        String token = null;
        if (enabled) {
            token = generateToken();
            uw.set(AiKnowledgeBase::getWidgetToken, token);
            uw.set(AiKnowledgeBase::getWidgetEnabled, 1);
        } else {
            uw.set(AiKnowledgeBase::getWidgetToken, null);
            uw.set(AiKnowledgeBase::getWidgetEnabled, 0);
        }
        uw.set(AiKnowledgeBase::getUpdateTime, LocalDateTime.now());
        kbMapper.update(null, uw);
        return token;
    }

    @Override
    public Map<String, Object> getConfig(String token) {
        AiKnowledgeBase kb = requireEnabledKb(token);
        return Map.of("name", kb.getName(), "enabled", true,
            "department", kb.getTenantId() != null ? String.valueOf(kb.getTenantId()) : "");
    }

    @Override
    public String ask(String token, String question) {
        AiKnowledgeBase kb = requireEnabledKb(token);
        AiChatService aiChatService = aiChatServiceProvider.getIfAvailable();
        if (aiChatService == null) {
            throw new BusinessException("AI 对话服务未配置，请先配置对话模型");
        }
        try {
            // 匿名请求无登录上下文：显式绑定知识库所属租户，保证 RAG 检索与 AI 调用在正确租户内
            // 每次访问独立 conversationId：固定成 widget-{kbId} 会让所有匿名访客共享 Memory 历史
            String conversationId = "widget-" + kb.getId() + "-" + UUID.randomUUID();
            List<String> tokens = TenantContext.executeWithTenant(kb.getTenantId(), () -> {
                Mono<List<String>> mono = aiChatService.chatWithKnowledge(
                        conversationId, question, String.valueOf(kb.getId()))
                    .collectList();
                return blockWithTimeout(mono);
            });
            return tokens == null ? "" : String.join("", tokens);
        } catch (IllegalStateException e) {
            if (isBlockTimeout(e)) {
                log.warn("[ypbin-ai] 挂件问答超时: token={}", token);
                throw new BusinessException("AI 响应超时，请稍后重试");
            }
            // 模型未配置/密钥缺失等环境问题：记录日志并向调用方暴露明确的业务错误（非静默降级）
            log.warn("[ypbin-ai] 挂件问答失败: token={} err={}", token, e.getMessage());
            throw new BusinessException("AI 模型未配置，请在【AI 配置】中添加对话模型");
        }
    }

    /**
     * 按令牌查找已启用挂件的知识库。
     *
     * <p>匿名请求无租户上下文，MyBatis-Plus 租户插件会自动追加 {@code tenant_id=NULL}，
     * 导致查不到任何记录。这里先用 {@code executeIgnore} 临时忽略租户过滤，仅凭唯一的
     * {@code widgetToken} 反查知识库记录；查询结果随后在 {@code ask} 中通过
     * {@code TenantContext.executeWithTenant(kb.tenantId)} 显式绑定租户执行，不绕过隔离。</p>
     */
    private AiKnowledgeBase requireEnabledKb(String token) {
        if (token == null || token.isBlank()) {
            throw new BusinessException("无效的挂件令牌");
        }
        List<AiKnowledgeBase> list = TenantContext.executeIgnore(
            () -> kbMapper.selectList(
                new LambdaQueryWrapper<AiKnowledgeBase>()
                    .eq(AiKnowledgeBase::getWidgetToken, token)
                    .eq(AiKnowledgeBase::getWidgetEnabled, 1)
                    .last("LIMIT 1")));
        if (list.isEmpty()) {
            throw new BusinessException("挂件未启用或令牌无效");
        }
        return list.get(0);
    }

    private String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /** 按 {@code ypbin.admin.ai.stream.anon-block-timeout-ms} 等待模型输出（<=0 表示不限）。 */
    private List<String> blockWithTimeout(Mono<List<String>> mono) {
        long timeoutMs = aiStreamProperties.getAnonBlockTimeoutMs();
        return timeoutMs > 0 ? mono.block(Duration.ofMillis(timeoutMs)) : mono.block();
    }

    /**
     * 判断是否 {@code block(Duration)} 超时：Reactor 以 cause 为 {@link TimeoutException} 的
     * {@link IllegalStateException} 抛出，消息前缀作为兜底（不同版本文案可能调整）。
     */
    private static boolean isBlockTimeout(IllegalStateException e) {
        if (e.getCause() instanceof TimeoutException) {
            return true;
        }
        String message = e.getMessage();
        return message != null && message.startsWith("Timeout on blocking read");
    }
}
