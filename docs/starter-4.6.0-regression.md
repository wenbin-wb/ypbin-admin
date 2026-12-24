# starter 4.5.0 / 4.6.0 升级回归清单（本仓结论）

> 升级背景：starter 4.4.0 → 4.6.0（4.5.0 平台与安全收口 + 4.6.0 功能增强）。
> 本清单记录宿主侧必须人工核对的可见行为变更与部署后验收动作；单测覆盖不到的部分在部署验收时逐条勾掉。

## 1) 平台依赖基线（4.5.0）

- starter 4.6.0 依赖 `spring-boot 4.2.1` / `spring-cloud 2026.0.1`（openfeign 5.1.1）/ `spring-ai 2.1.1`。
- 本仓根 `pom.xml` 已对齐：`spring-boot.version=4.2.1`、`spring-ai-bom=2.1.1`，并导入
  `spring-cloud-dependencies:2026.0.1`；`ypbin-system-api` 删除硬编码 openfeign 5.0.4。
- 部署后验收：`mvn dependency:tree` 检查 Boot 为 4.2.1、spring-core 为 7.1.x、openfeign 为 5.1.1。

## 2) 操作日志异步执行器（4.5.0）

- `LogEventListener` 改为 log 模块自管有界执行器（线程名 `ypbin-log-*`，配置 `ypbin.log.async` /
  `async-pool-size` / `async-queue-capacity`），不再依赖宿主 `@EnableAsync`。
- 本仓 `LogAsyncWiringTest` 已改为断言 log 自管执行器并提供 `LogExecutorHolder` Bean。
- 部署后验收：操作日志落库不在业务请求线程；`ypbin-log-*` 线程可见；队列满时按 CallerRuns 不丢日志。

## 3) XXL-JOB GLUE 默认关闭（4.5.0）

- `ypbin.xxl-job.glue-enabled` 默认 false。本仓使用 `@XxlJob` Bean 任务（不是 GLUE 源码下发），
  保持默认即可；如确实使用 GLUE 任务需显式开启。
- 部署后验收：调度中心现有 bean 任务正常执行。

## 4) i18n LocaleResolver（4.5.0）

- starter 的 `ParamHeaderLocaleResolver` 现在真正替换 Boot 默认解析器，`?lang=` 参数生效。
- 部署后验收：带 `?lang=` 与 `Accept-Language` 的接口返回对应语言；若依赖旧的「仅 Accept-Language」行为，
  需显式配置 `ypbin.i18n.header-name` 或提供 `localeResolver` Bean。

## 5) 可重复读请求体（4.5.0）

- `ypbin.web.repeatable-read` 修复表单请求参数丢失；返回的 `getParameterMap()` 为不可变视图，
  `getParameterValues` 返回副本。本仓配置 `repeatable-read.enabled` 未显式开启时不受影响；
  如开启需回归表单/签名/加解密入口。
- 部署后验收：表单类接口参数齐全、无 `UnsupportedOperationException`。

## 6) AI 伞开关（4.5.0）

- `ypbin.ai.enabled=false` 现在作用于 chat/rag/vector-store/memory/tool 与流式用量告警的全部自动装配。
- 部署后验收：关闭 AI 开关后上述 Bean 不装配、相关接口返回「AI 模块未启用」。

## 7) 网关与 Feign（4.5.0）

- 白名单路径归一化（编码分隔符/矩阵参数/点段）防绕过；Feign 降级透传下游业务错误码与文案；
  `X-Gateway-Signed` / `X-Internal-Token` 默认脱敏。
- 部署后验收：网关白名单路由正常；下游业务拒绝（如库存不足/无权限）不再变成 500 +「远程服务暂不可用」；
  日志中没有网关内部令牌原文。

## 8) 数据权限/租户收紧（4.5.0）

- `INSERT ... SELECT` 补数据范围；`UPDATE/DELETE` 带 JOIN 时 fail-closed；显式 tenant_id upsert 改写租户列被拒绝。
- 本仓数据访问服务不存在 `update(null, wrapper)` 无 WHERE 的调用（已静态核对）；`refreshSubtreeLevel`
  等 `UPDATE ... JOIN` 语句不在 `@DataPermission` 作用域内。
- 部署后验收：租户隔离、数据范围查询/更新无回归；带 JOIN 的更新调用出现在数据权限作用域时被显式拒绝。

## 9) 上传、导出与日志脱敏（4.5.0）

- 本地上传扩展名白名单/路径遍历防护、Excel sheetName 与公式注入防护、操作日志按键脱敏。
- 部署后验收：上传可执行/脚本后缀被拒；导出 `= + - @` 开头文本不触发公式；日志中口令/token 显示为掩码。

## 10) 4.6.0 默认行为

- `BlockAttackInnerInterceptor`、`OptimisticLockerInnerInterceptor` 默认开启；未发现本仓无 WHERE 的
  `update/delete`（已静态扫描）；实体没有 `@Version` 字段，暂不涉及乐观锁。
- `SecurityHeadersFilter` 默认开启（`X-Frame-Options: SAMEORIGIN` 等）；默认种子菜单 iframe 为同源相对路径，不受影响；
  若接入跨源 iframe 需配置 `ypbin.web.security-headers.headers` 或关闭对应头。
- `RequestIdMdcFilter` 默认开启，会回写 `X-Request-Id` 并写入 MDC；日志链路确认无冲突。
- 部署后验收：全表更新/删除被拒；iframe 嵌入正常；响应头出现 `X-Content-Type-Options` 等；日志带 requestId。

## 11) SSE 帧格式（Spring Framework 7.1）

- 错误帧由 `data:` 变为 `data: `（冒号后一个空格）。前端 `ypbin-admin-ui` 的 `chat.ts` 已按 SSE 规范
  只剥离一个前导空格（兼容新旧格式并补单测）。
- 站内信 SSE（`ypbin-admin-ui` / `ypbin-iot-ui` 的 `store/message.ts`）已改为 fetch 流式客户端：
  记录服务端事件 `id:`，断线重连时把最后一个事件 ID 放进 `Last-Event-ID` 请求头，接入 starter 4.6.0
  的 `SseEventStore` 补推；`ypbin-system.yaml` 显式配置 `sse.event-store.capacity-per-audience: 100`。
- 部署后验收：AI 流式对话逐字输出无多余前导空格，`event:error` 文案正确。
