# NotifyHub 开发与面试通关计划

> **项目定位**：企业级统一消息触达与推送中台（聚焦高/低优物理隔离、Redis+Lua 原子幂等与多维频控、夜间静默错峰、弱依赖熔断切流、异步攒批与单向状态机防乱序）。  
> **目标节点**：约 3 周（21 天）完成 `NotifyHub` 编码、故障演练、JMeter 压测对比与文档沉淀，同步补齐简历量化亮点并可串联 `AegisOps` 作为被监控排查目标服务。  
> **原则**：**先同步后异步、先压垮再治理、每阶段留存真实压测数据与 Git 提交**，保证每个技术选型都有可运行源码、对照组数据和工程权衡支撑。

---

## 一、当前项目基线盘点

### 1.1 已有代码与环境（已核实）
- **工程骨架**：Maven 多模块父子工程，Spring Boot `3.4.5` + Java `17` + MyBatis-Plus `3.5.9`（[pom.xml](pom.xml)）。
  - 父工程：`com.notifyhub:notify-hub`
  - 中台主服务模块：[notify-core/pom.xml](notify-core/pom.xml)（当前已引入 Web、Validation、MyBatis-Plus、MySQL 驱动、Lombok，尚未建立 `src` 代码）
  - 模拟供应商模块：[mock-vendor/pom.xml](mock-vendor/pom.xml)（当前已引入 Web、Lombok，尚未建立 `src` 代码）
- **数据库脚本**：[sql/init.sql](sql/init.sql) 已定义库 `notify_hub` 及两张核心表，并预置测试模板 `SMS_LOGIN_OTP`：
  - `msg_template`（模板表：`template_code`、`channel_type`、`priority`、`content`、`status`）
  - `msg_record`（流水表：`message_id`、`biz_id`、`template_code`、`receiver`、`rendered_content`、`vendor_code`、`vendor_msg_id`、`status`、`fail_reason`）
- **本地可用工具**：`java`（OpenJDK 17.0.1）、`mvn`（3.9.11）、`mysql`、`redis-server`、`jmeter`、`podman`（未安装 `docker`，后续 RocketMQ 可通过 `podman` 或官方二进制包本地启动）。

### 1.2 立即需要顺手处理的工程基线问题
1. **初始化 Git 仓库与 `.gitignore`**：已初始化仓库并配置 `.gitignore` 忽略 `target/`、`.idea/`、`*.log`、`application-local.yml`。
2. **数据源配置**：按当前需求在 `notify-core` 的 `application.yml` 直接配置本地 MySQL 数据源账号密码（后续若需推上公开仓库再按需拆出 `application-local.yml`）。
3. **执行建表脚本**：已在本地 MySQL 执行 [sql/init.sql](sql/init.sql) 完成建表与种子数据初始化。
4. **打通基础启动骨架**：已在 `notify-core`（端口 `8080`）与 `mock-vendor`（端口 `8081`）补全启动类与全局异常处理，确认双服务编译测试通过。

---

## 二、总体里程碑节奏（3 周攻克 NotifyHub）

| 阶段 | 时间 | 核心目标 | 通关产出物 |
| :--- | :--- | :--- | :--- |
| **Phase 0** | Day 1（0.5 天） | Git 建仓、SQL 入库、双服务空工程与统一异常打底 | 干净仓库 + 双模块可启动 + 全局异常/统一响应 `Result<T>` |
| **Phase 1** | 第 1～3 天 | V1 极简同步闭环 + **JMeter 复现线程耗尽与重放冲突** | 8 个核心接口跑通闭环 + V1 基线压测数据 |
| **Phase 2** | 第 4～8 天 | V2 责任链/策略模式重构 + RocketMQ 高低优隔离 + 夜间静默打散 | 5 万积压下高优百毫秒送达 + 静默定时 Jitter 分布验证 |
| **Phase 3** | 第 9～13 天 | V3 Redis 黑名单 + Lua 原子防重频控 + Caffeine 多级缓存广播刷新 | 并发零重复零击穿 + 双实例缓存毫秒级同步刷新 |
| **Phase 4** | 第 14～17 天 | V4 `httpclient5` 独立连接池 + Resilience4j 主备熔断自动切流 | 主通道故障秒级熔断切流、整体成功率 99%+、冷却半开自愈 |
| **Phase 5** | 第 18～21 天 | V5 MQ 日志总线 + JDBC 攒批落库 + 单向状态机防乱序与全链路回归 | 乱序/5 次重放零覆盖 + 5 万流水落库提速对比 + `README.md` |

---

## 三、分阶段详细开发清单

### Phase 0：工程基线整理（Day 1）
- [x] 在根目录执行 `git init` 并创建 `.gitignore`，将 `application-local.yml`、`target/`、`*.log`、`.idea/` 纳入忽略。
- [x] 在本地 MySQL 执行 [sql/init.sql](sql/init.sql)，确认 `msg_template` 与 `msg_record` 建表成功且包含种子模板 `SMS_LOGIN_OTP`。
- [x] 创建 `notify-core`（端口 `8080`）和 `mock-vendor`（端口 `8081`）的 `application.yml` 与 Spring Boot 启动类。
- [x] 在 `notify-core` 落地通用能力：`ErrorCode`、`Result<T>`（统一返回包装）、`BizException`（统一业务异常与错误码）、`GlobalExceptionHandler`（`@RestControllerAdvice` 统一拦截业务异常与 `@Valid` 参数校验异常）。
- [x] 提交基线 Commit：`chore: initialize notify-hub baseline and global exception handler`。

---

### Phase 1：V1 极简同步闭环 & 基线压测（第 1～3 天）

> **核心策略**：本阶段**不引入 RocketMQ、Redis、Caffeine 和 Resilience4j**，只用 Spring Boot + MyBatis-Plus + MySQL + `RestClient` 跑通“配模板 → 发消息 → 外部收单 → 异步回执 → 查单”最小同步闭环，并用 JMeter 亲手把 V1 压垮，留存后续优化的对照组基线。

#### 1.1 接口开发清单（仅保留最小核心闭环，共 8 个接口）

**中台主服务 `notify-core`（端口 `8080`，5 个接口）：**
- [x] **`POST /api/v1/templates`**（新增消息模板）
  - **接口作用**：在平台录入消息文案、渠道类型与优先级，使上游业务方通过模板编码而非硬编码文案发消息。
  - **核心逻辑**：入参 `templateCode`、`channelType`（`SMS`/`EMAIL`）、`priority`（`1`-高优/`2`-低优）、`content`（含 `${key}` 占位符）、`status`（默认 `1` 启用），持久化写入 `msg_template`。
- [x] **`PUT /api/v1/templates/{templateCode}`**（修改或启停消息模板）
  - **接口作用**：支持动态调整模板正文文案、优先级或启用/停用状态（为 V3 缓存刷新提供变更触发入口）。
  - **核心逻辑**：按 `templateCode` 更新 `msg_template` 记录。
- [ ] **`POST /api/v1/messages/send`**（统一消息发送入口 — V1 同步直连版）
  - **接口作用**：上游业务系统（登录、交易、营销）触达用户的统一入口。
  - **核心逻辑**（V1 故意同步直连执行）：
    1. 入参校验（`bizId`、`templateCode`、`receiver`、`params`）。
    2. 查 MySQL `msg_template` 确认模板启用，完成 `${key}` 占位符替换并校验无遗漏变量。
    3. 生成全局唯一 `messageId`，向 `msg_record` 插入初始记录（`status = 10` 已受理）。
    4. 使用 `RestClient` 同步 HTTP POST 调用 `mock-vendor` 的 `/mock/vendor-a/send`。
    5. 拿到外部流水号 `vendorMsgId` 后更新 `msg_record`（`status = 20` 通道已受理、`vendor_code = VENDOR_A`、`vendor_msg_id`），返回 `messageId`。
- [ ] **`POST /api/v1/callback/sms`**（外部短信异步回执接口）
  - **接口作用**：接收外部供应商异步推送的送达结果（成功送达或停机/空号等失败原因），补齐触达终态闭环。
  - **核心逻辑**：接收 `messageId`、`vendorMsgId`、`delivered`（是否送达）、`failReason`，按 `vendor_msg_id`（或 `message_id`）将 `msg_record` 状态更新为 `30`（已送达）或 `40`（终态失败）。
- [ ] **`GET /api/v1/messages/{messageId}`**（客服按消息 ID 查单接口）
  - **接口作用**：客服或业务方排障入口，输入 `messageId` 查询消息渲染后的文案、实际供应商及当前流转状态/失败原因。

**模拟供应商 `mock-vendor`（端口 `8081`，3 个接口）：**
- [ ] **`POST /mock/vendor-a/send`**（模拟主短信供应商 `VENDOR_A`）
  - **接口作用**：在本地零成本模拟主外部短信供应商，按配置制造网络慢响应或异常报错，并在受理后异步回执中台。
  - **核心逻辑**：按配置执行 `Thread.sleep(delayMs)`，按 `failRate` 概率抛 HTTP 500；若成功则返回 `vendorMsgId`（前缀 `VA_`），并在后台线程池按 `callbackDelayMs` 异步 POST 回调 `http://localhost:8080/api/v1/callback/sms`。
- [ ] **`POST /mock/vendor-b/send`**（模拟备用短信供应商 `VENDOR_B`）
  - **接口作用**：模拟备用外部短信通道，拥有独立延迟与报错率配置（供 V4 熔断切流演练使用）。
- [ ] **`POST /mock/config`**（动态故障注入配置接口）
  - **接口作用**：免重启动态修改 `VENDOR_A` / `VENDOR_B` 的 `delayMs`、`failRate`、`callbackDelayMs`、`callbackFailRate`，并返回修改后的当前配置与累计接单统计计数，支撑全部异常演练。

#### 1.2 Week 1 验收与 JMeter 基线压测（必做）
- [ ] **Postman / `curl` 单线程闭环**：新增/使用 `SMS_LOGIN_OTP` 模板 → 调 `/api/v1/messages/send` → 等待 1 秒后调 `GET /api/v1/messages/{messageId}`，确认状态从 `10 → 20 → 30`。
- [ ] **JMeter 三组基线压测**（保存脚本至 `jmeter/v1_baseline.jmx`）：
  1. **慢通道阻塞压测**：调 `/mock/config` 将 `VENDOR_A` 的 `delayMs` 设为 `500ms`，JMeter 开 `200` 线程并发压测 `/api/v1/messages/send`。
  2. **故障雪崩压测**：将 `VENDOR_A` 的 `failRate` 设为 `0.8`、`delayMs` 设为 `3000ms`，持续压测观察中台报错率与耗时。
  3. **并发重放压测**：用完全相同的 `bizId` 同时发起 `50` 个并发请求，观察控制台 `DuplicateKeyException` 异常日志与数据库表现。
- [ ] **记录 V1 基线结果**（填入第四节对比表）：预期观察到 `500ms` 延迟下 Tomcat 线程迅速耗尽、P99 飙升至数秒；外部故障时整个中台大面积报错；重复 `bizId` 全部打穿至 MySQL 触发唯一索引冲突。

---

### Phase 2：V2 架构重构、分级隔离与夜间静默（第 4～8 天）

> **核心策略**：引入 RocketMQ，将同步发送解耦为“校验入队 + 隔离异步投递”；用责任链模式和策略模式理清代码扩展边界；利用延迟消息 + 随机抖动实现夜间静默错峰。

#### 2.1 本阶段接口变化与作用
- **本阶段不新增外部接口**，仅对已有 **`POST /api/v1/messages/send`** 进行异步架构重构：
  - **改造后接口作用**：从“同步阻塞等待第三方 HTTP 返回”转变为“极速前置校验 + 写入初始记录 + 按优先级/静默策略投递 RocketMQ 后立刻返回 `messageId`”，使上游响应脱离外部通道耗时影响，同时支持 `SMS` 和 `EMAIL`（日志模拟）双渠道扩展。

#### 2.2 核心重构与中间件落地
- [ ] 在 `notify-core/pom.xml` 引入 `org.apache.rocketmq:rocketmq-spring-boot-starter:2.3.1`，并在 `application.yml` 配置 NameServer（本地可用 `podman` 或二进制包启动 RocketMQ 单机版）。
- [ ] **责任链模式重构发送链路**（`chain/` 包，按序执行 6 个节点）：
  1. `ParamCheckHandler`：基础非空与接收人格式校验。
  2. `TemplateRenderHandler`：校验模板存在与启用状态，替换 `${key}` 占位符并检查变量完整性。
  3. `BlacklistHandler`：V2 先留空壳直接放行（V3 接入 Redis）。
  4. `IdempotentFreqHandler`：V2 先留空壳直接放行（V3 接入 Redis + Lua）。
  5. `QuietHoursHandler`：读取 `application.yml` 可配置静默时段（如默认 `22:00 ~ 08:00`），若为低优营销消息且命中静默时段，计算距离开闸时间的延迟毫秒数并叠加 `0～30` 分钟随机抖动（Jitter）写入上下文；高优验证码直接跳过静默。
  6. `MqDispatchHandler`：写入 `msg_record`（`status = 10`），按优先级与是否延迟投递到 RocketMQ，随后立刻向上游返回。
- [ ] **RocketMQ 双维度物理隔离与自定义线程池**：
  - 拆分 `MSG_SMS_HIGH_TOPIC`（高优实时短信）、`MSG_SMS_LOW_TOPIC`（低优营销短信）、`MSG_EMAIL_TOPIC`（邮件）。
  - 在 `ThreadPoolConfig` 为高优与低优消费者组分别创建独立的 `ThreadPoolExecutor`（明确核心线程数、最大线程数、有界队列容量、拒绝策略）。
  - 编写 `HighPrioritySmsConsumer`、`LowPrioritySmsConsumer`、`EmailConsumer`，消费后通过策略路由器 `ChannelRouter` 找到对应策略（`SmsChannelSender` 调 `VENDOR_A`，`EmailChannelSender` 先打日志模拟）完成发送并更新 `msg_record`（`status = 20` 或 `40`）。

#### 2.3 验收与 JMeter 隔离压测（必做）
- [ ] **同步响应对比压测**：保持 `VENDOR_A` 延迟为 `500ms`，使用同一份 `200` 并发压测脚本打向 `/api/v1/messages/send`，对比 V1 记录 QPS 提升倍数与 P99 耗时（预期平均耗时从 `500ms+` 降至 `10ms` 以内）。
- [ ] **物理隔离抗积压测试**：通过 JMeter 先往低优模板连续发送 `5 万` 条消息制造 `MSG_SMS_LOW_TOPIC` 严重积压；在低优线程池全力消费积压期间，持续发送 `100` 条高优验证码请求，通过日志记录端到端耗时（预期高优验证码仍在百毫秒级送达，零队头阻塞）。
- [ ] **夜间静默错峰测试**：在测试配置中将静默时段临时覆盖当前时间，批量发送 `200` 条低优营销消息与 `10` 条高优验证码；验证高优实时发送，低优消息均转为延迟投递且预计触发时间戳均匀打散在目标时间窗内，无同秒尖峰。

---

### Phase 3：V3 防骚扰频控与模板多级缓存（第 9～13 天）

> **核心策略**：接入 Redis + Lua 脚本把重复请求和超频轰炸挡在内存层，避免无效流量打穿 MySQL；接入 Caffeine 本地缓存 + RocketMQ 广播实现模板高频零穿透读取与多节点热更新一致性。

#### 3.1 本阶段接口清单与作用
- [ ] **`POST /api/v1/blacklist`**（新增 — 拉黑接收人）
  - **接口作用**：将投诉/退订的手机号或邮箱加入 Redis Set 黑名单（按渠道区分，如 `notify:blacklist:SMS`），阻断后续低优营销触达。
  - **核心逻辑**：入参 `receiver`、`channelType`（默认 `SMS`），执行 Redis `SADD`。
- [ ] **`DELETE /api/v1/blacklist`**（新增 — 解封接收人）
  - **接口作用**：客服处理用户误退订，将指定手机号或邮箱从黑名单中移除，恢复其正常接收权限。
  - **核心逻辑**：Query 参数 `receiver`、`channelType`（默认 `SMS`），执行 Redis `SREM`。
- [ ] **改造 `POST /api/v1/messages/send`**（补全责任链黑名单、Lua 原子频控与多级缓存读模板）
  - **改造后新增作用**：在入 MQ 前完成三道拦截与缓存提速——黑名单过滤（高优验证码按配置放行）、`bizId` 原子防重、单用户多维度滑动窗口频控；同时模板读取从查 DB 转为走 JVM 本地内存。
- [ ] **改造 `PUT /api/v1/templates/{templateCode}`**（增加缓存同步与集群广播失效）
  - **改造后新增作用**：模板修改或启停后，同步更新/删除 Redis 缓存并广播通知所有 `notify-core` 节点失效本地 Caffeine 旧模板，消除集群脏读。

#### 3.2 核心实现细节
- [ ] 引入 `spring-boot-starter-data-redis` 与 `com.github.ben-manes.caffeine:caffeine`。
- [ ] **补全责任链 `BlacklistHandler`**：查询 `SISMEMBER notify:blacklist:{channelType} {receiver}`；若为低优消息且命中黑名单，记录一条拦截流水（`status = 40`，`fail_reason = "命中黑名单"`）并拦截返回；高优验证码配置允许跳过。
- [ ] **编写并集成 Lua 原子脚本**（`src/main/resources/lua/idempotent_freq_check.lua`，补全 `IdempotentFreqHandler`）：
  - 单次原子执行：① 检查 `EXISTS notify:idem:{bizId}` 防重（重复直接返回拒绝码，不写重复流水）；② 对 `notify:freq:tpl:{templateCode}:{receiver}`（如 1 分钟最多 1 条）和 `notify:freq:day:{channelType}:{receiver}`（如单日营销最多 3 条）两个 ZSet 执行 `ZREMRANGEBYSCORE` 清理过期窗口并 `ZCARD` 判断次数；③ 全部校验通过才同时写入 `SETEX notify:idem:{bizId}` 与两个 ZSet 节点（`ZADD` + `EXPIRE`）。频控拦截时（新 `bizId`）写入 `status = 40` 记录原因，便于客服查单。
- [ ] **模板多级缓存与广播热更新**：
  - 搭建 `TemplateCacheService`：`Caffeine (L1, maximumSize + expireAfterWrite) -> Redis (L2, 空值防穿透 + 随机 TTL) -> MySQL (L3)`。
  - 定义广播 Topic `MSG_TEMPLATE_REFRESH_TOPIC`，`TemplateRefreshConsumer` 设置 `messageModel = MessageModel.BROADCASTING`，收到更新事件后精准 `invalidate(templateCode)`。

#### 3.3 验收与并发压测（必做）
- [ ] **并发幂等与频控防击穿测试**：
  1. JMeter 携带相同 `bizId` 发起 `100` 并发请求 → 验证仅 `1` 条入队，其余 `99` 条在 Lua 层被拦截，MySQL 零唯一索引异常。
  2. 不同 `bizId`、同一手机号 `1` 秒内并发发起 `50` 次请求 → 核对实际入队条数严格等于频控阈值，零超发漏拦。
- [ ] **双实例缓存一致性测试**：本地同时启动两个 `notify-core` 实例（`8080` 与 `8082` 端口），分别发送请求预热双方 Caffeine 缓存；调 `8080` 的 `PUT /api/v1/templates/SMS_LOGIN_OTP` 修改文案后，立刻调 `8082` 发送消息，查单确认渲染内容已秒级切换为新版。
- [ ] **模板表零穿透验证**：高频压测期间观察 MySQL 查询计数（`SHOW GLOBAL STATUS LIKE 'Com_select'`），确认 `msg_template` 读流量几乎全部被本地缓存吸收。

---

### Phase 4：V4 外部弱依赖容灾与自动切流（第 14～17 天）

> **核心策略**：将 `notify-core` 调用外部供应商的 HTTP 客户端重构为供应商级独立连接池，并用 Resilience4j 保护主通道，在外部供应商卡顿或大面积报错时自动熔断切流，保障中台整体可用性。

#### 4.1 本阶段接口清单与作用
- [ ] **`GET /api/v1/monitor/circuit-breakers`**（新增 — 熔断器实时状态监控接口）
  - **接口作用**：直接读取 Resilience4j `CircuitBreakerRegistry` 暴露内部状态面板（当前状态 `CLOSED` / `OPEN` / `HALF_OPEN`、滑动窗口失败率、慢调用比例及请求统计），用于在故障演练期间每秒观测熔断跳闸与自动恢复全过程。
- [ ] **改造消费侧外部调用链路**（`VendorClient` + `SmsVendorGateway`）
  - **改造后作用**：主供应商 `VENDOR_A` 调用出现异常或慢响应触发熔断后，自动无感降级调用 `mock-vendor` 的 `POST /mock/vendor-b/send` 完成送达，并在流水中记录实际生效的 `vendor_code`。

#### 4.2 核心容灾实现
- [ ] 在 `notify-core/pom.xml` 引入 `org.apache.httpcomponents.client5:httpclient5`、`io.github.resilience4j:resilience4j-spring-boot3:2.2.0`、`org.springframework.boot:spring-boot-starter-aop`。
- [ ] **独立 HTTP 连接池隔离**：基于 `httpclient5` 的 `PoolingHttpClientConnectionManager` 为 `VENDOR_A` 和 `VENDOR_B` 分别绑定独立的 `RestClient` 实例，各自设置严格连接超时、读取超时和最大连接数，避免慢通道打满全局连接。
- [ ] **Resilience4j 熔断与切流编排**：在 `application.yml` 为 `vendorA` 实例配置滑动窗口熔断参数（如窗口大小 `20`、失败率阈值 `50%`、慢调用阈值 `1000ms`、慢调用比例 `50%`、`OPEN` 冷却 `15s`、`HALF_OPEN` 放行 `5` 个探测请求）；当捕获 `CallNotPermittedException` 或主通道调用异常时，降级切流至 `VENDOR_B`。

#### 4.3 故障演练与自愈验证（必做）
- [ ] **故障切流演练**：JMeter 以 `20 QPS` 持续发送短信；期间调 `POST /mock/config` 将 `VENDOR_A` 报错率调至 `80%`（或延迟调至 `3000ms`），轮询 `GET /api/v1/monitor/circuit-breakers`、`POST /mock/config` 统计计数与 `msg_record`：
  - 验证数秒内熔断器状态从 `CLOSED` 跳变为 `OPEN`，后续流量毫秒级切换给 `VENDOR_B`（`vendor_code = VENDOR_B`），故障期间总体发送成功率维持 `99%` 以上。
- [ ] **自动恢复演练**：维持 `20 QPS` 压测，等待 `15` 秒以上后调用 `/mock/config` 将 `VENDOR_A` 恢复为 `failRate=0`、`delayMs=50ms`，观察熔断器经过 `HALF_OPEN` 放行 5 次探测成功后自动切回 `CLOSED`，主通道流量无人工介入自愈回切。

---

### Phase 5：V5 异步攒批落库、乱序状态机与全链路验收（第 18～21 天）

> **核心策略**：彻底解除主链路与回执回调对 MySQL 的单条同步写压；通过 RocketMQ 日志总线攒批 + JDBC 批处理提升写吞吐，并用严格单向状态机兜底免疫回执乱序和重复回调。

#### 5.1 本阶段接口清单与作用
- [ ] **`POST /mock/callback/replay`**（`mock-vendor` 新增 — 回执手动重放与干扰测试接口）
  - **接口作用**：指定 `messageId` 和 `vendorMsgId` 连续向中台 `/api/v1/callback/sms` 重放 N 次回调（支持模拟 `30` 已送达与 `40` 失败或乱序重放），专用于验证高并发下重复投递与逆序回调不会破坏数据库终态。
- [ ] **改造 `POST /api/v1/messages/send`（责任链入队/拦截阶段）及消费者发送结果上报**
  - **改造后作用**：取消发送链路对 `msg_record` 的同步 `INSERT` / `UPDATE`，改为发送统一状态事件 `MsgLogEvent`（状态 `10` 已受理、`20` 通道已受理、或拦截/失败 `40`）至 `MSG_LOG_TOPIC`。
- [ ] **改造 `POST /api/v1/callback/sms`**
  - **改造后作用**：回调接口收到第三方回执后不再直连 MySQL，只校验并投递 `MsgLogEvent`（`30`/`40`）到 `MSG_LOG_TOPIC` 后立即回复 HTTP 200，实现高并发回调极速应答与削峰。

#### 5.2 核心批处理与防乱序状态机实现
- [ ] 在 `notify-core` 的 `application.yml` 数据库 URL 增加 `rewriteBatchedStatements=true` 开启 MySQL 真批处理。
- [ ] 编写 `LogArchiveConsumer` 消费 `MSG_LOG_TOPIC`：采用批量拉取/本地缓冲攒批机制（攒满 `100` 条或等待超过 `500ms` 触发一次刷盘）。
- [ ] 在落库服务实现**批次内合并 + 单向状态机防乱序**：
  - 同一批次内按 `message_id` 先行聚合多个状态事件，保留最高合法状态及全部非空基础字段（`30/40` 终态优先，且两终态互不覆盖）。
  - 初始新流水执行批量 `INSERT ... ON DUPLICATE KEY UPDATE`；状态推进事件（`20/30/40`）执行 JDBC 批处理条件更新：`WHERE message_id = ? AND status NOT IN (30, 40) AND status < #{newStatus}`。
  - 若极少数情况出现 `30` 回执先于 `10` 入库事件跨批次到达（更新影响行数为 0），将该条推进事件短暂延迟重投 `MSG_LOG_TOPIC` 兜底，待 `10` 落库后完成闭环；后续延迟到达的 `20` 将被条件拦截丢弃。

#### 5.3 乱序重放、写库吞吐与综合回归（必做）
- [ ] **回调乱序与连续重放专项测试**：
  1. 通过 `/mock/config` 将 `callbackDelayMs` 设为 `0ms`，同时在 `SmsChannelSender` 投递 `20 通道已受理` 事件前临时加 `500ms` 延迟，故意制造“`30 已送达` 先于 `20 通道已受理` 到达数据库”的乱序场景。
  2. 调用 `POST /mock/callback/replay` 对同一条已送达消息连续重放 `5` 次回调（夹杂状态 `40` 或 `20` 干扰），查库确认状态稳稳停留在 `30 已送达`，零状态回退与脏写。
- [ ] **写库吞吐对比测试**：对比 V4 同步直写 MySQL 与 V5 MQ 攒批落库连续写入 `5 万` 条流水的落库总耗时、HikariCP 活跃连接占用及发送端吞吐量。
- [ ] **全链路综合回归与成果沉淀**：混合高低优流量、中途注入 `VENDOR_A` 故障、并发触发幂等频控与修改模板，跑完一轮 `5` 分钟综合压测；将全部对比数据填入第四节表格并整理写入项目 `README.md`。

---

## 四、本地压测基线与优化对比记录表

> 完成各阶段压测后，将相同机器与环境口径下的实测数据填入下表并留存 JMeter 报告截图，直接用于简历描述和面试回答：

| 版本阶段 | 核心实现方案 | 压测场景与并发数 | 样本总数 | 吞吐量 (QPS) | 平均耗时 (ms) | P99 耗时 (ms) | 异常率 / 核心验证结果 |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **V1 基线版（慢通道）** | 同步直连 `VENDOR_A`（延迟 `500ms`）+ 直写 DB | `/send` 200 并发 | | | | | 记录线程阻塞与 P99 恶化基线 |
| **V1 基线版（外部故障）** | 同步直连 `VENDOR_A`（80% 报错 / `3000ms`） | `/send` 200 并发 | | | | | 记录级联失败报错率 |
| **V1 基线版（并发重放）** | 无缓存防重，直接写 MySQL 唯一索引 | 同 `bizId` 50 并发 | | — | | | 记录唯一索引冲突异常数 |
| **V2 隔离版（异步削峰）** | 责任链 + RocketMQ 分级入队（`VENDOR_A` 仍 `500ms`） | `/send` 200 并发 | | | | | 验证同步入口耗时降至 `10ms` 内 |
| **V2 隔离版（抗积压）** | 高/低优 Topic + 独立 `ThreadPoolExecutor` | 低优 5 万积压 + 高优 100 条 | | — | | | 验证高优验证码端到端耗时 |
| **V3 防重与频控版** | Redis + Lua 原子校验 + Caffeine 广播缓存 | 同 `bizId` 100 并发 / 同号 50 并发 | | | | | 零 DB 冲突、零超发、模板读穿透 ≈ 0 |
| **V4 容灾切流版** | `httpclient5` 独立连接池 + Resilience4j 主备切流 | 20 QPS 下注入 `VENDOR_A` 80% 报错 | | — | | | 故障窗口总体发送成功率 ≥ 99% |
| **V5 攒批落库版** | `MSG_LOG_TOPIC` 攒批 + `rewriteBatchedStatements=true` | 连续写入 5 万条流水（对比直写） | 50000 | | | | 落库总耗时对比 & 乱序/5次重放零回退 |

---

## 五、面试通关自检题库（达到可面试水平标准）

> 在项目收尾前，对着自己写的源码把下面 **10 个连环深挖问题** 脱稿讲通（重点讲清“为什么这样设计”和“极端故障怎么兜底”）：

1. **为什么按“渠道 + 优先级”拆 RocketMQ Topic 和独立线程池，而不是共用一个队列或仅靠线程优先级？**
   - 讲清队头阻塞原理：低优群发任务（如 5 万条营销短信）会把共享队列和线程池全部塞满，触发拒绝或长期排队，导致登录验证码迟迟不被消费；物理双隔离（独立 Topic + 独立 ConsumerGroup + 独立 `ThreadPoolExecutor`）才能保证高优链路毫秒级调度。
2. **用 Redis + Lua 做幂等和滑动窗口频控，比 MySQL 唯一索引 + 定时统计优势在哪？Lua 原子性要注意什么？**
   - 对比高并发重放直接打穿到 MySQL 触发死锁/唯一索引异常对连接池的损耗；讲清 Lua 将 `bizId` 检查、ZSet `ZREMRANGEBYSCORE` 清理、`ZCARD` 判断、`ZADD` 写入合为一次原子执行防止并发击穿阈值，以及 ZSet 过期清理防内存泄漏。
3. **夜间静默延迟投递，如果直接把半夜积压的消息全部定时在早上 `08:00:00` 发出会有什么问题？怎么解决？**
   - 解释“开闸惊群/流量尖峰”打垮下游渠道和自身消费者的问题；讲清叠加随机 Jitter（如 `0～30` 分钟）把流量平滑打散的工程手段。
4. **模板既然已经放进 Redis 了，为什么还要多加一层 Caffeine 本地缓存？多节点部署修改模板怎么保证一致性？**
   - 对比纳秒级 JVM 内存访问与 Redis 网络 RTT；解释“先改 MySQL 再更新 Redis + RocketMQ `BROADCASTING` 广播模式逐节点清理 Caffeine”，以及结合随机 TTL 的最终一致性兜底。
5. **外部渠道调用为什么要给不同供应商配独立的 `httpclient5` 连接池？Resilience4j 的三种状态是怎么流转的？**
   - 如果共用一个连接池，单家慢供应商（如 3 秒才超时）会占满全部连接导致健康备通道也发不出去；完整讲清 `CLOSED → OPEN → HALF_OPEN → CLOSED` 的触发阈值、快速失败降级切流及半开探测自愈过程。
6. **RocketMQ 异步发消息或回调乱序时，如果“30 已送达”比“20 通道已受理”更早到达数据库怎么处理？**
   - 讲清严格递增的单向状态机（`10 < 20 < 30/40`）、批内内存合并、条件 SQL `WHERE status NOT IN (30, 40) AND status < #{newStatus}` 防回退，以及两终态（`30` 与 `40`）互不覆盖和 `30` 早于 `10` 跨批到达时的重投兜底。
7. **V5 为什么开启 `rewriteBatchedStatements=true`？攒批消费如果消费者宕机了消息会丢吗？**
   - 说明 MySQL JDBC 默认批处理仍是一条条发网络包，开启后才会合并为多值批量 SQL（大幅降低 RTT）；说明只有批次成功落盘事务提交后才向 RocketMQ 返回 ACK，宕机未 ACK 的批次会被重新拉取，配合幂等/单向状态机实现不丢不乱。
8. **你们的责任链模式和策略模式分别解耦了什么变化点？如果明天新增一个企微 Webhook 渠道要改哪些代码？**
   - 责任链解耦“发送前横切风控规则”（参数、模板、黑名单、幂等频控、静默、入队，可独立插拔调整顺序）；策略模式解耦“具体渠道发送协议”，新增渠道只需新增一个 `ChannelSender` 实现类与对应 Topic/Consumer，主流程与现有短信逻辑零改动。
9. **本地写一个 `mock-vendor` 来演练有什么好处？你怎么通过它制造出真实生产故障的？**
   - 低成本零付费就能稳定复现慢响应、高报错率、极速回调乱序、重复回调 5 次等极端场景，并且能与 JMeter 结合打出可量化的优化前/后对照组数据。
10. **压测过程中遇到了什么实际性能瓶颈或 Bug？你是怎么定位并解决的？**
    - 提前留存 1～2 个真实排障记录（例如：V1 线程池打满超时、JDBC 未加 `rewriteBatchedStatements` 导致批处理提速不明显、ZSet 滑动窗口未设过期导致内存增长等）。

---

## 六、日常开发防踩坑与 Git 纪律

1. **小步提交，禁止攒大补丁**：每完成一个阶段内的独立能力（如 V1 同步链路、V2 责任链与隔离、V3 Lua 频控脚本、V4 熔断切流、V5 攒批落库），本地验证通过后立刻 `git commit`（格式：`feat:` / `fix:` / `test:` / `docs:`）。
2. **先 Postman/单测通链路，再开 JMeter**：功能逻辑和控制台 SQL 未核对正确前不要盲目并发压测；每次改动养成盯控制台日志与 `msg_record` 表状态变化的习惯。
3. **留存每阶段压测证据**：每跑完一个阶段就将真实数据填入第四节表格并保留 JMeter 结果截图，避免最后做完 V5 却丢失 V1 崩溃对照组数据。
