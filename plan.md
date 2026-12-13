# NotifyHub 开发与面试通关计划

> **项目定位**：企业级统一消息触达与推送中台（聚焦责任链/策略解耦、RocketMQ 高低优物理隔离、大流量人群包流式分片与秒级撤回、DFA 敏感词与计费护栏、Resilience4j 熔断切流、Caffeine+Redis 广播热更新、MQ 攒批与单向状态机防乱序）。  
> **目标节点**：约 3 周（21 天）完成 `NotifyHub` 编码、故障演练、JMeter 压测对比与文档沉淀，同步补齐简历 7 条量化亮点并可串联 `AegisOps` 作为被监控排查目标服务。  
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
| **Phase 2** | 第 4～8 天 | V2 责任链/策略模式重构 + RocketMQ 高低优隔离 + DFA 敏感词与计费护栏 | 5 万积压下高优百毫秒送达 + DFA 敏感词/占位符/超长计费拦截 |
| **Phase 3** | 第 9～13 天 | V3 人群包流式分片防 OOM 与秒级撤回 + Redis 黑名单 + Caffeine 多级缓存热更新 | 限堆 `-Xmx128m` 十万人群包零 OOM + 秒级撤回止损 + 双实例缓存毫秒级刷新 |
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
- [x] **`POST /api/v1/messages/send`**（统一消息发送入口 — V1 同步直连版）
  - **接口作用**：上游业务系统（登录、交易、营销）触达用户的统一入口。
  - **核心逻辑**（V1 故意同步直连执行）：
    1. 入参校验（`bizId`、`templateCode`、`receiver`、`params`）。
    2. 查 MySQL `msg_template` 确认模板启用，完成 `${key}` 占位符替换并校验无遗漏变量。
    3. 生成全局唯一 `messageId`，向 `msg_record` 插入初始记录（`status = 10` 已受理）。
    4. 使用 `RestClient` 同步 HTTP POST 调用 `mock-vendor` 的 `/mock/vendor-a/send`。
    5. 拿到外部流水号 `vendorMsgId` 后更新 `msg_record`（`status = 20` 通道已受理、`vendor_code = VENDOR_A`、`vendor_msg_id`），返回 `messageId`。
- [x] **`POST /api/v1/callback/sms`**（外部短信异步回执接口）
  - **接口作用**：接收外部供应商异步推送的送达结果（成功送达或停机/空号等失败原因），补齐触达终态闭环。
  - **核心逻辑**：接收 `messageId`、`vendorMsgId`、`delivered`（是否送达）、`failReason`，按 `vendor_msg_id`（或 `message_id`）将 `msg_record` 状态更新为 `30`（已送达）或 `40`（终态失败）。
- [x] **`GET /api/v1/messages/{messageId}`**（客服按消息 ID 查单接口）
  - **接口作用**：客服或业务方排障入口，输入 `messageId` 查询消息渲染后的文案、实际供应商及当前流转状态/失败原因。

**模拟供应商 `mock-vendor`（端口 `8081`，3 个接口）：**
- [x] **`POST /mock/vendor-a/send`**（模拟主短信供应商 `VENDOR_A`）
  - **接口作用**：在本地零成本模拟主外部短信供应商，按配置制造网络慢响应或异常报错，并在受理后异步回执中台。
  - **核心逻辑**：按配置执行 `Thread.sleep(delayMs)`，按 `failRate` 概率抛 HTTP 500；若成功则返回 `vendorMsgId`（前缀 `VA_`），并在后台线程池按 `callbackDelayMs` 异步 POST 回调 `http://localhost:8080/api/v1/callback/sms`。
- [x] **`POST /mock/vendor-b/send`**（模拟备用短信供应商 `VENDOR_B`）
  - **接口作用**：模拟备用外部短信通道，拥有独立延迟与报错率配置（供 V4 熔断切流演练使用）。
- [x] **`POST /mock/config`**（动态故障注入配置接口）
  - **接口作用**：免重启动态修改 `VENDOR_A` / `VENDOR_B` 的 `delayMs`、`failRate`、`callbackDelayMs`、`callbackFailRate`，并返回修改后的当前配置与累计接单统计计数，支撑全部异常演练。

#### 1.2 Week 1 验收与 JMeter 基线压测（必做）
- [x] **Postman / `curl` 单线程闭环**：新增/使用 `SMS_LOGIN_OTP` 模板 → 调 `/api/v1/messages/send` → 等待 1 秒后调 `GET /api/v1/messages/{messageId}`，确认状态从 `10 → 20 → 30`。
- [x] **JMeter 三组基线压测**（保存脚本至 `jmeter/v1_baseline.jmx`）：
  1. **慢通道阻塞压测**：调 `/mock/config` 将 `VENDOR_A` 的 `delayMs` 设为 `500ms`，JMeter 开 `200` 线程并发压测 `/api/v1/messages/send`。
  2. **故障雪崩压测**：将 `VENDOR_A` 的 `failRate` 设为 `0.8`、`delayMs` 设为 `3000ms`，持续压测观察中台报错率与耗时。
  3. **并发重放压测**：用完全相同的 `bizId` 同时发起 `50` 个并发请求，观察控制台 `DuplicateKeyException` 异常日志与数据库表现。
- [x] **记录 V1 基线结果**（填入第四节对比表）：预期观察到 `500ms` 延迟下 Tomcat 线程迅速耗尽、P99 飙升至数秒；外部故障时整个中台大面积报错；重复 `bizId` 全部打穿至 MySQL 触发唯一索引冲突。

##### 1.2 实测结果（2026-12-03，12 核 / 14G，MySQL 8.0.44，JMeter 5.6.3）

- **单线程闭环（`curl`）**：`POST /api/v1/messages/send` 返回 `code=0, status=20`；按时序观测流水依次流转 `10`（受理）→ `20`（`VENDOR_A` 返回 `VA_...`）→ `30`（异步回执 1s 后送达），文案渲染正确。
- **JMeter 三组基线**（脚本 `jmeter/v1_baseline.jmx`，详细命令见 `jmeter/README.md`）：

| 场景 | 供应商配置 | 并发 / 时长 | 样本数 | QPS | 平均耗时 | P99 | 业务错误率 |
| :--- | :--- | :--- | ---: | ---: | ---: | ---: | ---: |
| 慢通道阻塞 | `delayMs=500, failRate=0` | 200 并发 / 45s | 16445 | 365.9 | 543ms | 750ms | 0% |
| 慢通道加压 | `delayMs=500, failRate=0` | 500 并发 / 45s | 17288 | 378.0 | 1302ms | 1794ms | 0% |
| 慢通道加压 | `delayMs=500, failRate=0` | 1000 并发 / 45s | 17996 | 383.7 | 2531ms | 2725ms | 0% |
| 故障雪崩 | `delayMs=3000, failRate=0.8` | 200 并发 / 45s | 3000 | 64.3 | 3052ms | 3236ms | 79.37% |
| 并发重放 | `delayMs=100, failRate=0` | 同 `bizId` 50 并发单轮 | 50 | — | 49ms | 134ms | 1 成功 / 49 冲突 |

**基线结论（V2/V3 优化靶子）**：
1. **慢通道锁死吞吐**：`500ms` 延迟下并发拉到 200 / 500 / 1000，QPS 恒定在 `366 ~ 384`，平均耗时线性劣化（`543ms → 1302ms → 2531ms`），Tomcat 200 线程被同步 HTTP 占满。
2. **故障 1:1 雪崩**：`failRate=0.8` 导致业务错误率 `79.37%`（2381 条落 `40`、619 条落 `30`），无隔离与降级。
3. **重放直击 MySQL**：同 `bizId` 50 并发单轮 1 成功 / 49 撞 `uk_biz_id`；持续压 10s（16425 次）有 16424 次 INSERT 冲突且每次均先查模板，需在 V3 用 Redis `SETNX` 前置拦截。

---

### Phase 2：V2 架构重构、高低优物理隔离与内容风控（第 4～8 天）

> **核心策略**：引入 RocketMQ，将同步发送解耦为“前置责任链校验入队 + 隔离异步投递”；用责任链与策略模式解耦横切风控和渠道协议；落地 **DFA 敏感词拦截 + 模板占位符强校验 + 短信拆分计费条数预估**，在消息出队前彻底拦截故障文案与预算资损。

#### 2.1 本阶段接口变化与作用
- **本阶段不新增外部接口**，仅对已有 **`POST /api/v1/messages/send`** 进行异步架构与风控重构：
  - **改造后接口作用**：从“同步阻塞等待第三方 HTTP 返回”转变为“责任链前置校验（含敏感词、占位符与计费条数拦截）+ 写入初始记录 + 按优先级投递 RocketMQ 后立刻返回 `messageId`”，使上游响应脱离外部通道耗时影响，同时支持 `SMS` 和 `EMAIL`（日志模拟）双渠道扩展。

#### 2.2 核心重构与中间件落地
- [x] 在 `notify-core/pom.xml` 引入 `org.apache.rocketmq:rocketmq-spring-boot-starter:2.3.1`，并在 `application.yml` 配置 NameServer（本地可用 `podman` 或二进制包启动 RocketMQ 单机版）。
- [x] 在 `ErrorCode` 补充 `SENSITIVE_WORD_INTERCEPTED`、`SMS_BILLING_LIMIT_EXCEEDED`（并清理不再使用的 `FREQ_LIMIT_EXCEEDED` 枚举）。
- [x] **责任链模式重构发送链路**（`chain/` 包，按序执行 5 个节点）：
  1. `ParamCheckHandler`：基础非空与接收人格式校验。
  2. `TemplateRenderHandler`：校验模板存在与启用状态，复用/强化 `TemplateRenderer`（占位符参数强校验 + 渲染后二次检查不允许残留未替换 `${...}`）。
  3. `SensitiveWordAndBillingHandler`（**DFA 敏感词 + 计费预估护栏**）：
     - **DFA 敏感词过滤**：启动时加载敏感词库构建前缀树（Trie），对渲染正文做 $O(N)$ 扫描，命中敏感词则直接拦截（记录 `status = 40`，`fail_reason = "触发敏感词拦截: xxx"`）。
     - **短信拆分计费预估**：按运营商标准计算预计计费条数（单条长度 `<= 70` 字符计 1 条，长短信按 `67` 字符/条向上取整；纯 ASCII 可按 `140`/`134` 或统一保守按 `70`/`67` 口径），超过配置上限（如 `maxSmsSegments = 3`）即触发资损拦截。
  4. `BlacklistHandler`：V2 先留空壳直接放行（V3 接入 Redis Set）。
  5. `MqDispatchHandler`：写入 `msg_record`（`status = 10`），按优先级路由投递到 RocketMQ，随后立刻向上游返回。
- [x] **策略模式 + RocketMQ 双维度物理隔离与自定义线程池**：
  - 拆分 `MSG_SMS_HIGH_TOPIC`（高优实时短信）、`MSG_SMS_LOW_TOPIC`（低优营销短信）、`MSG_EMAIL_TOPIC`（邮件）。
  - ~~在 `ThreadPoolConfig` 为高优与低优消费者组分别创建独立的 `ThreadPoolExecutor`~~ **（已修正为消费线程同步外发，见下方实施记录）**
  - 编写 `HighPrioritySmsConsumer`、`LowPrioritySmsConsumer`、`EmailConsumer`，消费后通过策略路由器 `ChannelRouter` 找到对应策略实现（`SmsChannelSender` 调 `VENDOR_A`，`EmailChannelSender` 先打日志模拟）完成发送并更新 `msg_record`（`status = 20` 或 `40`），新增渠道无需改动主链路代码。

##### 2.2 实施记录与关键设计调整（2026-12-03 ～ 12-08）

**1. 本地 RocketMQ 环境（Podman）**

```bash
# 复用已有容器（镜像 apache/rocketmq:5.1.4，网络 rocketmq-net）
podman start rocketmq-namesrv rocketmq-broker
podman exec rocketmq-broker sh mqadmin clusterList -n rocketmq-namesrv:9876
```

`notify-core` 连接 `127.0.0.1:9876`，生产者组 `notify-core-producer`，测试环境通过 `application-test.yml` 关闭 `notify.mq.consumers-enabled=false` 避免单测被后台消费干扰。

**2. 核心类与消费组配置**

- **责任链**：`SendChainConfig` 按序装配 `ParamCheckHandler → TemplateRenderHandler → SensitiveWordAndBillingHandler → BlacklistHandler → MqDispatchHandler`；配套 `SensitiveWordFilter`（前缀树 DFA，`classpath:sensitive-words.txt`）与 `SmsBillingCalculator`（`<=70` 计 1 条，超出按 `67` 字向上取整，上限 `max-segments=3`）。
- **渠道策略**：`ChannelRouter` 启动时注册 `SmsChannelSender`（调 `VENDOR_A`）与 `EmailChannelSender`（日志模拟 `EMAIL_MOCK`）。
- **消费组隔离参数**（三个独立消费组，取代原 `ThreadPoolConfig`）：

| 消费者 | Topic | 消费组 | 线程（常驻 / 最大） | `maxReconsumeTimes` | `delayLevelWhenNextConsume` |
| :--- | :--- | :--- | :---: | :---: | :---: |
| `HighPrioritySmsConsumer` | `MSG_SMS_HIGH_TOPIC` | `notify-core-sms-high-group` | 8 / 32 | 3（`0/1/2`） | `1`（固定 `1s`） |
| `LowPrioritySmsConsumer` | `MSG_SMS_LOW_TOPIC` | `notify-core-sms-low-group` | 4 / 16 | 3（`0/1/2`） | `0`（自动 `10s / 30s`） |
| `EmailConsumer` | `MSG_EMAIL_TOPIC` | `notify-core-email-group` | 2 / 8 | 3（`0/1/2`） | `0`（自动 `10s / 30s`） |

**3. 关键设计修正与可靠性加固**

| 改造点 | 解决的问题 | 落地实现 |
| :--- | :--- | :--- |
| **同步消费替代异步线程池** | 消费线程丢进自建线程池后立即 ACK，崩溃会丢消息且不提升吞吐 | 删 `ThreadPoolConfig`，消费线程经 `ConsumerSendBridge` 同步执行 `sendAndUpdate`，回写后再 ACK；隔离改由独立消费组线程池承担 |
| **超时拆码与 `45` 中间态** | 读超时代表「可能已送达」，当作失败重投会引发重复验证码 | `VendorClient` 拆 `VENDOR_REJECTED(5001)`、`VENDOR_UNREACHABLE(5002)`、`VENDOR_TIMEOUT(5003)`（仅 `ConnectException` 判未送达，其余保守判未知）；`5003` 不重试，落 `45 结果未知` 并 ACK，由回执推进为 `30 / 40` |
| **消费幂等（`15` 状态抢占）** | RocketMQ 至少一次投递下重复消费会重复调用供应商 | 外发前条件更新 `10 → 15`（`MessageDispatchExecutor.tryClaim`），仅影响行数为 1 的赢家发短信；可重试失败释放回 `10`，超时不释放；外发成功后回写 `20` 失败只告警并 ACK，不释放、不重投（由 Reaper 转 `45`、回执收敛）；回写均带状态条件防覆盖回执 |
| **入口原子性（事务消息）** | 先插 `10` 再 `syncSend` 之间崩溃会留下「有流水无消息」的悬空记录 | `MqDispatchHandler` 改经 `TransactionalMessageSender` 发半消息；`MsgRecordTransactionListener` 用 `TransactionTemplate` 显式提交 `10` 后回报 `COMMIT`（重复 `bizId` / 失败回报 `ROLLBACK`），崩溃由 `checkLocalTransaction` 查库恢复 |
| **高优重投收紧到 `1s`** | 默认 `delayLevelWhenNextConsume=0` 走 `10s / 30s`，验证码 40s+ 重试无意义 | `HighPrioritySmsConsumer` 设 `delayLevelWhenNextConsume=1`（延迟级别从 1 计数，级别 1 = `1s`）；低优与邮件保持 `0` 避免放大 broker 压力 |
| **失败与悬空兜底** | 重试耗尽静默落 `40` 无告警；`15` 卡死退回 `10` 不会自动重投 | `msg_record` 增 `error_code`、`manual_review`；耗尽写错误码 + `manual_review=1` + `[ALERT]`；`StuckStatusReaper` 将超时 `15`（>60s）转 `45 + manual_review=1`，超时 `45`（>120s）转 `40`（保留标记）；`CallbackService` 回执到达时清空 `manual_review`（显式 `lambdaUpdate().set()`） |

**4. 供应商侧业务幂等（2026-12-08）**

中台 `15` 抢占仅防止重复消费，无法阻止「重复送达供应商」导致的多条短信；因此 `mock-vendor` 新增独立库表 `mock_vendor.vendor_idempotency`（与 `notify_hub` 物理隔离），按唯一索引 `uk_vendor_message (vendor_code, message_id)` 实现无锁并发去重：

- **状态与指纹**：`status=0`（发送中）/ `1`（已受理），保存 `receiver` + `content_hash`(MD5) 校验请求一致性。
- **主流程**：独立短事务先 `INSERT status=0` 抢占（不与延迟模拟同事务，防长持锁）→ 正常受理与异步回执 → 回写 `status=1, vendor_msg_id`；同步故障时 `DELETE WHERE status=0` 释放以便重试。
- **冲突处置**：命中唯一索引时，指纹不符返 `HTTP 409 + [ALERT]`；`status=1` 直接复用原 `vendor_msg_id`（不重发/不重复回执，记 `duplicateSuppressedCount`）；`status=0` 轮询等待（超时返 `409`），超期（>60s）由请求路径接管或 `@Scheduled evictExpired` 清理（已受理保鲜 24h）。
- **验证与边界**：`VendorIdempotencyStoreTest` 7 例直连真实 MySQL（含 8 线程并发唯一赢家、指纹冲突 `409`、释放重抢、超时接管与清理）；`MockVendorServiceTest` 新增 5 例、`MockVendorControllerTest` 新增 3 例；端到端重放同 `messageId` 统计 `totalRequests=2 / acceptedCount=1 / duplicateSuppressedCount=1 / callbackDeliveredCount=1`，同键换内容返 `409`。`mock-vendor` 已配独立 Hikari 池 30 避免争抢 `max_connections=151`。后续可基于该能力将中台 `15` 卡死升级为自动退回 `10` 重投（尚未实施）。

> 当前自动化测试：`notify-core` 85 个 + `mock-vendor` 36 个（含真实 DB 并发抢占、事务回查、45 收敛与供应商幂等）。详细链路、已解决问题复盘及当前待办见本地文档 `docs/private/`。

#### 2.3 验收与 JMeter 隔离压测（必做）
- [x] **同步响应对比压测**：保持 `VENDOR_A` 延迟为 `500ms`，使用同一份 `200` 并发压测脚本打向 `/api/v1/messages/send`，对比 V1 记录 QPS 提升倍数与 P99 耗时（预期平均耗时从 `500ms+` 降至 `10ms` 以内）。
- [x] **物理隔离抗积压测试**：通过 JMeter 先往低优模板连续发送 `5 万` 条消息制造 `MSG_SMS_LOW_TOPIC` 严重积压；在低优线程池全力消费积压期间，持续发送 `100` 条高优验证码请求，通过日志记录端到端耗时（预期高优验证码仍在百毫秒级送达，零队头阻塞）。
- [x] **DFA 敏感词与计费护栏测试**：分别构造命中敏感词的文本、包含未替换占位符的模板、以及渲染后超过 `210` 字（拆分成 4 条短信）的超长参数请求，验证入队前均被精准拦截且落库 `status = 40` 和明确 `fail_reason`，记录单条 DFA 校验平均耗时（微秒级）。

##### 2.3 实测结果与连接池容量扫描（2026-12-05 ～ 12-07）

> 压测环境：本机 12 核 / 14G，MySQL 8.0.44，RocketMQ 5.1.4，JMeter 5.6.3；复现命令见 `jmeter/README.md`。

**① V1 vs V2 同步响应对比（`VENDOR_A` 固定 `500ms` 延迟，45s）**

| 版本与配置 | 并发 | 样本数 | QPS | 平均 | P50 | P99 | 说明 |
| :--- | :---: | ---: | ---: | ---: | ---: | ---: | :--- |
| V1 同步直连（默认池 10） | 200 | 16445 | 365.9 | 543ms | 530ms | 750ms | Tomcat 200 线程被同步 HTTP 占满 |
| V1 扩容连接池（池 50，`5e2b986` 复测） | 200 | 16250 | 362.1 | 541ms | — | 1214ms | 扩容无效（`Threads_connected=51`），反证 V1 瓶颈不在 DB |
| V2 异步入队（默认池 10） | 200 | 58416 | 1310.8 | 151ms | 135ms | 439ms | 外部 IO 剥离后，10 连接成为新瓶颈 |
| V2 异步入队（默认池 10） | 50 | 43080 | 1463.9 | 34ms | 32ms | 73ms | 低排队入口耗时（单请求 `curl` 均值 `5 ~ 7ms`） |
| V2 异步入队（池 30，最终定值） | 200 | 146500 | 3300.0 | 59ms | 51ms | 166ms | 收益与连接占比最优点（QPS 较 V1 提升 `9.0x`） |
| V2 异步入队（池 50，关闭消费者） | 200 | 172326 | 3882.3 | 50ms | 42ms | 179ms | QPS 较 V1 提升 `10.6x`（池 10 关消费者仅 `1396.5`，确认瓶颈在连接池） |

**② HikariCP 连接池容量扫描（200 并发 45s，关闭消费者排除消费干扰）**

| 池大小 | 样本数 | QPS | 相对增益 | 平均 | P50 | P95 | P99 |
| :---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 5 | 36661 | 822 | — | 242ms | 223ms | 399ms | 644ms |
| 10 | 65523 | 1472 | +79% | 135ms | 123ms | 239ms | 366ms |
| 20 | 111928 | 2518 | +71% | 79ms | 68ms | 152ms | 220ms |
| **30** | **146500** | **3300** | **+31%** | **59ms** | **51ms** | **115ms** | **166ms** |
| 50 | 182840 | 4133 | +25% | 47ms | 39ms | 98ms | 148ms |
| 80 | 194299 | 4376 | +6% | 45ms | 38ms | 84ms | 149ms |
| 120 | 204356 | 4597 | +5% | 43ms | 36ms | 83ms | 135ms |

- **定值结论**：最终配置 `maximum-pool-size: 30`、`minimum-idle: 10`、`connection-timeout: 3000`。增益在 20 之后显著衰减、80 之后接近平台期；池 30 既保留最后一段高收益（`+31%`，`P99=166ms`），又仅占 `max_connections=151` 的 `20%`，为多实例留足余量。
- **瓶颈归属**：池 30 下 `Threads_running` 峰值 32 / 均值 23、约 `8259 SQL/s`、锁等待为 `0`；MySQL CPU `136%`、应用 CPU `339%`，说明瓶颈已从连接池转移至 CPU 吞吐。

**③ 物理隔离抗积压**

- 先以 100 并发 45s 注入 `67723` 条低优营销消息，确认 `MSG_SMS_LOW_TOPIC` 积压约 `7 万` 条（受 `500ms` 延迟限制，低优消费约 `8 TPS`）。
- 积压期间间隔 `0.8s` 发送 10 条高优验证码：全部 `30 已送达`，入口入库 → 通道受理 `P50 = 1.0s`（含 `0.5s` 供应商延迟），零队头阻塞。
- 补充对照：一次并发抛 100 条高优耗时 `11 ~ 17s`（无积压对照 `9s`），受高优消费线程数硬约束（`8 / 0.5s ≈ 16 QPS`），非低优抢占。

**④ DFA 敏感词与计费护栏**

| 场景 | 响应 | 是否写 `msg_record` |
| :--- | :--- | :---: |
| 正文含「赌博」 | `4007 触发敏感词拦截: 赌博` | 否 |
| 模板 `${name}` 缺参 / 残留占位符 | `4004 模板占位符参数缺失` | 否 |
| 205 字正文（预估 4 条 > 上限 3） | `4010 短信预计计费条数 4 超出上限 3` | 否 |

- **DFA 扫描基准**（10 词词库，20 万次循环均值）：命中 12 字 `0.11 μs`、未命中 24 字 `0.17 μs`、未命中 200 字 `0.65 μs`。
- **与验收原口径偏差**：原计划要求拦截落 `status=40`，实际改为**入口直接拒绝、不写 `msg_record`**。原因是拦截节点先于入库执行，此时非空列可能缺失，更关键的是强行落库会占掉 `uk_biz_id` 唯一索引，导致上游修正参数后用同 `bizId` 重试撞上 `4005`。如需审计，后续单独建 `msg_intercept_log` 表。

---

### Phase 3：V3 人群包流式分片撤回、黑名单与模板多级缓存（第 9～13 天）

> **核心策略**：接入 Redis 与 Caffeine，落地**大流量人群包 `BufferedReader` 流式读取 + 分批投递防 OOM + 消费前二次校验秒级撤回**；补全黑名单过滤与请求幂等防重（使用基础 `SETNX` 拦截并发重放，无需 Lua）；搭建 `Caffeine + Redis` 多级缓存并经 RocketMQ 广播实现多实例毫秒级热更新。

#### 3.1 本阶段接口清单与作用
- [x] **`POST /api/v1/tasks/batch-send`**（新增 — 大流量人群包流式分片群发接口）
  - **接口作用**：接收运营上传的人群包文件（CSV/TXT，包含十万至百万级接收人及变量），以极低内存占用流式分批投递低优群发任务，防止大文件一次性读入内存引发 OOM。
  - **核心逻辑**：接收 `MultipartFile`、`templateCode`，生成唯一 `taskId` 并在 Redis 初始化任务状态（`RUNNING`）后立即返回 `taskId`；后台线程通过 `BufferedReader` 逐行流式读取，过滤黑名单及基础非法行后，每攒满 `500` 条封装为一个批消息（携带 `taskId` 与本批明细）投递至 `MSG_SMS_LOW_TOPIC`；读取循环内同步检查撤回标记，若任务已取消则立即中止读取并停止后续分片入队。
- [x] **`POST /api/v1/tasks/{taskId}/cancel`**（新增 — 群发任务秒级撤回接口）
  - **接口作用**：发现群发文案、价格或人群圈选出错时，一键叫停队列中尚未消费外发的批次，实现秒级止损。
  - **核心逻辑**：在 Redis 写入撤回标志（`SET notify:task:cancel:{taskId} 1 EX 86400`），并向 `MSG_TASK_CANCEL_TOPIC` 发送 `BROADCASTING` 广播使各节点本地 Caffeine 撤回集合同步刷新；`LowPrioritySmsConsumer` 在拆分批次并每次真正调用外部供应商前**二次校验任务状态**，命中取消标记则立即中断该批次、记录取消拦截流水（`status = 40`）并直接 ACK 丢弃。
- [x] **`POST /api/v1/blacklist`**（新增 — 拉黑接收人）
  - **接口作用**：将投诉/退订的手机号或邮箱加入 Redis Set 黑名单（按渠道区分，如 `notify:blacklist:SMS`），阻断后续低优营销触达。
  - **核心逻辑**：入参 `receiver`、`channelType`（默认 `SMS`），执行 Redis `SADD`。
- [x] **`DELETE /api/v1/blacklist`**（新增 — 解封接收人）
  - **接口作用**：客服处理用户误退订，将指定手机号或邮箱从黑名单中移除，恢复其正常接收权限。
  - **核心逻辑**：Query 参数 `receiver`、`channelType`（默认 `SMS`），执行 Redis `SREM`。
- [x] **改造 `PUT /api/v1/templates/{templateCode}`**（多级缓存同步与广播热更新）
  - **改造后新增作用**：后台修改或启停模板更新 DB 与 Redis 后，发送 `MSG_TEMPLATE_REFRESH_TOPIC` 广播消息通知所有 `notify-core` 节点秒级失效本地 Caffeine 旧模板，确保集群配置热更新一致性。

#### 3.2 核心实现细节
- [x] 引入 `spring-boot-starter-data-redis` 与 `com.github.ben-manes.caffeine:caffeine`。
- [x] **补全责任链 `BlacklistHandler` 与轻量 `SETNX` 防重**：
  - 查询 `SISMEMBER notify:blacklist:{channelType} {receiver}`；低优消息命中直接拦截并记录 `status = 40`，高优验证码配置允许跳过。
  - 对单条发送请求通过 Redis 基础 `setIfAbsent("notify:idem:" + bizId, "1", Duration.ofHours(24))` 在入队前挡住并发重复 `bizId`（避免打穿 MySQL 触发 `DuplicateKeyException`）。
- [x] **大流量人群包流式分片与撤回状态校验**：
  - 实现 `BatchTaskService`：严格使用 `BufferedReader` 逐行流式解析（严禁 `Files.readAllLines` 或全量加载列表），按 `500` 条/批构建 `BatchDispatchMessage` 投递 MQ，保证堆内存占用恒定在几 MB 内。
  - 消费者侧在调用 `ChannelRouter` 发送前二次校验 `taskId` 取消状态（本地 Caffeine 取消缓存 + Redis `EXISTS notify:task:cancel:{taskId}`），确保队列积压分片秒级停发。
- [x] **模板多级缓存与广播热更新**：
  - 搭建 `TemplateCacheService`：`Caffeine (L1, maximumSize + expireAfterWrite) -> Redis (L2, 空值防穿透 + 随机 TTL) -> MySQL (L3)`，替换 `TemplateRenderHandler` 的模板读取方式。
  - 定义广播 Topic `MSG_TEMPLATE_REFRESH_TOPIC`，`TemplateRefreshConsumer` 设置 `messageModel = MessageModel.BROADCASTING`，收到更新事件后精准 `invalidate(templateCode)`，实现多实例毫秒级热更新。

#### 3.3 验收与并发压测（必做）
- [x] **流式分片防 OOM 测试**：以 `-Xmx128m` 启动 `notify-core`，生成一份 `20 万` 行的人群包 CSV 文件调用 `POST /api/v1/tasks/batch-send`，观察控制台 GC 日志/JConsole 堆内存曲线及 MQ 投递消息数（预期全程无 `OutOfMemoryError`，堆内存保持平稳，MQ 共生成 `400` 条批消息）。
- [x] **群发任务秒级撤回测试**：发起 `10 万` 人群包群发任务，在消费到约 `30%` 时调用 `POST /api/v1/tasks/{taskId}/cancel`，统计从调用撤回接口到 `mock-vendor` 完全不再收到该任务新请求的耗时（预期在 `1` 秒内彻底停发，剩余分片直接 ACK 拦截）。
- [x] **双实例模板多级缓存热更新测试**：本地同时启动两个 `notify-core` 实例（`8080` 与 `8082` 端口），分别请求预热双方 Caffeine 缓存；调 `8080` 的 `PUT /api/v1/templates/SMS_LOGIN_OTP` 修改文案后，立刻调 `8082` 发送消息，查单确认渲染内容已毫秒级切换为新版；高频压测期间观察 MySQL `Com_select`，确认 `msg_template` 读穿透接近于零。

---

### Phase 4：V4 外部弱依赖容灾与自动切流（第 14～17 天）

> **核心策略**：将 `notify-core` 调用外部供应商的 HTTP 客户端重构为供应商级独立连接池，并用 Resilience4j 保护主通道，在外部供应商卡顿或大面积报错时自动熔断切流，保障中台整体可用性。

#### 4.1 本阶段接口清单与作用
- [x] **`GET /api/v1/monitor/circuit-breakers`**（新增 — 熔断器实时状态监控接口）
  - **接口作用**：直接读取 Resilience4j `CircuitBreakerRegistry` 暴露内部状态面板（当前状态 `CLOSED` / `OPEN` / `HALF_OPEN`、滑动窗口失败率、慢调用比例及请求统计），用于在故障演练期间每秒观测熔断跳闸与自动恢复全过程。
- [x] **改造消费侧外部调用链路**（`VendorClient` + `SmsVendorGateway`）
  - **改造后作用**：主供应商 `VENDOR_A` 调用出现异常或慢响应触发熔断后，自动无感降级调用 `mock-vendor` 的 `POST /mock/vendor-b/send` 完成送达，并在流水中记录实际生效的 `vendor_code`。

#### 4.2 核心容灾实现
- [x] 在 `notify-core/pom.xml` 引入 `org.apache.httpcomponents.client5:httpclient5`、`io.github.resilience4j:resilience4j-spring-boot3:2.2.0`、`org.springframework.boot:spring-boot-starter-aop`。
- [x] **独立 HTTP 连接池隔离**：基于 `httpclient5` 的 `PoolingHttpClientConnectionManager` 为 `VENDOR_A` 和 `VENDOR_B` 分别绑定独立的 `RestClient` 实例，各自设置严格连接超时、读取超时和最大连接数，避免慢通道打满全局连接。
- [x] **Resilience4j 熔断与切流编排**：在 `application.yml` 为 `vendorA` 实例配置滑动窗口熔断参数（如窗口大小 `20`、失败率阈值 `50%`、慢调用阈值 `1000ms`、慢调用比例 `50%`、`OPEN` 冷却 `15s`、`HALF_OPEN` 放行 `5` 个探测请求）；当捕获 `CallNotPermittedException` 或主通道调用异常时，降级切流至 `VENDOR_B`。

#### 4.3 故障演练与自愈验证（必做）
- [x] **故障切流演练**：JMeter 以 `20 QPS` 持续发送短信；期间调 `POST /mock/config` 将 `VENDOR_A` 报错率调至 `80%`（或延迟调至 `3000ms`），轮询 `GET /api/v1/monitor/circuit-breakers`、`POST /mock/config` 统计计数与 `msg_record`：
  - 验证数秒内熔断器状态从 `CLOSED` 跳变为 `OPEN`，后续流量毫秒级切换给 `VENDOR_B`（`vendor_code = VENDOR_B`），故障期间总体发送成功率维持 `99%` 以上。
- [x] **自动恢复演练**：维持 `20 QPS` 压测，等待 `15` 秒以上后调用 `/mock/config` 将 `VENDOR_A` 恢复为 `failRate=0`、`delayMs=50ms`，观察熔断器经过 `HALF_OPEN` 放行 5 次探测成功后自动切回 `CLOSED`，主通道流量无人工介入自愈回切。

##### 4.3 实测结果（2026-12-11，12 核 / 14G，MySQL 8.0.44，RocketMQ 5.1.4，JMeter 5.6.3）

> 复现脚本：[jmeter/v4_failover.jmx](jmeter/v4_failover.jmx)，完整命令与时间线见 [jmeter/README.md](jmeter/README.md)。两组演练均以 `20 QPS` 持续压测 `55s`（`T=0~8s` 基线正常、`T=8s` 注入故障、`T=26s` 恢复 `VENDOR_A` 为 `delayMs=50ms, failRate=0`）。

| 演练场景 | 样本数 | 入口 QPS / 均值 / P99 | 跳闸耗时与触发比率 | 冷却与自愈回切轨迹（实测日志） | 最终落库守恒（`msg_record`） | 总体送达成功率 |
| :--- | ---: | :---: | :--- | :--- | :--- | :---: |
| **80% 报错故障切流**（`failRate=0.80, delayMs=50`） | 1092 | `20.08` / `18.9ms` / `142ms` | **< 1s** 跳闸（`failureRate=70.0%`） | `CLOSED → OPEN` → `15.0s` 冷却 → `HALF_OPEN`（未恢复 5 探测失败 `492ms` 再回 `OPEN`）→ 恢复后次轮 `15.0s` `OPEN → HALF_OPEN → CLOSED`（`494ms` 5 次探测成功） | `status=30`：`VENDOR_A 463` + `VENDOR_B 629` = `1092`（零 `40/45`） | **100.00%** |
| **3000ms 慢响应切流**（`delayMs=3000, failRate=0`） | 1097 | `20.18` / `10.6ms` / `143ms` | 两轮 8 线程慢调用（`~7s`）推至 `slowCallRate=80.0%` 跳闸 | `CLOSED → OPEN`（`1.5s` 内经 `VENDOR_B` 排空积压 `103` 条）→ `15.0s` 冷却 → `OPEN → HALF_OPEN → CLOSED`（`166ms` 5 次快探测成功） | `status=30`：`VENDOR_A 692` + `VENDOR_B 405` = `1097`（零 `40/45`） | **100.00%** |

- **对比 V1 故障雪崩基线**：同为 `VENDOR_A` `80%` 报错，V1 同步直连导致 `79.37%` 业务失败（2381 条落 `40`）、平均耗时飙至 `3052ms`；V4 在检测窗口内即将 `14` 条首轮报错与 `5` 条未恢复半开探测全部无感切流至 `VENDOR_B`，跳闸后 `OPEN` 期对 `VENDOR_A` **零穿透**，全周期 `1092/1092`（100%）终态送达 `30`，入口平均耗时 `18.9ms`。

---

### Phase 5：V5 异步攒批落库、乱序状态机与全链路验收（第 18～21 天）

> **核心策略**：彻底解除主链路与回执回调对 MySQL 的单条同步写压；通过 RocketMQ 日志总线攒批 + JDBC 批处理提升写吞吐，并用严格单向状态机兜底免疫回执乱序和重复回调。

#### 5.1 本阶段接口清单与作用
- [x] **`POST /mock/callback/replay`**（`mock-vendor` 新增 — 回执手动重放与干扰测试接口）
  - **接口作用**：指定 `messageId` 和 `vendorMsgId` 连续向中台 `/api/v1/callback/sms` 重放 N 次回调（支持模拟 `30` 已送达与 `40` 失败或乱序重放），专用于验证高并发下重复投递与逆序回调不会破坏数据库终态。
- [x] **改造 `POST /api/v1/messages/send`（责任链入队/拦截阶段）及消费者发送结果上报**
  - **改造后作用**：取消发送链路对 `msg_record` 的同步 `INSERT` / `UPDATE`，改为发送统一状态事件 `MsgLogEvent`（状态 `10` 已受理、`20` 通道已受理、或拦截/失败 `40`）至 `MSG_LOG_TOPIC`。
- [x] **改造 `POST /api/v1/callback/sms`**
  - **改造后作用**：回调接口收到第三方回执后不再直连 MySQL，只校验并投递 `MsgLogEvent`（`30`/`40`）到 `MSG_LOG_TOPIC` 后立即回复 HTTP 200，实现高并发回调极速应答与削峰。

#### 5.2 核心批处理与防乱序状态机实现
- [x] 在 `notify-core` 的 `application.yml` 数据库 URL 增加 `rewriteBatchedStatements=true` 开启 MySQL 真批处理。
- [x] 编写 `LogArchiveConsumer` 消费 `MSG_LOG_TOPIC`：采用批量拉取/本地缓冲攒批机制（攒满 `100` 条或等待超过 `500ms` 触发一次刷盘）。
- [x] 在落库服务实现**批次内合并 + 单向状态机防乱序**：
  - 同一批次内按 `message_id` 先行聚合多个状态事件，保留最高合法状态及全部非空基础字段（`30/40` 终态优先，且两终态互不覆盖）。
  - 初始新流水执行批量 `INSERT ... ON DUPLICATE KEY UPDATE`；状态推进事件（`20/30/40`）执行 JDBC 批处理条件更新：`WHERE message_id = ? AND status NOT IN (30, 40) AND status < #{newStatus}`。
  - 若极少数情况出现 `30` 回执先于 `10` 入库事件跨批次到达（更新影响行数为 0），将该条推进事件短暂延迟重投 `MSG_LOG_TOPIC` 兜底，待 `10` 落库后完成闭环；后续延迟到达的 `20` 将被条件拦截丢弃。

#### 5.3 乱序重放、写库吞吐与综合回归（必做）
- [x] **回调乱序与连续重放专项测试**：
  1. 通过 `/mock/config` 将 `callbackDelayMs` 设为 `0ms`，同时在 `SmsChannelSender` 投递 `20 通道已受理` 事件前临时加 `500ms` 延迟，故意制造“`30 已送达` 先于 `20 通道已受理` 到达数据库”的乱序场景。
  2. 调用 `POST /mock/callback/replay` 对同一条已送达消息连续重放 `5` 次回调（夹杂状态 `40` 或 `20` 干扰），查库确认状态稳稳停留在 `30 已送达`，零状态回退与脏写。
- [x] **写库吞吐对比测试**：对比 V4 同步直写 MySQL 与 V5 MQ 攒批落库连续写入 `5 万` 条流水的落库总耗时、HikariCP 活跃连接占用及发送端吞吐量。
- [x] **全链路综合回归与成果沉淀**：混合高低优流量、中途注入 `VENDOR_A` 故障、触发群发任务撤回、敏感词拦截与修改模板热更新，跑完一轮 `5` 分钟综合压测；将全部对比数据填入第四节表格并整理写入项目 `README.md`。

##### 5.3 乱序与重放专项实测结果（2026-12-13，12 核 / 14G，MySQL 8.0.44，RocketMQ 5.1.4）

> 复现命令见 [jmeter/README.md](jmeter/README.md)（通过内置演练开关 `--notify.log-bus.vendor-accepted-event-delay-ms=500` 免改业务代码注入 `20` 上报延迟，配合 `VENDOR_A callbackDelayMs=0` 真实全链路实测；同步补充自动化全栈集成测试 `LogBusOutOfOrderAndReplayIntegrationTest`）。

| 演练场景 | 测试配置与载荷 | 实际落库与日志观测 | MySQL `msg_record` 终态与守恒 |
| :--- | :--- | :--- | :--- |
| **单条乱序（`30` 先于 `20`）** | `VENDOR_A callbackDelayMs=0` + `vendor-accepted-event-delay-ms=500` | 批 1（`20:36:09.049`）批内合并 `10+30`（`rawEvents=2, merged=1, creates=1, costMs=21`）率先写入 `30`；`500ms` 后迟到 `20` 在批 2（`20:36:09.692`）触发条件更新 `0` 行并被精准丢弃（`transitionsApplied=0/1, staleIgnored=1, redelivered=0`） | `status=30`, `VENDOR_A`, `VA_...`, `fail_reason=NULL`, `error_code=NULL`（零回退） |
| **20 条并发乱序突发** | 20 并发发送 `SMS_LOGIN_OTP`（`callbackDelayMs=0` + `20` 延迟 `500ms`） | `60` 条事件（`20×(10+30+20)`）经 4 个批次归档（`28+16+12+4=60`）：批 1 合并 20 条 `CREATE` + 首批 8 条 `30`，后续 3 批收敛剩余 12 条 `30` 并精准拦截全部 `20/20` 条迟到 `20`（`staleIgnored=8+8+4=20, redelivered=0`） | `20/20` 全部落 `status=30`（`VENDOR_A`），`missing_vmsgid=0`，`has_fail_reason=0` |
| **顺序跨批 5 次重放** | `POST /mock/callback/replay` 顺序 `statuses=[40,20,30,40,20]`, `intervalMs=600` | 5/5 回调响应 HTTP 200；5 个独立批次均命中终态锁（`transitionsApplied=0/1, staleIgnored=1, redelivered=0` × 5） | `status=30`，`update_time` 保持 `20:36:09` 未变动（零脏写） |
| **并发 5 次伪造字段重放** | `concurrent=true`, `statuses=[40,20,40,30,20]`, 伪造 `VENDOR_B / VB_SPOOF_999` + 失败文案 | 5 条并发重放在内存同批聚合为 1 条（`rawEvents=5, merged=1`），数据库层条件更新 `0` 行拦截（`staleIgnored=1, redelivered=0`） | `status=30`，原 `VENDOR_A` / `VA_...` / `fail_reason=NULL` / `update_time` 零覆盖 |
| **仅 `vendorMsgId` 5 次跨批重放** | 省略 `messageId`，仅传 `vendorMsgId`，`statuses=[40,20,30,40,20]`, `intervalMs=600` | 5/5 经 `WHERE vendor_msg_id = ?` 条件更新未命中并查库判终态丢弃（`staleIgnored=5, redelivered=0`） | `status=30`，`update_time` 零变动；全周期 `MSG_LOG_TOPIC` 消费 `78/78`（`Diff=0`），双服务零 `ERROR`/`[ALERT]` |

##### 5.3 写库吞吐对比实测（V4 同步直写 vs V5 MQ 攒批，5 万条全链路，2026-12-13）

> 同机同口径：`200` 并发 × `250` 轮 = 精确 `50,000` 条 `SMS_LOGIN_OTP`，HikariCP 池上限 `30`，`mock-vendor` 关闭自身幂等写库（`--mock.idempotency.enabled=false, delayMs=0, callbackDelayMs=0`）避免与中台争抢 MySQL，唯一变量为 `notify.log-bus.enabled=false`（V4）vs `true`（V5）；通过 JMX 每 `200ms` 采样 HikariCP 实时连接池指标。

| 指标 | V4 同步直写（`log-bus=false`） | V5 MQ 攒批落库（`log-bus=true`） | 对比收益 |
| :--- | :---: | :---: | :--- |
| **发送端吞吐量 (QPS)** | `1,784.95` | **`2,625.22`** | **`+47.1%`**（入口零 DB 写） |
| **发送端平均 / P50 / P99 耗时** | `106.6ms` / `69ms` / `204ms` | **`71.8ms` / `50ms` / `166ms`** | 平均 **`-32.7%`**，P99 **`-18.6%`** |
| **5 万条全量建单落库耗时** | `30.29s` | **`20.99s`** | 缩短 **`30.7%`**（发送结束 <1s 即全量落盘） |
| **5 万条终态收敛总耗时** | `94.94s`（超 60s 模板 TTL 致 15,561 条过期落 `40`） | **`47.07s`** | 总耗时 **`-50.4%`（2.02x）**，**`50,000/50,000` (100%) 送达 `30`** |
| **HikariCP 活跃连接峰值（池 30）** | **`30 / 30`**（发送期均值 `24.58` / 全程均值 `16.52`） | **`1 / 30`**（发送期均值 `0.71` / 全程均值 `0.80`） | 峰值连接占用 **`-96.7%`（30 → 1）** |
| **HikariCP 等待连接线程峰值** | **`178` 线程排队**（125/154 采样点堵塞） | **`0` 线程排队** | 彻底消除连接池竞争 |
| **MySQL `Threads_running` 峰值** | `32` | **`3`** | DB 并发执行压力 **`-90.6%`** |
| **MySQL `Com_insert` / `Com_commit`** | `50,000` / `50,000` | **`582` / `1,500`** | `INSERT` **`-98.8%`（85.9x）**，`COMMIT` **`-97.0%`（33.3x）** |
| **MySQL `Com_select` / `Questions`** | `204,101` / `523,381` | **`7,108` / `94,072`** | `SELECT` **`-96.5%`**，总 SQL **`-82.0%`** |
| **`LogArchiveConsumer` 归档核对** | — | `1,503` 批（全 `SIZE` 触发）/ `150,300` 事件（含 100 预热） | `0` 毒消息、`0` 刷盘失败、`0` `ERROR`/`[ALERT]` |

##### 5.3 五分钟全链路综合回归实测（2026-12-13）

> 复现脚本：[jmeter/v5_comprehensive.jmx](jmeter/v5_comprehensive.jmx)（`300s` 持续 4 并发线程组混合流量 + 动态编排注入故障/撤回/热更新/重放），完整命令见 [jmeter/README.md](jmeter/README.md)。

- **混合入口流量（`300s`）**：总样本 `22,480` 条，**`0` 错误（`0.00%`）**，总吞吐 `75.08 QPS`，平均耗时 **`2.20ms`**，`P95 = 3.00ms`，`P99 = 4.00ms`：
  - 高优短信 `SMS_LOGIN_OTP`：`5,996` 条（`20.03 QPS`，均值 `2.25ms`，`P99 = 10.00ms`）
  - 低优短信 `SMS_MARKETING_LOW`：`11,985` 条（`40.03 QPS`，均值 `2.24ms`，`P99 = 9.14ms`）
  - 邮件渠道 `EMAIL_NOTICE_LOW`：`2,998` 条（`10.02 QPS`，均值 `2.26ms`，`P99 = 15.01ms`）
  - 风控拦截（DFA 敏感词 `4007` + 超长计费 `4010` + 黑名单 `4006`）：`1,501` 条（`5.01 QPS`，均值 `1.52ms`，`P99 = 6.00ms`），**100% 精准拦截且 `msg_record` 落库 `0` 行**；高优黑名单放行探针正常送达 `30`。
- **动态演练事件全闭环**：
  1. **主通道故障切流与自愈（`T=75s → T=121s`）**：注入 `VENDOR_A 80%` 报错后 **`<1s`** 跳闸 `OPEN` 切流 `VENDOR_B`；`T=110s` 恢复后冷却窗到期 `69ms` 完成 `HALF_OPEN → CLOSED` 自愈。常规短信 `17,983/17,983`（`VENDOR_A 15,260 + VENDOR_B 2,723`）及邮件 `2,998/2,998` **100.00% 终态送达 `30`**。
  2. **2 万人群包流式分片与秒级撤回（`T=150s → T=155s`）**：`280ms` 流式切分投递 `40` 批；`17ms` 撤回响应（`5ms` 广播刷新 Caffeine），最终 `627` 条送达 `30` + `19,373` 条拦截落 `40 (群发任务已撤回)` = **`20,000` 精确守恒**（止损率 `96.87%`），期间高优短信零队头阻塞。
  3. **在线模板热更新（`T=210s`）**：`PUT /api/v1/templates/SMS_LOGIN_OTP` 修改文案，`2ms` 广播失效 Caffeine，MySQL 实测 `v1_initial`（`4,156` 条，`21:21:54~21:25:21`）→ `v2_hot_refreshed`（`1,842` 条，`21:25:21~21:26:53`）无缝切换。
  4. **高压下 5 次并发伪造回执重放（`T=250s`）**：伪造 `VENDOR_B / VB_FAKE_REG` 重放 `[40,20,30,40,20]`，终态稳守 `30` 且零脏写。
- **稳定性与守恒核对**：全程 HikariCP 活跃连接峰值 **`1/30`**（均值 `0.03`，`awaiting=0`）；`LogArchiveConsumer` 归档 `81,228` 事件 / `817` 批（`0` 失败）；全部 4 个 MQ 消费组 `Diff=0`；`notify-core` 5 分钟全程 **`0 ERROR / 0 [ALERT]`**。

---

## 四、本地压测基线与优化对比记录表

> 完成各阶段压测后，将相同机器与环境口径下的实测数据填入下表并留存 JMeter 报告截图，直接用于简历描述和面试回答：

| 版本阶段 | 核心实现方案 | 压测场景与并发数 | 样本总数 | 吞吐量 (QPS) | 平均耗时 (ms) | P99 耗时 (ms) | 异常率 / 核心验证结果 |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **V1 基线版（慢通道）** | 同步直连 `VENDOR_A`（延迟 `500ms`）+ 直写 DB | `/send` 200 并发 | 16445 | 365.9 | 543 | 750 | 0% 报错；并发 500/1000 时 QPS 仍锁死 ~378，平均耗时劣化至 1302ms / 2531ms（Tomcat 200 线程占满）；连接池 10 → 50 无改善（356→362 QPS），反证瓶颈不在 DB |
| **V1 基线版（外部故障）** | 同步直连 `VENDOR_A`（80% 报错 / `3000ms`） | `/send` 200 并发 | 3000 | 64.3 | 3052 | 3236 | 业务错误率 79.37%（2381 条落库 `status=40`），故障 1:1 雪崩至上游 |
| **V1 基线版（并发重放）** | 无缓存防重，直接写 MySQL 唯一索引 | 同 `bizId` 50 并发 | 50 | — | 49 | 134 | 1 条入库成功 / 49 条 `DuplicateKeyException`（`uk_biz_id` 冲突后转 `4005`） |
| **V2 隔离版（异步削峰）** | 责任链 + DFA 校验 + RocketMQ 分级入队（`VENDOR_A` 仍 `500ms`） | `/send` 200 并发 | 58416 | 1310.8 | 151 | 439 | 入口耗时 543ms → 34ms（50 并发真实值）；调大 Hikari 至 50 后 3882 QPS / 50ms |
| **V2 隔离版（抗积压）** | 高/低优 Topic + 独立消费组（8 线程 / 4 线程） | 低优 7 万积压 + 高优逐条 10 条 | 10 | — | 1000 | — | 高优全部 30 已送达，端到端 P50=1.0s（含 0.5s 供应商延迟），零队头阻塞 |
| **V3 流式与缓存版** | `BufferedReader` 分片投递 + 秒级撤回 + Caffeine 广播热更新 + Redis `SETNX` 防重 | `-Xmx128m` 20 万人群包 / 10 万双实例撤回 / 双实例热更新 / 同 `bizId` 50 并发 | 200000 / 100000 / 1000 / 50 | — | 57.2 / 79.5 | — | 20 万流式零 OOM（400 批）；10 万双实例撤回 **57.2ms** 停发（30024 送达 + 69976 撤回守恒）；双实例模板热更新 **79.5ms** 生效（广播 ~15ms）、1000 并发 `msg_template` 读穿透 **0 次**（200 空模板拦截 99%）；同 `bizId` 50 并发 **1 成功 / 49 拦截于 Redis `SETNX`、零 MySQL 冲突** |
| **V4 容灾切流版** | `httpclient5` 独立连接池 + Resilience4j 主备切流 | 20 QPS 持续 55s 下注入 `VENDOR_A` 80% 报错 / 3000ms 慢响应并自愈 | 1092 / 1097 | 20.08 / 20.18 | 18.9 / 10.6 | 142 / 143 | 80% 报错 **<1s** 跳闸 `OPEN`、3000ms 慢调用 `slowRate=80%` 跳闸 `OPEN`；`OPEN` 期对 `VENDOR_A` 零穿透、15s 冷却后 5 次 `HALF_OPEN` 探测自动回切 `CLOSED`；两组总体送达成功率均 **100.00%**（`VENDOR_A 463+VENDOR_B 629` / `VENDOR_A 692+VENDOR_B 405`，零 `40/45`） |
| **V5 攒批落库版（5 万对比 & 综合回归）** | `MSG_LOG_TOPIC` 攒批（100 条/500ms）+ `rewriteBatchedStatements=true` + 单向状态机 | 连续写入 5 万条全链路（200 并发对比 V4 直写） / 5 分钟混合综合压测（75 QPS + 故障/撤回/热更新/重放） | 50000 / 22480 | 2625.2 / 75.1 | 71.8 / 2.2 | 166 / 4 | **vs V4 同步直写**：发送端 QPS `1785 → 2625`（**+47.1%**），5 万终态落库耗时 `94.9s → 47.1s`（**2.02x**，V4 超 60s TTL 致 15,561 过期而 V5 **100% 送达**），HikariCP 活跃连接峰值 **`30 → 1`（-96.7%，等待线程 178 → 0）**，`Com_insert` `50000 → 582`（**-98.8%**），`Com_commit` `50000 → 1500`（**-97.0%**）；乱序 `30` 先于 `20` 及 3×5 次重放零回退零脏写；5 分钟全链路综合压测 `0%` 报错、`0` 告警 |

---

## 五、面试通关自检题库（达到可面试水平标准）

> 在项目收尾前，对着自己写的源码把下面 **10 个连环深挖问题** 脱稿讲通（重点讲清“为什么这样设计”和“极端故障怎么兜底”）：

1. **为什么按“渠道 + 优先级”拆 RocketMQ Topic 和独立线程池，而不是共用一个队列或仅靠线程优先级？**
   - 讲清队头阻塞原理：低优群发任务（如 5 万条营销短信）会把共享队列和线程池全部塞满，触发拒绝或长期排队，导致登录验证码迟迟不被消费；物理双隔离（独立 Topic + 独立 ConsumerGroup + 独立 `ThreadPoolExecutor`）才能保证高优链路毫秒级调度。
2. **大流量人群包如果直接读进 `List` 再逐条发 MQ 会有什么问题？你们的流式分片方案怎么做到防 OOM 且不压垮 Broker？**
   - 对比 `Files.readAllLines` 一次性加载百万行导致 JVM Heap OOM，以及发 100 万条碎消息压垮 RocketMQ Broker 与磁盘刷盘的问题；讲清 `BufferedReader` 流式读取 + 每 `500` 条封装为一个批消息投递的内存常数级控制与吞吐平衡。
3. **消息已经发进 RocketMQ 队列后无法精准从 Broker 删除，怎么做到群发任务“秒级撤回”？**
   - 讲清“生产端终止读取 + Redis 任务撤回标志 + `BROADCASTING` 广播刷新本地缓存 + 消费端发送前二次校验”的止损闭环，同时解释撤回前已经发出的在途消息和队列中尚未消费分片的最终状态处理。
4. **敏感词过滤为什么用 DFA（确定有限状态自动机 / 前缀树）而不用正则循环或数据库 `LIKE`？短信拆分计费条数是怎么预估的？**
   - 对比 `K` 个敏感词下正则/字符串 `contains` 的 $O(K \times N)$ 复杂度与 DFA 前缀树单次扫描 $O(N)$ 的性能差异（不受词库规模线性膨胀影响）；说明占位符未替换拦截与 `<=70` 字 / 超 70 字按 `67` 字拆分预估对防止故障文案和短信资损的作用。
5. **模板既然已经放进 Redis 了，为什么还要多加一层 Caffeine 本地缓存？多节点部署修改模板怎么保证一致性？**
   - 对比纳秒级 JVM 内存访问与 Redis 网络 RTT；解释“后台修改更新 DB 与 Redis 后，通过 RocketMQ `BROADCASTING` 广播模式通知所有节点刷新本地 Caffeine 缓存”，结合 TTL 兜底实现多实例毫秒级热更新与最终一致性。
6. **外部渠道调用为什么要给不同供应商配独立的 `httpclient5` 连接池？Resilience4j 的三种状态是怎么流转的？**
   - 如果共用一个连接池，单家慢供应商（如 3 秒才超时）会占满全部连接导致健康备通道也发不出去；完整讲清 `CLOSED → OPEN → HALF_OPEN → CLOSED` 的触发阈值、快速失败降级切流及半开探测自愈过程。
7. **RocketMQ 异步发消息或回调乱序时，如果“30 已送达”比“20 通道已受理”更早到达数据库怎么处理？**
   - 讲清严格递增的单向状态机（`10 < 20 < 30/40`）、批内内存合并、条件 SQL `WHERE status NOT IN (30, 40) AND status < #{newStatus}` 防回退，以及两终态（`30` 与 `40`）互不覆盖和 `30` 早于 `10` 跨批到达时的重投兜底。
8. **V5 为什么开启 `rewriteBatchedStatements=true`？攒批消费如果消费者宕机了消息会丢吗？**
   - 说明 MySQL JDBC 默认批处理仍是一条条发网络包，开启后才会合并为多值批量 SQL（大幅降低 RTT）；说明只有批次成功落盘事务提交后才向 RocketMQ 返回 ACK，宕机未 ACK 的批次会被重新拉取，配合幂等/单向状态机实现不丢不乱。
9. **你们的责任链模式和策略模式分别解耦了什么变化点？如果明天新增一个企微 Webhook 渠道要改哪些代码？**
   - 责任链解耦“发送前横切风控规则”（参数、模板、DFA 敏感词与计费、黑名单、入队，可独立插拔调整顺序）；策略模式解耦“具体渠道发送协议”，新增渠道只需新增一个 `ChannelSender` 实现类与对应 Topic/Consumer，主流程与现有短信逻辑零改动。
10. **压测过程中遇到了什么实际性能瓶颈或 Bug？你是怎么定位并解决的？**
    - 提前留存 1～2 个真实排障记录（例如：V1 线程池打满超时、JDBC 未加 `rewriteBatchedStatements` 导致批处理提速不明显、大文件解析内存波动优化等）。

---

## 六、日常开发防踩坑与 Git 纪律

1. **小步提交，禁止攒大补丁**：每完成一个阶段内的独立能力（如 V1 同步链路、V2 责任链/隔离/DFA、V3 流式分片撤回/多级缓存、V4 熔断切流、V5 攒批落库），本地验证通过后立刻 `git commit`（格式：`feat:` / `fix:` / `test:` / `docs:`）。
2. **先 Postman/单测通链路，再开 JMeter**：功能逻辑和控制台 SQL 未核对正确前不要盲目并发压测；每次改动养成盯控制台日志与 `msg_record` 表状态变化的习惯。
3. **留存每阶段压测证据**：每跑完一个阶段就将真实数据填入第四节表格并保留 JMeter 结果截图，避免最后做完 V5 却丢失 V1 崩溃对照组数据。
