# 更新日志

本项目遵循[语义化版本](https://semver.org/lang/zh-CN/)：`主版本.次版本.修订号`。

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。

## [未发布]

### 变更（2026-12-25）· 1.2.0 开发版本

- Maven revision 升至 `1.2.0-SNAPSHOT`（与 main/boot/boot-miniapp 对齐）；下一次发布按 `v1.2.0` 系列 tag 进行。
- Release 工作流改为按 `pom.xml` 声明的 `ypbin-starter.version` 检出 starter Release tag，避免使用 master 的未发布快照。

### 变更（2026-12-22）· starter 4.6.0 平台对齐

- `ypbin-starter.version` 4.4.0 → 4.6.0；`spring-boot.version` 4.1.2 → 4.2.1；
  `spring-ai-bom` 2.0.2 → 2.1.1；新增 `spring-cloud-dependencies` 2026.0.1 BOM。
- 同步 main 的 starter 4.5.0/4.6.0 对齐、LogAsyncWiringTest 与 CI 修复。

### 修复（2026-11-30）· 小程序房间码（扫码进房二维码）不显示

- **根因**：`/miniapp/wx/qrcode` 自建立起就是空壳（恒定返回 `qrcodeUrl=""`，从未接入微信
  `getwxacodeunlimit`），端侧又把返回的**对象**当图片地址赋给 `<image :src>`（得到 `[object Object]`，
  既非空串也非有效 URL），两处叠加导致二维码区域白板且没有任何提示。
- **后端**：新增 `WechatMiniappQrcodeService` 真正调用微信接口 B（unlimited，无数量上限）：
  - `access_token` 按 appid 缓存到 Redis（比微信 `expires_in` 提前 5 分钟过期），被微信判定失效
    （40001/40014/42001）时强制刷新并重试一次；微信调用显式设置连接 5s / 读取 10s 超时。
  - 成功返回 `data:image/jpeg|png;base64,...`（按文件头识别 PNG），同一 scene/page 缓存一天；
    失败（凭据缺失、41030 页面未发布、45009 限流等）**显式抛业务异常并落 errcode 日志**，不再返回空串。
  - `WechatMiniappProperties` 从 `ypbin-auth` 迁到 `ypbin-common` 供 auth 与 miniapp 共用（auth 侧
    `mock-enabled` 语义与默认值不变），新增 `ypbin.wechat.miniapp.qrcode.*`（`check-path`、`env-version`）。
- **入房链路**：小程序码的 scene 由「房间 ID」改为**服务端签发的房间邀请令牌**（`CardtabInviteSupport`，
  与房间绑定、7 天有效、24 位随机十六进制）：
  - `joinRoom` 支持凭 `inviteToken` 反查房间直接入房，不再要求先调「房间详情」——该接口要求调用者已是
    成员，导致**非成员扫码必然失败**（`getRoomDetail` 被拒后 roomCode 为空，`joinRoom` 再报未找到房间）。
  - 口令开关语义收紧为「只拦凭房间号加入」：客户端自报 `joinType=QRCODE` 不再能绕过
    `allowPasscodeJoin`，必须持服务端签发的令牌。
  - 邀请令牌只随**成员视图**下发（匿名口令预览不带），分享卡片与小程序码同源携带该令牌。
- **端侧（CardTab）**：`getRoomQrcode` 取 `res.qrcodeUrl`（此前整包返回对象）；二维码按
  `room.inviteToken` 生成，切换房间时丢弃上一房间的码，`<image>` 补 `@error` 回落占位；
  join 页按 `scene=令牌` 入房、`code=房间号` 预填口令，首页扫码解析同步调整。
  家庭菜单端 `getRoomQrcode` 同样改为取 `qrcodeUrl` 字段并补 `@error`。
- **部署**：`deploy/nacos/ypbin-miniapp.yaml` 补 `ypbin.wechat.miniapp` 配置（与 auth 同一组
  `${WECHAT_MINIAPP_APPID}/${WECHAT_MINIAPP_SECRET}` 占位符，install.sh 已覆盖该文件的替换）；
  `deploy/docker-compose.yml` 给 `ypbin-miniapp` 容器注入这两个环境变量。
- **测试**：新增 `WechatMiniappQrcodeServiceTest`（13 条：凭据缺失显式失败、成功返回 data URI、
  缓存命中不调微信、scene/page 校验、失效凭据刷新重试一次、刷新后仍失败、41030/45009 错误可读、
  失败响应缺 Content-Type 时按体首字节识别 JSON、PNG 前缀识别、appid 一致性）、
  `CardtabInviteSupportTest`（6 条：令牌复用与续期、正反查、字符串化房间号容错、失效令牌拒绝）与
  `CardtabRoomJoinTest`（6 条：令牌入房免读详情、口令开关只拦非令牌、自报 QRCODE 不能绕过、无效令牌
  不回退按房间号查找、已结算房间拒绝、令牌按房间稳定）。

### 变更（2026-11-06）· starter 升级至 4.4.0

- `ypbin-starter.version` `4.2.1` → `4.4.0`：补齐 4.3.0 的访问黑名单/自动封禁、网关限流原子计数、
  CORS 安全默认等修复，以及 4.4.0 的审查修复（租户子查询、数据权限表别名、AI 客户端超时、
  `@PlatformAccess` 接口注解织入、RefText 预加载装配等）。本分支此前停在 4.2.1，缺整整一个次版本的
  安全修复。
- 登录/登出入口的客户端 IP 改用 `WebRequestUtils.clientIp(ClientIpResolver)`：`WebRequestUtils.ip()`
  在 4.4.0 已标记 `@Deprecated`——它无条件信任 `X-Forwarded-For` 首段，入口未清洗转发头时可被伪造，
  登录审计/埋点会记录假 IP。涉及 `AuthController`（登录/小程序登录/登出）、`SmsLoginController`、
  `SocialAuthController` 共 5 处。
  - **部署侧配套**：多个前置代理（OpenResty → 网关）场景需把 `ypbin.security.blocklist.trusted-proxies`
    配为代理网段，解析器才会从右往左跳过可信代理取真实客户端地址；不配则退化为直连地址（即代理 IP），
    与 4.3.0 起日志模块的口径一致。
- 升级后无需业务代码改动的部分（starter 侧行为修复，admin 当前用法均兼容）：`@PlatformAccess` 保持类级
  注解写法即可；Dict/RefText 绑定与预加载增强在已有 `DbDictProvider`/`DbRefTextProviders` 下自动生效；
  `SignResult` 保留原访问器与三参构造；AES 密钥走 `byte[]` 重载不受新增长度校验影响。

## [1.1.0] - 2026-11-10

### 新增（2026-11-05）· 访问黑名单（平台级）

- **规则维度**：支持 `IP` / `CIDR` / `USER_AGENT`（关键字）/ `PATH`（前缀）四类匹配。
  规则写库后全量下发到 Redis，由 starter 的网关 / Servlet 过滤器统一执行；不参与租户隔离
  （封禁对象是 IP，按租户隔离会导致同一 IP 在不同租户行为不一致）。
- **管理端**：规则增删改查、临时封禁 / 解除封禁、自动封禁记录、规则重新下发；
  权限码 `system:blocklist:list/add/edit/delete/ban/unban`，并下发到菜单种子。
- **自动封禁**：auth 按登录失败计数触发；网关地址不参与自动封禁，避免把入口自身封掉。
- **初始规则（2026-11-10）**：`002-data.sql` 内置 15 条常用规则——Actuator 敏感端点、
  `.env`、`.git/`、wp-admin、phpmyadmin、druid，以及 sqlmap / nikto / nmap / masscan /
  acunetix / gobuster 扫描器 UA；默认启用，可在管理端停用。
- **升级**：已有库执行 `deploy/sql/migration/2026-11-05-access-blocklist.sql`（幂等）；
  全新安装已包含在 `001-schema.sql` / `002-data.sql`。

### 新增（2026-11-08）· IP 归属地（ip2region 离线库）

- 接入 `ip2region` 离线库补齐 IP 归属地查询，不依赖外部 API。
- 登录与分享入口统一客户端 IP 解析，并补齐可信代理配置（2026-11-07）——
  仅信任受控代理传入的转发头，避免伪造 `X-Forwarded-For` 绕过黑名单与审计。

### 修复（2026-11-09）· 空间关联对象类型补充「岗位」

- 字典 `space_target_type` 增加 `post`（岗位）：岗位管理复用空间关联面板时
  `targetType=post` 不再返回 409。字典是取值单一来源，空间侧零代码。
- **已有库升级需执行** `deploy/sql/migration/2026-11-09-space-target-type-post.sql`（幂等）；
  全新安装已包含在 `002-data.sql`。

### 变更（2026-11-02）· 平台超管初始口令与强制首登改密

- **种子超管口令不再直接用于安装脚本部署**：`install.sh` 随机生成 `SUPER_ADMIN_INIT_PASSWORD`
  写入 `.env`（600），system 启动时用 BCrypt 写入种子账号；SQL 仍保留演示哈希供手工/开发部署，
  两种路径都要求首登改密。
- **新增 `sys_user.pwd_change_required`**：登录响应新增 `mustChangePassword`，网关在标记为真时
  只放行改密/登出/身份查询；自助改密后清零，管理员重置口令后置 1。
- **已有库升级需执行** `deploy/sql/migration/2026-11-02-user-pwd-change-required.sql`（幂等）——
  实体已包含新列，未执行会使用户查询 SQL 报 `Unknown column`。

### 变更（2026-10-18）· 跟随 ypbin-starter 4.0.0 下沉（issue #82/#83）

- **内部调用凭证改为 starter 官方守卫 + 官方 Feign 携带**：删除 `ypbin-system` 的
  `InternalTokenGuardInterceptor`/`InternalTokenGuardWebConfig`、`ypbin-system-api` 的
  `InternalTokenFeignConfiguration`/`InternalTokenConstants` 与 `ypbin-common` 的 `InternalProperties`。
  入站由 `ypbin.security.internal-token.guard-enabled=true` 装配（ENVELOPE 语义 `/internal/**`，与既有行为一致）；
  出站由 `ypbin.cloud.feign.internal-token` 的全局拦截器为每个 Feign 请求携带 `X-Internal-Token`。
  **配置键迁移**：`ypbin.internal.token` → `ypbin.security.internal-token.token`（旧键不再被读取）。
- **租户来源改为 starter 的 `IdentityTenantProvider`**：删除 `ypbin-common` 的
  `MicroserviceTenantProvider`/`MicroserviceTenantAutoConfiguration`，并从 `AutoConfiguration.imports`
  移除其登记（`RemoteLog`/`RemoteTrack` 两条保留）。
- **架构自检阈值同步下调**（`CodingRulesTest`）：导入类总数 392 → 387、`..provider..` 15 → 13，
  理由写在常量 javadoc 里（**是业务类删除导致的合法下降**，导入范围与模块清单未变）。

### 修复

- **`deploy/nacos/ypbin-common.yaml` 补 `ypbin.security.identity.trusted-source-token`（issue #78，P0）**：
  starter 3.6.0 起 `identity.enabled=true` 时该键缺失会**启动即失败**（`IllegalStateException`，fail-closed），
  而 `ypbin-auth` 只加载 `common` + `auth` 两份配置、后者不覆盖该键 ⇒ 按本仓模板部署的 auth 起不来。
  现补 `${GATEWAY_SIGN_TOKEN}`（与网关 `ypbin.gateway.auth.trusted-source-token` 同串；`install.sh`
  已把该占位符纳入 Nacos 导入替换清单，无需改脚本）。


### 修复

- **部署凭据卫生**（`deploy/`，反馈 UP-8/UP-9）：
  - compose 健康检查不再携带口令：Redis 改 `nc -z` 探端口、MySQL 改 `mysqladmin ping -h 127.0.0.1`——
    原 `redis-cli -a <口令>` / `mysqladmin -p<口令>` 会把口令写进 exec argv，`docker top` / `docker events` 可见；
  - XXL-JOB 调度中心不再内置默认口令：`deploy/sql/005-xxl-job.sql` 的 `admin` 密码哈希改为
    部署期占位符 `${XXL_JOB_ADMIN_PASSWORD_HASH}`，`install.sh` 随机生成口令（不复用 `MYSQL_ROOT_PASSWORD`，
    写入 `.env` 的 `XXL_JOB_ADMIN_PASSWORD`，部署日志一次性提示）并在导入前替换（仅非注释行）；
  - XXL-JOB 控制台默认只绑回环（`INTERNAL_BIND_ADDR` 可覆盖）。
- **install.sh Nacos 配置导入两处缺陷**（反馈 UP-6/UP-7）：
  - 占位符替换限定非注释行：`/^[[:space:]]*#/!`，注释里的 `${...}` 保持原样，真实凭据不再进入配置存储的注释文本；
  - `NACOS_DIR` 按脚本自身位置解析（`SCRIPT_DIR/nacos`，与检出目录名解耦），fork（如 `ypbin-iot`）不再静默不导入
    自己的配置；模板缺失时输出明确的 warn（含期望路径）而非静默跳过；
  - 配置导入自动枚举 `deploy/nacos/*.yaml`（清单不再手写），渲染临时文件改 `mktemp`（600）+ 用后即删 + EXIT trap 兜底。
- **部署文档同步**（`docs/microservice-deployment.md`）：XXL-JOB 初始口令改为指向 `.env` 的
  `XXL_JOB_ADMIN_PASSWORD`，不再写"默认 admin/123456"。

### 新增

- **埋点事件目录分层：新增 admin 的 project 层目录**（`ypbin-common/src/main/resources/META-INF/ypbin/tracking-events.json`）。
  承接从 starter 的 base 目录**迁出**的业务示例事件 `system.user.export`（starter 侧同批把它从 `docs/tracking-events.json` 移除）。
  运行时仍是「base + 宿主项目目录合并」：starter 的 `TrackingCatalogLoader` 用 `classpath*:` 取回类路径上
  **全部**同名资源、按所在归档区分两层后合并，同一事件码以 project 为准并在启动时以 WARN 逐字段打印覆盖差异
  （`TrackingEventCatalog#overriddenCodes()` 另给出可编程的覆盖标注）。
  - **为什么放 `ypbin-common` 而不是 `ypbin-system`**：目录必须落在**记录事件的那个服务**的类路径上——
    `TrackRecorder` 在录制入口就按目录校验事件码，而 auth 与 system 都会录制（`ypbin-common` 是两者共同的宿主 jar）。
    只放 `ypbin-system` 会让 auth 侧录制 admin 自有事件时被判「未登记」。
  - **事件码集合不变**：迁移前后「base ∪ project」的**联合视图逐码等价**（迁移前 base 10 码；
    迁移后 base 9 码 + project 1 码，并集仍是同样的 10 码，description / properties / type / maxLength 逐字段一致）。
    故前端生成物 `events.generated.ts` **零改动**、漂移门禁保持绿。
  - **该码目前无发送方**（全仓无 `system.user.export` 的上报点，也无按码分支的消费方，只有事件目录页的只读展示）——
    属**死事件**，本次按既定决策只做「迁位」不做删除；删码是破坏性动作，需单独决策。
- **架构门禁新增规则：`service/impl` 禁止依赖 `provider`**（`ypbin-architecture-tests` 的 `CodingRulesTest`）。
  `provider` 是宿主按 starter 端口契约给出的适配实现层、`service/impl` 是业务实现层，实现层直连适配实现类会把依赖方向
  倒置成硬耦合。这是一次**真实回归**的护栏：`SysUserServiceImpl` 曾直接持有 `provider.AdminDataScopeHandler` 复用
  「该部门是否在数据范围内」的判定，上一轮重构已抽为 `service/support` 的共享能力（`DataScopeResolver`），本规则把
  「不许倒回去」固化成构建失败。规则带**有效性自检**：合成违规（`service/impl` 持有真实 `provider.AdminDataScopeHandler`）
  必须转红，同时断言**反向依赖（provider → service/impl）与无关依赖不被误报**（证明方向性正确、非恒真也非恒假）。

- **AI 用量落库：宿主侧 `AiUsageListener` 实现（`ypbin-ai` 的 `AdminAiUsageListener`）**。
  此前 `ai_usage_log` **没有任何写入方**（全仓只有 Mapper 与统计读取），用量看板恒为空。
  starter 这一批补齐了回调触发点并改了契约（`AiUsageInfo` 的 token 由 `long` 改为可空 `Long`，
  新增 `outcome` 与 `errorMessage`），本仓按新契约实现宿主侧监听器：
  - **用户/租户维度由宿主补齐**（starter 回调不携带用户信息）：先取同线程
    `TenantContext`/`IdentityContext`，取不到时用 `conversationId`（即 `ai_chat_session` 主键）
    精确查一行补齐 tenantId/userId；匿名入口（`share-<kbId>`/`widget-<kbId>`/`kb-query-<kbId>`）
    没有用户与会话实体，`user_id`/`conversation_id` **如实落 NULL**，不伪造 ID；
    租户实在取不到则记 error 并放弃本次落库（禁止伪造成默认租户）。
  - **`ai_usage_log` 最小增量**（`deploy/sql/003-ai-schema.sql` + `deploy/sql/migration/2026-09-17-ai-usage-log-outcome.sql`）：
    `user_id` 与三个 token 列改可空（NULL＝上游未回报，**绝不折算成 0**）、新增
    `outcome`（success/failure/cancelled）与 `error_message`。已有库执行 migration 子目录脚本；
    全新安装无需额外操作（003 已是最终结构）。
  - **统计侧 NULL 口径**：聚合一律直写 `SUM(total_tokens)`，不在聚合参数上套 `COALESCE`
    （未知行绝不按 0 参与求和/均值）；每个聚合点额外返回未知条数
    （`unknownTokenCalls`/`unknownCalls`），用量总览另给出三类终局结果计数
    （`successCalls`/`failureCalls`/`cancelledCalls`）。
  - **异常隔离**：落库异常在监听器内捕获并 `log.error(..., ex)` 记完整堆栈与业务标识，
    不向对话主流程抛出；单条 INSERT（`AiUsageLogWriter`，`@Transactional(rollbackFor = Exception.class)`），
    无循环查询、无批量。
  - 测试：`AdminAiUsageListenerTest`（成功/失败/取消各自落库；token 为 null **不得写成 0**；
    落库失败不影响主流程且带堆栈留痕；会话补齐/同线程上下文/未知租户三种解析路径；超长原因按列宽截断）。
- **starter 依赖版本升至 `3.4.0`**（`pom.xml`）。新契约（可空 token + `AiUsageOutcome`）
  只存在于 starter 未发布的 3.4.0 线（3.3.0 的 `ypbin-starter-ai` 只有 `AiUsageInfo`/`AiUsageListener`
  两个类）。⚠️ **合并前须等 starter 3.4.0 正式发布**：本仓 CI 有「starter 版本必须等于最新 GitHub Release」
  校验，SNAPSHOT 会直接失败；发布后由 `sync-starter-version` 工作流改写为发布版号。
  本地开发需先 `mvn -Dmaven.test.skip=true install` 安装 starter 3.4.0。
- **数据范围处理器 `AdminDataScopeHandler`（starter 端口 `DataScopeHandler` 的宿主实现）**。
  此前宿主未实现该端口（实现数为 0），9 处 `@DataPermission` 全为空转——查询与写操作的 UPDATE/DELETE
  都不加任何数据范围条件。现按 `sys_role.data_scope` 计算 SQL 片段：平台超管（`PLATFORM` +
  `PLATFORM_SUPER` 角色）不受限；否则取各角色数据范围并集（1 全部⇒不加条件、2 本部门及以下⇒本部门+
  部门树后代、3 本部门、4 仅本人⇒`id = 当前用户`、5 自定义⇒角色绑定部门+其后代），部门条件与本人
  条件以 `OR` 组合；取不到身份头/无有效角色/解析结果为空时**拒绝全部**（`id = -1`）并记日志，
  不放行全量。只治理 `sys_user` 表（其余表无 `dept_id` 列，返回 null 放行）；租户隔离仍由 tenant
  拦截器独立施加，不拼 `tenant_id`；角色-部门关联走批量 IN（判空短路），解析自身的查询用线程内标记防递归。
- **敏感词词库提供者 `DbSensitiveWordProvider`（starter 端口 `SensitiveWordProvider` 的宿主实现）**。
  词库取自系统参数 `sys_config.SENSITIVE_WORDS`（逗号/分号/换行分隔），复用既有参数表与「系统参数」
  维护界面，不新建词表；词库为空时本类自行记 WARN（starter 只在「无 Provider 且配置项为空」时告警，
  宿主提供 Provider 后该告警不再触发，必须由实现把「过滤等同无操作」说出来）；读取失败带堆栈抛错，
  绝不降级为空词库。种子数据已补该参数行（`deploy/sql/002-data.sql`，默认留空待填）。
  **词库在启动期读取一次，改动后需重启生效**（starter 的契约如此，`SensitiveWordService#reload`
  本仓尚未接入）。
- **权限数据源（starter 端口 `PermissionProvider`）三处宿主实现，注解鉴权具备开启条件**
  （`ypbin-system` / `ypbin-ai` / `ypbin-auth`）。此前宿主均未实现该端口，框架装配的是「返回空列表」的
  （`ypbin-system` / `ypbin-ai` / `ypbin-auth`）。此前宿主均未实现该端口，框架装配的是「返回空列表」的
  默认实现，156 处 `@SaCheckPermission`（29 个 Controller、92 个去重权限码）即便拦截器打开也恒不通过。
  - `SystemPermissionProvider`：复用本地 `SysPermissionService`（权限码唯一来源 `sys_role_menu` →
    `sys_menu.auth_code`），**原样透传**平台超管的 `*:*:*` 短路结果，不做任何过滤/截断
    ——这是「超管不掉权限」的唯一保障，已由 `SysPermissionServiceImplTest` 与
    `SystemPermissionProviderTest` 双向锁定。
  - `AiPermissionProvider` / `AuthPermissionProvider`：本服务无该库表，经 `SysCache`
    （`sys:perm:user:<id>` 永久缓存，未命中回源 Feign）复用 system 的唯一一份判定，避免每请求一次 RPC。
    **fail-closed**：system 不可达时 `SysCache` 抛业务异常、Provider 不捕获 ⇒ 请求以
    `R.code=409`「系统服务暂不可用」失败——既不放行，也不把依赖故障伪装成「无权限 403」；
    响应成功但数据缺失、loginId 缺失/非法时一律返回空集合（拒绝）。Feign 超时沿用共享配置的
    显式钉死值（`deploy/nacos/ypbin-common.yaml:35-41`：连接 2000ms / 读取 5000ms）。

### 修复

- **`auth` 不再传递依赖 `ypbin-starter-data`（MyBatis-Plus）——把 SKILL 里「auth 不直连共享库」从口头约定变成编译期门禁**
  （`TRACKING-TAILS.md` 的既有偏差 #15）。根因不在 auth 自己的 pom，而在**跨服务契约把持久化实体当 DTO 用**：
  `ISystemClient`/`SysCache` 直接返回 `SysUser`/`SysUserSocial`，而两者继承 `BaseEntity`，
  于是无数据源的 auth 被迫跟着依赖 starter-data（连 Mockito 为 `ISystemClient` 生成 mock 都会因签名里的实体
  无法加载而失败——本轮的编译期实验正是这样暴露出来的）。
  - **契约收窄为只读视图**：新增 `SysUserDto`/`SysUserSocialDto`（字段与实体**逐一同名同类型**，禁改名映射；
    视图**结构上不含 `password`/`accessToken`**），`ISystemClient` 的 6 个方法
    （`getUserByUsername`/`getUserById`/`getUserByPhone`/`searchUsers`/`getSocialBinding`/`listSocialBindings`）
    与 `ISystemClientFallback`/`SystemClientImpl` 同步改签；实体→视图的投影集中在
    `ypbin-system` 的 `feign/support/UserViewConverter` 一处（**刻意不放 api 模块**：它必须引用实体，
    置于 api 会让已排除 `starter-data` 的 auth 拿到一个「能加载、一解析方法就 `NoClassDefFoundError`」的类）。
  - **auth 的 pom 显式排除 `ypbin-starter-data`**：一旦有人在 auth 里再引用实体类型，编译期即因缺类失败——
    这条约定从此由构建强制。`ai` **不加**该排除：它有自己独立的 `ai_*` 表与 Mapper，
    「不直连共享库」指的是不访问 system 的表，不是不许用 MyBatis。
  - **缓存 key 升版到 v2**（`sys:user:v2:*` / `sys:social:v2:*`）：用户/绑定快照是**永久缓存**，
    而 `CacheService#getOrLoad` 对命中值是「无类型校验的强转」——载荷由实体收窄为视图后若沿用旧 key，
    升级后会读到旧实体对象并在强转处抛 `ClassCastException`（登录直接不可用）。5 处 `@CacheEvict`
    注解已同步升版；旧的 v1 键不再被读取。
    **运维（可选）**：v1 用户/绑定键是永久键，如需释放内存可执行
    `DEL sys:user:username:* sys:user:id:* sys:user:phone:* sys:social:binding:* sys:social:bindings:*`
    （不执行也不影响正确性：新代码只读 v2 键）。
  - **新增门禁**：`SourceConventionTest` 增加「`@CacheEvict` 的 key 必须存在于 `SysCache` 的 key 常量中」，
    并带**规则有效性自检**与**变异验证**（把一处失效 key 改回 v1 → 精确转红；回滚 → 绿）。
    这类漂移此前完全静默：失效打在不再被读取的键上，改状态/改角色后登录仍用旧快照。
  - **验证**：受影响四模块 `mvn test` 全绿（`ypbin-system-api` 12 / `ypbin-common` 17 / `ypbin-auth` 30 /
    `ypbin-system` 159 / `ypbin-ai` 21），架构测试模块 35 项全绿（含新规则）。
- **用户名查重移出数据范围，跨部门重名改为友好业务错误**（`SysUserServiceImpl` / `UserAccountSupport` / `SysUserMapper`）：改用**语句级** `@InterceptorIgnore(dataPermission = "true")` 的全局计数语句（`countByUsernameGlobal`），不再受 `@DataPermission` 部门条件影响。

  `SysUserMapper`）。`uk_username` 是**不带 `tenant_id` 的全局唯一键**，而 `updateUser` 带
  `@DataPermission`（数据范围按部门过滤），原先的 `exists()` 查重落在该范围内 ⇒ **跨部门重名查不到** ⇒
  校验通过后由数据库唯一键抛原始 SQL 错误。现改走语句级跳过数据权限的
  `SysUserMapper#countByUsernameGlobal`（`@InterceptorIgnore(dataPermission = "true")`，已核实
  MyBatis-Plus 3.5.17 `DataPermissionInterceptor#beforeQuery/beforePrepare` 首行即判该标记）
  + `TenantContext.executeIgnore`（关租户过滤），两道过滤缺一不可：
  `TenantContext` 关不掉数据权限（`DataPermissionContext` 只有进入/退出、无挂起语义，
  外层已激活时内层 `@DataPermission(ignore = true)` 并不生效），故必须用语句级注解。
  测试：`UserAccountSupportTest`（同租户内跨部门重名同样报「用户名已存在」、执行时断言租户过滤已关且退出后复位、
  编辑排除自身）、`SysUserMapperInterceptorIgnoreTest`（走真实 Mapper 解析路径断言 MP 判据为真，
  并以未标注语句/不存在语句反向证明判据非永真）。
- **操作日志 `sys_log.clientId/clientType/authType` 不再恒为空**：新增 `SessionLogClientProvider`
  （`ypbin-common`，由 `RemoteLogAutoConfiguration` 装配，带 `@ConditionalOnMissingBean` 可被宿主覆盖），
  从登录会话中的 `LoginUser` 读这三个值——gateway 身份头只有 id/username/tenantId/deptId/roles，
  **不新增任何请求头契约**，而是复用 auth 登录时写入、三服务共享同一 Redis 会话存储的登录态。
  读会话失败时记 error 且让本条日志照常落库（仅三列为空），不因三个附加字段丢掉整条审计记录。
- **在线用户接口改为统一分页响应**：`GET /online-user/list` 由 `R<List<OnlineUserResp>>` 改为
  `R<PageResult<OnlineUserResp>>`（新增 `OnlineUserQuery extends PageQuery`，`keyword` 语义不变）。
  在线用户来自会话存储而非数据库，属**内存分页**：先枚举全部在线会话再切片，分页只减少传输量，
  不减少会话读取开销（O(在线会话数)）；页码越界时 `items` 为空而 `total` 仍为真实总数；
  非法页码/每页条数显式报错，不做静默纠正。
- **角色授权变更时的权限缓存清理由「逐用户一次缓存往返」改为批量一次删除**
  （`ypbin-system-api`：`SysCache.evictUserAuth(Collection<Long>)`）。用户权限缓存是永久缓存
  （TTL 传 `null`），一致性完全依赖写路径主动失效；受影响用户多时原实现按用户逐个 `DEL`，
  放大为 N 次缓存往返。现合并键后一次删除，空集合短路、`null` 元素跳过；
  `SysRoleServiceImpl`、`SysMenuServiceImpl` 的失效入口改用批量语义（仍为**精确失效**，
  只清受影响用户的 `sys:role:user:*` / `sys:perm:user:*`，不做整体清）。
  新增回归测试：`SysRoleServiceImplPermissionCacheTest`（改角色勾选菜单/改角色状态后必须清掉该角色下
  **全部**去重用户的缓存；角色下无人时不得发起删除）、`SysCacheTest` 的批量与短路用例。
- **内部端点 `GET /internal/user-by-id` 补齐租户忽略，第三方登录不再必然失败**
  （`SystemClientImpl` / `SysUserService` / `SysUserServiceImpl`）：`/auth/social/callback/**` 在网关
  白名单内、匿名链路没有网关签发的 `X-Tenant-Id`（`SaTokenGatewayAuthProvider` 仅在登录后签发），
  而 `sys_user` **不在** `ypbin.tenant.ignore-tables` 且 `fail-on-missing-tenant=true`（fail-closed）
  ⇒ 该端点原先调用继承自 `IService` 的 `getById`，必然抛「缺少租户上下文」，**第三方回调登录直接失败**。
  现新增 `SysUserService#getByIdGlobal`（内部 `TenantContext.executeIgnore`，与同链路 6 个兄弟方法
  `getByUsername`/`getByPhone`/`verifyPassword`/`countUsers`/`searchUsers`/`updateLastLoginTime` 同口径）
  并由端点委派；**刻意不覆写 `getById`**，否则所有既有调用者会悄然失去租户隔离。
  同文件其余端点已逐一核对：其余 6 个走已在 service 内忽略租户的方法，`sys_config`/`sys_log`/
  `sys_user_social`/`sys_track_event*` 相关端点命中的都是 `ignore-tables` 表，**无第二处漏项**。
  测试：`SystemClientImplUserByIdTest`（必须委派 `getByIdGlobal`，并反向禁止走 `getById`）、
  `SysUserServiceImplTenantIgnoreTest`（用真实 `DefaultTenantLineHandler` + 生产同口径配置断言
  「无上下文时 `getById` 必被拦、`getByIdGlobal` 必放行、退出后不泄漏」）。
- **手机号查重移出数据范围，跨部门重号改为友好业务错误**（`SysUserMapper` / `UserAccountSupport`）：
  与用户名查重同源——`updateUser` 带 `@DataPermission`，原先的 `exists()` 查重落在部门范围内 ⇒
  **跨部门重号查不到** ⇒ 校验通过后由唯一键抛原始 SQL 错误。现新增
  `SysUserMapper#countByPhoneGlobal`（语句级 `@InterceptorIgnore(dataPermission = "true")`）
  + `TenantContext.executeIgnore`（关租户过滤）并改用它，两道过滤缺一不可。
  测试：`UserAccountSupportTest` 补 6 个用例（同部门/跨部门重号均报「手机号已存在」、执行时断言租户过滤已关
  且退出后复位、编辑排除自身、手机号为空不查库、查重失败不掩盖异常）、
  `SysUserMapperInterceptorIgnoreTest` 补该语句命中 MP `willIgnoreDataPermission` 的断言。
- **数据范围报错不再教用户用错的机制**（`AdminDataScopeHandler`）：原文案建议
  「调用侧改用 `@DataPermission(ignore = true)`」，但该机制在**外层已激活数据权限时不生效**——
  `DataPermissionContext` 只有 `enter/exit/isActive`、**无挂起语义**，`DataPermissionAspect` 命中
  `ignore=true` 时只是自己不再 `enter()` 而直接 `point.proceed()`，处理器依旧会被回调，用户照做后问题仍在。
  现改为指向真正可行的机制（语句级 `@InterceptorIgnore(dataPermission = "true")` / 独立 Mapper 语句 /
  不经 Mapper 的通道），并把「为什么无效」及三条可行路径写进注释，避免后来者重踩。
  测试：`AdminDataScopeHandlerTest` 捕获日志文本，断言文案包含可行机制且不再出现旧文案。
- **在线用户姓名回填改为跨租户全局**（`SysUserServiceImpl#pageOnlineUsers`）：姓名批量回填原先直接走
  基类 `listByIds`，会被租户行拦截器追加 `tenant_id` 条件（`sys_user` 不在 `ignore-tables`）⇒
  平台管理员**只能回填到本租户姓名，他租户行 `realName` 静默为 null**。而在线会话本身是跨租户的
  （该接口挂在 `OnlineUserController` 的 `@PlatformAccess` 平台级语义下），故改为
  `TenantContext.executeIgnore(() -> listByIds(ids))`。此处**无需** `@InterceptorIgnore`：数据权限只在
  `@DataPermission` 作用域内才拼条件，本方法未标注、不产生额外查询。
  测试：`SysUserServiceImplOnlineUserTest` 断言他租户在线用户同样回填到姓名、查询时租户过滤已关且退出后复位、
  异常路径不吞异常也不泄漏忽略状态。
- **写路径补 `deptId` 数据范围校验**（`SysUserServiceImpl#createUser/updateUser` +
  `AdminDataScopeHandler#isDeptWithinScope`）：`@DataPermission` 只把范围条件拼进被标注方法内已发出的 SQL，
  而写方法的 `deptId` 是**请求入参**、不经过任何查询（`createUser` 更是完全没有 `@DataPermission`）⇒
  部门范围管理员可把用户建/改到任意部门。现两个写方法**先鉴权再校验/落库**，调用
  `isDeptWithinScope`（与读路径共用 `resolveScope` 与 `RESOLVING` 递归标记，**不新写第二套口径**）：
  平台超管或任一角色「全部数据」⇒ 不限；否则 `deptId` 必须在可见部门集合内（「本部门及以下」/「自定义」
  照常展开部门树后代）。越界、以及 `deptId` 为空（读路径 `dept_id IN (...)` 匹配不到 NULL 行）一律
  抛友好业务错误「目标部门不在你的数据范围内」，不静默忽略、不落到数据库层。
  **代价**：每次写操作新增 2～4 次查询（超管判定 + 角色 + 按需部门树/角色-部门），调用点不在任何循环内。
  **语义变化**：部门范围操作者现在**不能**把用户 `deptId` 置空或改到范围外（原先可静默做到，之后自己再也读不到）。
  测试：`AdminDataScopeHandlerTest`（部门范围可写本部门/拒他部门、超管不受限、部门树后代展开、四类 fail-closed）、
  `SysUserServiceImplDeptScopeTest`（越界必须友好报错且不落库/不查重、在范围内放行继续执行）。

### 文档

- 新增 [`docs/permission-rollout.md`](docs/permission-rollout.md)：`@SaCheckPermission` 灰度开启手册
  ——生效三条件与现状、一键回滚（`ypbin.security.interceptor` 置回 `false` 即整体不装配）、
  开启前两个硬前置（先给租户角色勾菜单；system 的 `interceptor: false` 注释已部分过期，须先在 auth
  验证登录校验链路再动 system）、auth → system → ai 的分步开启表、三个角色的验收清单与回滚演练、
  已知风险（鉴权依赖 system 可用、失效发生在事务提交前的残留竞态、前端 403 只弹 toast 不跳页）。

### 说明（本轮刻意未做的两件事）

- **未改动任何 `ypbin.security.interceptor` 开关**（system/ai 仍为 `false`）⇒ 对现网零行为影响。
- **未给 `/social/bind/{source}`、`/social/unbind/{source}` 加权限注解**。影响面分析建议补注解，但
  核实发现：auth 的 dataId **没有**该开关键 ⇒ 走 starter 默认 `true`，其 `SaInterceptor` 早已装配且
  `preHandle` 会先做方法注解校验（`sa-token-spring-boot-webmvc-v3v4-common:1.46.0` 字节码核实）⇒
  在 auth 上新加注解**立即生效**；而 `system:social:bind` / `system:social:unbind` 在 `sys_menu.auth_code`
  没有对应行、无法在界面授权 ⇒ 直接补注解会让**所有非超管用户部署即无法绑定/解绑第三方账号**，
  与「本 PR 对现网零影响」冲突。安全落地顺序（先补菜单行与授权、再加注解）与「维持仅需登录
  （与 `UserProfileController` 的自作用域既有约定一致）」两条路已写进上述文档，待明确选一条。

### 待决策与未处理（本轮盘点发现，未动手）

- **`dept_id IS NULL` 的用户对「部门范围」操作者不可见**：`dept_id IN (...)` 不匹配 NULL，
  这是数据范围语义的自然结果（与同类框架一致）。是否要 OR 出 `dept_id IS NULL`（放宽可见性）属产品决策。
  写路径已与读路径对齐（部门范围操作者不能把用户 `deptId` 置空，见上「写路径补 `deptId` 数据范围校验」）；
  若日后决定放宽读侧可见性，写侧的拒绝规则需同步评估。
- **`exportUsers` 双重注解**：`SysUserServiceImpl.exportUsers` 与 `UserExcelComponent.exportUsers`
  都标了 `@DataPermission`（跨 Bean 调用，切面各生效一次）。嵌套计数正确、无副作用，可择机去掉一处。
- **敏感词词库热更新未接**：改 `sys_config.SENSITIVE_WORDS` 需重启才生效（starter 装配期只取一次词）。
  若要即时生效，应在配置变更事件里调用 `SensitiveWordService#reload`（需处理 `enabled=false` 时 Bean 缺失）。
- **数据范围解析未加缓存**：每次回调 2～4 次查询（超管判定 + 角色 + 按需部门树/角色-部门）。
  缓存的失效点分散（角色、部门、用户角色变更），遗漏即越权，故本轮优先正确性；降本应作为独立改动评估。
- **在线用户分页仍是内存分页**：在线规模达到万级时应改为在会话侧维护可分页索引。
