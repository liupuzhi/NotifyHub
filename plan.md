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

##### 1.2 实测结果（2026-12-03，本机 12 核 / 14G，MySQL 8.0.44，JMeter 5.6.3）

**① 单线程闭环验证（`curl`）**

| 观测点 | 结果 |
| :--- | :--- |
| `POST /api/v1/messages/send` 返回 | `code=0`，`messageId=MSG_3cb6873d...`，`status=20` |
| `t≈0.6s`（`VENDOR_A` 延迟 2s 未返回） | `msg_record.status = 10`（已受理） |
| `t≈2.6s`（供应商受理完成） | `status = 20`，`vendor_code=VENDOR_A`，`vendor_msg_id=VA_7f1d1cf9...` |
| `t≈4.1s`（异步回执 1s 后到达） | `status = 30`（已送达） |

结论：`10 → 20 → 30` 全链路状态机与异步回执闭环验证通过，渲染文案 `您的登录验证码是 112233，5分钟内有效。` 正确。

**② JMeter 三组基线（脚本 `jmeter/v1_baseline.jmx`，均由 `-J` 动态参数驱动）**

| 场景 | 供应商配置 | 并发 / 时长 | 样本数 | 吞吐量 (QPS) | 平均耗时 | P99 | 业务错误率 |
| :--- | :--- | :--- | ---: | ---: | ---: | ---: | ---: |
| 慢通道阻塞 | `delayMs=500` `failRate=0` | 200 并发 / 45s | 16445 | 365.9 | 543ms | 750ms | 0% |
| 慢通道阻塞（加压对照） | `delayMs=500` `failRate=0` | 500 并发 / 45s | 17288 | 378.0 | 1302ms | 1794ms | 0% |
| 慢通道阻塞（加压对照） | `delayMs=500` `failRate=0` | 1000 并发 / 45s | 17996 | 383.7 | 2531ms | 2725ms | 0% |
| 故障雪崩 | `delayMs=3000` `failRate=0.8` | 200 并发 / 45s | 3000 | 64.3 | 3052ms | 3236ms | 79.37% |
| 并发重放 | `delayMs=100` `failRate=0` | 同 `bizId` 50 并发单轮 | 50 | — | 49ms | 134ms | 1 成功 / 49 冲突 |

**关键结论（V2 优化靶子）**

1. **外部慢通道直接锁死中台吞吐**：`delayMs=500` 时 QPS 恒定在 ~366-384，无论并发拉到 200/500/1000 都不再上涨；平均耗时按 `500ms × 并发 / 200 线程` 线性劣化（543ms → 1302ms → 2531ms），即 Tomcat 默认 200 线程被同步 HTTP 调用全部占满，后续请求纯排队等待，正是 V2 异步化要解决的核心问题。
2. **外部故障 1:1 传导为业务失败**：`failRate=0.8` 时业务错误率 79.37%（2381/3000），`msg_record` 中 2381 条落库 `status=40`、619 条 `status=30`，证明 V1 无任何隔离与降级能力，供应商故障直接雪崩至上游业务方。
3. **无防重导致重放全部打穿 MySQL**：同 `bizId` 50 并发单轮，仅 1 条入库成功（`uk_biz_id` 唯一索引兜底），其余 49 条全部抛 `DuplicateKeyException`（日志 `触发数据库唯一索引冲突(重复bizId)` 精确 +49）。另外用 50 线程持续循环 10s 加压对照，共发出 16425 次请求，其中 16424 次 INSERT 被唯一索引拒绝——注意这里统计的是**被拒绝的 INSERT 次数**，每个请求实际至少产生 1 次 `SELECT msg_template` + 1 次 `INSERT msg_record` 两条 SQL，且重复请求在 `insertInitialRecord` 处即抛出、不会继续调用供应商。说明 V1 把并发防重完全交给数据库唯一索引，高并发重放会持续空耗 DB 往返，V3 需用 Redis `SETNX` 前置拦截。
4. **产物留存**：原始明细 `jmeter/results_v1_*.jtl`，HTML 报告 `jmeter/report_v1_*/index.html`（慢通道 200/500/1000、故障雪崩、并发重放 5 份）。

---

### Phase 2：V2 架构重构、高低优物理隔离与内容风控（第 4～8 天）

> **核心策略**：引入 RocketMQ，将同步发送解耦为“前置责任链校验入队 + 隔离异步投递”；用责任链与策略模式解耦横切风控和渠道协议；落地 **DFA 敏感词拦截 + 模板占位符强校验 + 短信拆分计费条数预估**，在消息出队前彻底拦截故障文案与预算资损。

#### 2.1 本阶段接口变化与作用
- **本阶段不新增外部接口**，仅对已有 **`POST /api/v1/messages/send`** 进行异步架构与风控重构：
  - **改造后接口作用**：从“同步阻塞等待第三方 HTTP 返回”转变为“责任链前置校验（含敏感词、占位符与计费条数拦截）+ 写入初始记录 + 按优先级投递 RocketMQ 后立刻返回 `messageId`”，使上游响应脱离外部通道耗时影响，同时支持 `SMS` 和 `EMAIL`（日志模拟）双渠道扩展。

#### 2.2 核心重构与中间件落地
- [x] 在 `notify-core/pom.xml` 引入 `org.apache.rocketmq:rocketmq-spring-boot-starter:2.3.1`，并在 `application.yml` 配置 NameServer（本地可用 `podman` 或二进制包启动 RocketMQ 单机版）。

  **RocketMQ 本地启动（podman，已验证）**

  环境已存在 `rocketmq-net` 网络与 `apache/rocketmq:5.1.4` 镜像，直接复用现成容器：

  ```bash
  podman start rocketmq-namesrv rocketmq-broker
  podman ps --format '{{.Names}} | {{.Status}} | {{.Ports}}'
  # 校验 clusterList 能看到 broker-a（Addr 为 127.0.0.1:10911，已映射到宿主机）
  podman exec rocketmq-broker sh mqadmin clusterList -n rocketmq-namesrv:9876
  ```

  首次从零创建时可参考（broker 需固定在 `rocketmq-net` 内并通过容器名找 NameServer）：

  ```bash
  podman network create rocketmq-net
  podman run -d --name rocketmq-namesrv --network rocketmq-net -p 9876:9876 \
    apache/rocketmq:5.1.4 sh mqnamesrv
  podman run -d --name rocketmq-broker --network rocketmq-net \
    -p 10909:10909 -p 10911:10911 -p 10912:10912 \
    apache/rocketmq:5.1.4 sh mqbroker -n rocketmq-namesrv:9876 \
    -c /home/rocketmq/rocketmq-5.1.4/conf/broker.conf
  ```

  `notify-core` 配置（`application.yml`）：

  ```yaml
  rocketmq:
    name-server: 127.0.0.1:9876
    producer:
      group: notify-core-producer
      send-message-timeout: 3000
  ```

  **验证结果（2026-12-03）**
  - 依赖树：`rocketmq-spring-boot-starter:2.3.1` → `rocketmq-spring-boot:2.3.1` → `rocketmq-client:5.3.0`，已打入 fat jar。
  - 连通性：临时探针测试 `syncSend` 返回 `SEND_OK`，broker `topicStatus` 显示消息 offset 已推进（探针 topic 与测试代码验证后已删除）。
  - 启动验证：`a producer (notify-core-producer) init on namesrv 127.0.0.1:9876`，启动耗时 2.9s，零 ERROR。
  - 回归：`notify-core` 全量 37 个测试通过。
  - 已知告警（可忽略）：`BeanPostProcessorChecker` 提示 starter 的 `ListenerContainerConfiguration` 等 bean 不参与自动代理，属 starter 2.3.1 与 Spring Boot 3.4.x 组合的常规告警，不影响 producer 使用；`rocketmq-logback-classic` 与 Spring Boot 自带 logback 并存但未产生冲突。
- [x] 在 `ErrorCode` 补充 `SENSITIVE_WORD_INTERCEPTED`、`SMS_BILLING_LIMIT_EXCEEDED`（并清理不再使用的 `FREQ_LIMIT_EXCEEDED` 枚举）。
- [x] **责任链模式重构发送链路**（`chain/` 包，按序执行 5 个节点）：
  1. `ParamCheckHandler`：基础非空与接收人格式校验。
  2. `TemplateRenderHandler`：校验模板存在与启用状态，复用/强化 `TemplateRenderer`（占位符参数强校验 + 渲染后二次检查不允许残留未替换 `${...}`）。
  3. `SensitiveWordAndBillingHandler`（**DFA 敏感词 + 计费预估护栏**）：
     - **DFA 敏感词过滤**：启动时加载敏感词库构建前缀树（Trie），对渲染正文做 $O(N)$ 扫描，命中敏感词则直接拦截（记录 `status = 40`，`fail_reason = "触发敏感词拦截: xxx"`）。
     - **短信拆分计费预估**：按运营商标准计算预计计费条数（单条长度 `<= 70` 字符计 1 条，长短信按 `67` 字符/条向上取整；纯 ASCII 可按 `140`/`134` 或统一保守按 `70`/`67` 口径），超过配置上限（如 `maxSmsSegments = 3`）即触发资损拦截。
  4. `BlacklistHandler`：V2 先留空壳直接放行（V3 接入 Redis Set）。
  5. `MqDispatchHandler`：写入 `msg_record`（`status = 10`），按优先级路由投递到 RocketMQ，随后立刻向上游返回。

  **实现结构**

  | 类 | 职责 |
  | :--- | :--- |
  | `chain/SendHandler` | 抽象节点，`next()` 链式装配 + `proceed()` 调用后继 |
  | `chain/SendContext` | 链路上下文，携带 `bizId`/`receiver`/模板/渲染文案/计费条数/`messageId` |
  | `chain/SendChainConfig` | 装配 `ParamCheck → TemplateRender → SensitiveWordAndBilling → Blacklist → MqDispatch` |
  | `risk/SensitiveWordFilter` | 前缀树 DFA，`@PostConstruct` 加载 `classpath:sensitive-words.txt`，`firstHit()` 返回最左侧命中词 |
  | `risk/SmsBillingCalculator` | `<=70` 计 1 条，超出按 `67`/条向上取整，`max-segments` 可配置 |
  | `mq/MqTopics`、`mq/MessageDispatchTask` | 主题常量与投递任务体 |
  | `service/MessageService` | 只负责驱动责任链并返回 `messageId`，不再直连供应商 |

  **验证结果（2026-12-03，真实 RocketMQ + MySQL）**

  | 请求 | 响应 |
  | :--- | :--- |
  | 高优短信（`SMS_LOGIN_OTP`，priority=1） | `code=0`，`status=10`，落入 `MSG_SMS_HIGH_TOPIC` |
  | 低优短信（priority=2） | `code=0`，`status=10`，落入 `MSG_SMS_LOW_TOPIC` |
  | 邮件模板（`EMAIL`） | `code=0`，`status=10`，落入 `MSG_EMAIL_TOPIC` |
  | 正文含「赌博」 | `code=4007`，`触发敏感词拦截: 赌博` |
  | 300 字正文 | `code=4010`，`短信预计计费条数 5 超出上限 3` |
  | 手机号 `12345` | `code=4001`，`手机号格式不正确: 12345` |

  `mqadmin topicStatus` 确认三个 Topic 的队列 offset 均已推进；`msg_record` 落库行 `status=10` 且 `vendor_code` 为空，证明发送入口已完全脱离同步供应商调用。全量测试 50 个通过（新增 DFA 6 个、计费 4 个、责任链拦截 4 个用例）。
- [x] **策略模式 + RocketMQ 双维度物理隔离与自定义线程池**：
  - 拆分 `MSG_SMS_HIGH_TOPIC`（高优实时短信）、`MSG_SMS_LOW_TOPIC`（低优营销短信）、`MSG_EMAIL_TOPIC`（邮件）。
  - ~~在 `ThreadPoolConfig` 为高优与低优消费者组分别创建独立的 `ThreadPoolExecutor`~~ **（已废弃，见下方「设计修正」）**
  - 编写 `HighPrioritySmsConsumer`、`LowPrioritySmsConsumer`、`EmailConsumer`，消费后通过策略路由器 `ChannelRouter` 找到对应策略实现（`SmsChannelSender` 调 `VENDOR_A`，`EmailChannelSender` 先打日志模拟）完成发送并更新 `msg_record`（`status = 20` 或 `40`），新增渠道无需改动主链路代码。

  **实现结构**

  | 类 | 职责 |
  | :--- | :--- |
  | `channel/ChannelSender` | 渠道策略接口：`channelType()` + `send()` 返回 `ChannelSendResult` |
  | `channel/SmsChannelSender` | 调 `VENDOR_A`，返回 `VENDOR_A` + 外部流水号 |
  | `channel/EmailChannelSender` | 日志模拟外发，返回 `EMAIL_MOCK` + 生成流水号 |
  | `channel/ChannelRouter` | 启动时收齐所有策略进 Map，按 `channelType` 路由；重复注册启动即失败 |
  | `mq/MessageDispatchExecutor` | 同步外发成功后回写 `20`；失败则抛异常交由 MQ 重投 |
  | `mq/consumer/*Consumer` | 三个 `@RocketMQMessageListener`，同步执行外发，重投耗尽落库 `40` |

  **消费端隔离参数（替代原计划的自定义线程池）**

  | 消费者 | Topic | `consumeThreadNumber` / `Max` | `maxReconsumeTimes` | `delayLevelWhenNextConsume` |
  | :--- | :--- | :---: | :---: | :---: |
  | `HighPrioritySmsConsumer` | `MSG_SMS_HIGH_TOPIC` | 8 / 32 | 3 | 1（`1s`） |
  | `LowPrioritySmsConsumer` | `MSG_SMS_LOW_TOPIC` | 4 / 16 | 3 | 0（broker 自动 `10s`/`30s`） |
  | `EmailConsumer` | `MSG_EMAIL_TOPIC` | 2 / 8 | 3 | 0（broker 自动 `10s`/`30s`） |

  ##### 设计决策：高优重投间隔收紧到 1s（2026-12-08）

  **问题**：默认不设 `delayLevelWhenNextConsume`（值为 `0`）时，broker 的 `AbstractSendMessageProcessor.consumerSendMsgBack` 会按 `delayLevel = 3 + reconsumeTimes` 计算重投延迟。本地 broker 的 `messageDelayLevel = 1s 5s 10s 30s ...`，因此两次重投间隔分别为 **10s、30s**，一条持续失败的验证码要 40 秒以上才落 `40`。而验证码 5 分钟有效、用户看不到短信会直接点「重新发送」，40 秒的静默重试基本没有价值。

  **方案**：`HighPrioritySmsConsumer` 的注解设 `delayLevelWhenNextConsume = 1`，重投等待固定为延迟级别 1。

  **延迟级别索引基准（易错点）**：`ScheduleMessageService.parseDelayLevel()` 中 `int level = i + 1`，级别从 **1** 开始计数，所以级别 1 = 第一档 `1s`、级别 2 = `5s`。若误配为 `0`，会退回 broker 的 `3 + reconsumeTimes` 自动计算（即本次要消除的行为），而不是「0 秒」。

  **生效范围与代价**：
  - 注解值是**固定值**，无法按消息内容（如仅针对 `SMS_LOGIN_OTP`）动态设置，因此整个 `MSG_SMS_HIGH_TOPIC` 的消息都变快，包括交易通知。对交易通知而言快速重投同样是正向效果，可接受。
  - 覆盖 `VENDOR_REJECTED` / `VENDOR_UNREACHABLE` 两类可重投失败；`VENDOR_TIMEOUT` 本就落 `45` 并 ACK，不进入重投链路，不受影响。
  - `LowPrioritySmsConsumer` / `EmailConsumer` 保持 `0`。低优群发重投过快只会加剧 broker 压力，且无时效性诉求。

  **未做的事（若后续要按业务类型区分）**：`msg_template` 目前只有 `priority`，验证码与交易通知都落在 `priority = 1`，缺少「业务类型」语义。要做到只对验证码调整策略，需要给模板加 `biz_type` 字段并透传到 `MessageDispatchTask`；且注解方式无法承载动态值，需改用 `RocketMQPushConsumerLifecycleListener` 在 `prepareStart()` 里覆盖默认 `MessageListenerConcurrently`，按 `reconsumeTimes` 自行设置 `context.setDelayLevelWhenNextConsume()`。

  ##### 设计修正：异步线程池 → 同步消费（2026-12-05）

  **第一版实现（已废弃）**：`onMessage()` 里 `executor.execute(() -> sendAndUpdate(task))` 后立即返回，由 `ThreadPoolConfig` 的三个 `ThreadPoolExecutor` 承载真实外发。

  **暴露的缺陷**：`onMessage()` 返回时 RocketMQ 即认为消费成功并 ACK，但供应商 HTTP 调用尚未完成。服务在「已 ACK」与「已回写」之间崩溃时，消息不会重投，`msg_record` 永久停在 `status=10`，用户收不到短信也无任何补偿 —— 「至少一次」语义退化为「最多一次」。

  另外该线程池**并未提升吞吐**：8 个消费线程 × 500ms 延迟 ≈ 16 QPS，加池前后完全一致，它只是把积压位置从 broker 挪到了 JVM 队列。

  **修正方案**：删除 `ThreadPoolConfig`，`onMessage()` 同步执行 `sendAndUpdate()`：
  - 成功 → 回写 `20` → 方法正常返回 → ACK；
  - 失败 → 抛异常 → RocketMQ 重投（`maxReconsumeTimes=3`，即 `reconsumeTimes` 取 `0/1/2`）；
  - `reconsumeTimes >= 2` 即最后一次投递，落库 `40` 并正常返回以 ACK 终止重投（否则重试耗尽后仍抛异常，状态会卡在 `10`）。
  - 隔离改由 `consumeThreadNumber` / `consumeThreadMax` 承担：三个消费组各自独立线程池，低优积压仍无法挤占高优。

  **代价**：消费线程被外部 HTTP 阻塞，吞吐上限由「消费线程数 ÷ 供应商延迟」决定（当前 8 / 0.5s ≈ 16 QPS）。这是可接受的取舍 —— 正确性优先于吞吐，且吞吐与第一版持平。

  **验证结果（2026-12-05，真实 RocketMQ + MySQL + mock-vendor）**

  | 场景 | 结果 |
  | :--- | :--- |
  | 正常发送高优短信 | `10` → `20`（`vendor_code=VENDOR_A`、`vendor_msg_id=VA_...`）→ 回执后 `30` |
  | 同步执行验证 | 「消费」与「发送成功」两条日志线程名均为 `sms-high-group_N`（同一线程），证明已无中间线程池 |
  | `VENDOR_A` 持续故障 | 重试梯度 `reconsumeTimes=0/1`（`exhausted=false`）→ `2`（`exhausted=true`）→ 落库 `40`，`fail_reason=VENDOR_A返回异常状态: 500` |
  | 故障恢复 | `failRate=0.0` 后新消息 `10` → `20` 正常 |
  | 邮件渠道 | `10` → `20`，`vendor_code=EMAIL_MOCK`、`vendor_msg_id=EM_...` |

  全量测试 59 个通过（`ChannelRouterTest` 4 个、`MessageDispatchExecutorTest` 5 个）。

  **测试环境隔离**：消费者会真实拉取 MQ 消息，因此新增 `notify.mq.consumers-enabled` 开关（默认 `true`）与 `src/test/resources/application-test.yml`（置 `false`），所有 `@SpringBootTest` 挂 `@ActiveProfiles("test")`，避免测试期间后台消费干扰断言。

#### 2.3 验收与 JMeter 隔离压测（必做）
- [x] **同步响应对比压测**：保持 `VENDOR_A` 延迟为 `500ms`，使用同一份 `200` 并发压测脚本打向 `/api/v1/messages/send`，对比 V1 记录 QPS 提升倍数与 P99 耗时（预期平均耗时从 `500ms+` 降至 `10ms` 以内）。
- [x] **物理隔离抗积压测试**：通过 JMeter 先往低优模板连续发送 `5 万` 条消息制造 `MSG_SMS_LOW_TOPIC` 严重积压；在低优线程池全力消费积压期间，持续发送 `100` 条高优验证码请求，通过日志记录端到端耗时（预期高优验证码仍在百毫秒级送达，零队头阻塞）。
- [x] **DFA 敏感词与计费护栏测试**：分别构造命中敏感词的文本、包含未替换占位符的模板、以及渲染后超过 `210` 字（拆分成 4 条短信）的超长参数请求，验证入队前均被精准拦截且落库 `status = 40` 和明确 `fail_reason`，记录单条 DFA 校验平均耗时（微秒级）。

##### 2.3 实测结果（2026-12-05，本机 12 核 / 14G，MySQL 8.0.44，JMeter 5.6.3，RocketMQ 5.1.4）

**① 同步响应对比（VENDOR_A 固定 500ms 延迟，200 并发 45s）**

| 版本 | 并发 | 样本 | QPS | 平均 | P50 | P90 | P99 |
| :--- | :---: | ---: | ---: | ---: | ---: | ---: | ---: |
| V1 同步直连 | 200 | 16445 | 365.9 | 543ms | 530ms | 571ms | 750ms |
| V2 异步入队（默认 Hikari 10） | 200 | 58416 | 1310.8 | 151ms | 135ms | 250ms | 439ms |
| V2 异步入队（50 并发） | 50 | 43080 | 1463.9 | 34ms | 32ms | 48ms | 73ms |
| V2 + Hikari 连接池调至 50 | 200 | 172326 | 3882.3 | 50ms | 42ms | 87ms | 179ms |

**结论**：入口耗时从 V1 的 `543ms` 降到 `34ms`（50 并发，贴近无排队真实值），**约 16 倍**；QPS 从 `366` 提升到 `3882`，**约 10.6 倍**。单请求实测 `5-7ms`（`curl` 5 次均值），达到预期。

**压测中定位到的真实瓶颈**：默认 Hikari 连接池仅 `10`，而每请求需 `1 SELECT + 1 INSERT`，即 `1400 QPS × 2 ≈ 2800 SQL/s` 已触发连接池争抢。做三组对照确认：

| 对照实验 | QPS | 平均 |
| :--- | ---: | ---: |
| 默认池 10、含消费者 | 1310.8 | 151ms |
| 默认池 10、关闭消费者 | 1396.5 | 142ms |
| 池 50、关闭消费者 | 3882.3 | 50ms |

关闭消费者对 QPS 几乎无影响（1310 → 1396），说明**消费者不是瓶颈**；池扩到 50 后 QPS 翻近 3 倍，**瓶颈确认为数据库连接池**。这也说明 V2 的入口已不再受外部供应商影响，压力转移到了自身的 DB 写入。

**② 物理隔离抗积压**

先注入低优积压：`100` 并发 45s 打出 `67723` 条 `SMS_MARKETING_LOW`，`consumerProgress` 显示 `MSG_SMS_LOW_TOPIC` 四个队列 `Diff` 合计约 `7 万`未消费，低优消费速率被 `500ms` 延迟压到 `8 TPS`。

积压期间逐条发送高优验证码（模拟真实验证码场景，间隔 0.8s 共 10 条）：

| 指标 | 结果 |
| :--- | :--- |
| 10 条高优最终状态 | 全部 `30 已送达` |
| 入口入库 → 通道受理 | `P50 = 1.0s`，`min = 0.0s`，`max = 1.0s` |
| 其中供应商延迟 | `0.5s` |
| 纯排队等待 | 约 `0.5s` |

**结论**：7 万条低优积压期间，高优验证码仍在 `1 秒内`完成外发，队列完全隔离，无队头阻塞。

**补充对照（100 条高优并发）**：积压中一次并发抛 100 条高优，端到端 `11-17s`；无积压对照组 `9s`。差异来自高优自身只有 8 个消费线程（`100 × 0.5s ÷ 8 ≈ 6.25s`），属线程数约束而非低优抢占——逐条发送才是验证码的真实形态，结果如上表。

**③ DFA 敏感词与计费护栏**

| 场景 | 响应 | 是否入库 |
| :--- | :--- | :---: |
| 正文含「赌博」 | `4007 触发敏感词拦截: 赌博` | 否 |
| 模板含 `${name}` 但未传该参数 | `4004 模板占位符参数缺失: name` | 否 |
| 205 字正文（4 条 > 上限 3） | `4010 短信预计计费条数 4 超出上限 3` | 否 |

**DFA 单次扫描耗时**（词库 10 词，200000 次循环取均值）：

| 输入 | 耗时 |
| :--- | ---: |
| 命中（12 字） | `0.11 μs` |
| 未命中（24 字） | `0.17 μs` |
| 未命中（200 字） | `0.65 μs` |

**结论**：单次扫描 `0.1-0.7 微秒`，比预期“微妙级”还快一个量级；三类拦截均在入队前生效且不产生任何流水。

> **与验收原文的偏差**：计划要求拦截时“落库 `status = 40`”，但实际实现为**不落库**。因为这三个节点在责任链中先于 `MqDispatchHandler` 执行，拦截时 `msg_record` 尚未插入，无法写 40。当前行为是「入口拒绝、上游收到明确错误码、不产生脏流水」。若需保留拦截流水用于审计，需在拦截分支单独插入记录，这是一个明确的产品决策，尚未实现。

**压测脚本**：`jmeter/v1_baseline.jmx`（同步响应）、`jmeter/backlog_injector.jmx`（低优积压注入），结果明细 `jmeter/results_v2_*.jtl`，HTML 报告 `jmeter/report_v2_*/`。

**遗留待办（压测暴露）**
- ~~**HikariCP 连接池过小**：默认 `10`~~ **已处理，见下方「连接池容量调优」**
- **高优消费吞吐受线程数约束**：8 线程 × `500ms` ≈ 16 QPS，100 条突发高优需按 `100 × 0.5 ÷ 8 ≈ 6.25s` 排队。若要支撑批量高优，需提升 `consumeThreadNumber` 或引入异步 HTTP（V4）。
- **拦截不落流水**：见上方偏差说明，如需审计流水需单独实现。

##### 连接池容量调优（2026-12-07）

**目的**：默认 `maximumPoolSize=10` 在 V2 下是入口瓶颈，需实测确定合理值，而不是照搬经验公式。

**测试方法**：`VENDOR_A` 固定 `500ms` 延迟，200 并发 45 秒，每次都重启 `notify-core` 并只改 `maximum-pool-size`，其余不变（`--notify.mq.consumers-enabled=false` 排除消费侧干扰）。

**容量扫描结果**

| 池大小 | 样本数 | QPS | 相对增益 | 平均 | P50 | P95 | P99 |
| :---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 5 | 36661 | 822 | — | 242ms | 223ms | 399ms | 644ms |
| 10 | 65523 | 1472 | +79% | 135ms | 123ms | 239ms | 366ms |
| 20 | 111928 | 2518 | +71% | 79ms | 68ms | 152ms | 220ms |
| 30 | 146500 | 3300 | +31% | 59ms | 51ms | 115ms | 166ms |
| 50 | 182840 | 4133 | +25% | 47ms | 39ms | 98ms | 148ms |
| 80 | 194299 | 4376 | +6% | 45ms | 38ms | 84ms | 149ms |
| 120 | 204356 | 4597 | +5% | 43ms | 36ms | 83ms | 135ms |

**拐点分析**：增益在 20 之后急剧衰减（+71% → +31% → +25%），到 80 之后基本持平（+6%、+5%）。80 → 120 增加 40 个连接，只换来 5% 吞吐，边际收益已经很低。

**数据库侧负载（压测期间每秒采样）**

| 池大小 | `Threads_running` 峰值/均值 | SQL/s | 缓冲池物理读 | 表锁/行锁等待 |
| :---: | :---: | ---: | ---: | :---: |
| 30 | 32 / 23 | ≈8259 | 30 | 0 / 0 |
| 80 | 82 / 29 | ≈9914 | 20 | 0 / 0 |

**瓶颈归属**：压测期间 MySQL 进程 CPU 平均 `136%`（约 1.4 核），应用进程 `339%`（约 3.4 核），系统 load 一度到 `43`（12 核机器）。`Threads_running` 在池 30 时均值 23、峰值 32，说明连接确实处于高并发使用状态且**没有排队等待**——连接池本身不再是瓶颈，压力已经传导到数据库的执行侧。表锁和行锁等待全程为零，说明不存在锁竞争，是纯吞吐型负载。

**取值决策：`maximum-pool-size = 30`**

理由：
1. **收益/成本比最优点**。20 到 30 仍有 +31% 的明显增益，30 到 50 只有 +25% 且要多占 20 个连接。30 是「还值得加」的最后一段。
2. **连接数约束**。MySQL `max_connections=151`，还要给运维连接、后续可能的多实例部署留余量。30 在单实例下占 20%，留足扩展空间；若按 50 或 80 配置，部署两个实例就会逼近上限。
3. **P99 已进入合理区间**。池 30 的 P99 是 `166ms`，相比 50 的 `148ms` 差距不到 12%，但连接数少 40%。
4. **校正经验公式**。Hikari  wiki 推荐的 `connections = (core_count × 2) + effective_spindle_count` 在这里算出来是 `24+`，与实测的 20~30 区间吻合。但要注意该公式假设的是「CPU 密集型短事务」，而本场景每请求是 `1 SELECT + 1 INSERT` 的 OLTP 短事务，实测拐点比公式略高是合理的。

**其他配置**

- `minimum-idle: 10`：保证低峰期也有足够连接应对突发，避免冷启动时集中建连。
- `connection-timeout: 3000`：默认 30 秒在连接池耗尽时会让请求卡很久，缩短到 3 秒可让上游快速失败而不是长时间挂起。

**复现方式**

```bash
# 逐个池大小重启并压测
for SIZE in 5 10 20 30 50 80 120; do
  pkill -f 'notify-core-0.0.1-SNAPSHOT.jar'; sleep 2
  java -jar notify-core/target/notify-core-0.0.1-SNAPSHOT.jar \
    --notify.mq.consumers-enabled=false \
    --spring.datasource.hikari.maximum-pool-size=$SIZE &
  # 等待就绪后：
  jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
    -Jscenario=pool$SIZE -JassertMode=success \
    -l jmeter/results_pool_$SIZE.jtl -e -o jmeter/report_pool_$SIZE
done
```

**注意**：本次测试环境里 RocketMQ 容器启动参数给了 `-Xms3.8G` 堆，在 14G 内存机器上与 MySQL 争抢。若后续压测要更准确反映数据库能力，应把 broker 堆调小（如 `-Xmx1g`），否则 MySQL 缓冲池只有 `128MB`，物理读虽少但整体内存压力会放大系统 load。

##### 消费侧幂等：状态抢占（2026-12-07）

**问题**：消费端没有任何幂等保护，重复投递会导致用户收到多条相同短信。

**实测复现**（修复前）：向同一 topic 重复投递同一条 `messageId` 的消息，消费端处理了两次，供应商被调用两次，生成两个不同的 `VA_` 流水号：

```
21:01:10  消费 → 发送成功 vendorMsgId=VA_67c533fb...
21:02:29  消费 → 发送成功 vendorMsgId=VA_aecad21d...   ← 重复发送
```

数据库最终只保留第二个流水号，**从数据上完全看不出发生过重复发送**。这就是为什么这个问题不容易被发现。

**为什么会重复投递**：RocketMQ 是「至少一次」语义，以下场景都会重投——消费成功但 ACK 丢失（最常见，窗口在 `markVendorAccepted` 成功之后、方法返回之前）、broker 主从切换导致消费位点回退、消费者重平衡、人工从死信队列重投。

**方案：状态抢占**

新增中间态 `15 发送中`。外发前先用条件更新把状态从 `10 已受理` 改为 `15`，只有影响行数为 1 的一方才有权调用供应商：

```sql
UPDATE msg_record
   SET status = 15
 WHERE message_id = ?
   AND status = 10;      -- ← 关键：只有仍是 10 才能抢到
```

条件更新由 InnoDB 行锁保证原子性。并发到达的重复消息中，只有一条能把 `10` 改成 `15`，其余匹配不到行、影响行数为 0，直接放弃并正常 ACK。

**三处连带改动**

1. **失败必须释放抢占**。可重试失败（HTTP 5xx、连接拒绝）后把状态从 `15` 退回 `10`，否则重投时抢不到、消息就丢了。超时（结果未知）**不退回**，因为退回会导致重投再发一次，正是要避免的。

2. **状态回写全部改为条件更新**。`markVendorAccepted` 带 `WHERE status = 15`，`markUnknown`/`markFailed` 带 `WHERE status IN (15, 10)`。避免与回执（可能已改成 `30`）互相覆盖。

3. **新增 15 状态兜底**。原 `UnknownStatusReaper` 扩展为 `StuckStatusReaper`，处理两种中间态。~~最初实现为 `15` 超过 60 秒退回 `10`、`45` 超过 120 秒转 `40`~~；2026-12-08 起 `15` 超时改为转 `45 结果未知` 并标记人工核对（见下方「15 卡死」），`45` 仍是超过 120 秒转 `40`。

**验收**

单元测试与集成测试共 76 个通过，其中新增 `ClaimIdempotencyTest` 5 例直接连真实数据库（mock 无法体现行锁语义）：

| 用例 | 验证点 |
| :--- | :--- |
| `secondDeliveryShouldBeSkippedWhenStatusAlreadyAdvanced` | 状态已是 20 时重复投递被跳过，供应商调用次数保持 1 |
| `shouldOnlyAllowOneWinnerAmongConcurrentClaims` | 8 线程并发抢同一条，赢家恰好 1 个、供应商恰好调用 1 次 |
| `retryableFailureShouldReleaseClaimSoRedeliveryCanResend` | 可重试失败后状态回退 10，重投能再次抢占 |
| `timeoutShouldNotReleaseClaim` | 超时后状态停留 15，不释放抢占 |
| `missingRecordShouldNotBeClaimable` | 记录不存在时直接返回 false，不调用供应商 |

**测试有效性反证**：临时把抢占逻辑短路（`if (false && !tryClaim(...))`）后重跑，并发用例报告「赢家 8 个」而非 1 个，说明该测试确实在检验抢占行为，不是假阳性。

**端到端验收（真实 RocketMQ + MySQL + mock-vendor）**

| 场景 | 修复前 | 修复后 |
| :--- | :--- | :--- |
| 消费完成后再重复投递 | 发送 2 次 | **发送 1 次**，日志 `未抢到发送权，判定为重复投递并丢弃` |
| 首次消费进行中重复投递（并发） | — | **发送 1 次**，后到者被丢弃 |
| 供应商持续失败重投 | — | 三次重投均成功重新抢占，最终落 `40`，无「未抢到」误判 |

**已知限制**

`15` 超时不再退回 `10`，而是转 `45 结果未知` 并标记 `manual_review=1`（2026-12-08 调整，见下方「15 卡死」）。因此不会因盲目重投造成重复短信，但确实没发出去的那部分需要等待回执或人工补发。真正治本仍需供应商侧按 `messageId` 幂等去重，`mock-vendor` 目前不支持，无法本地验证。

##### 补充：超时不可判定与 45 中间态（2026-12-05）

**问题**：`readTimeout` 超时意味着「请求已送达、结果未知」，而非「请求失败」。供应商可能已经发出短信、只是响应慢或丢了。原实现将超时与 `Connection refused` 混为一谈，统一进入 3 次重试——对验证码类消息，这会导致**用户收到两条验证码**。

**方案**：按「请求是否可能已送达」拆分错误码，并引入 `status=45` 中间态。

| 错误码 | 触发场景 | 是否可能已投递 | 处置 |
| :--- | :--- | :---: | :--- |
| `VENDOR_REJECTED(5001)` | HTTP 4xx/5xx、响应缺流水号 | 否 | 重试 3 次 |
| `VENDOR_UNREACHABLE(5002)` | `ConnectException`，TCP 未建立 | 否 | 重试 3 次 |
| `VENDOR_TIMEOUT(5003)` | 读超时、无法识别的传输异常 | **是（不确定）** | **不重试**，落 `45` 并 ACK |

**状态机扩展**：

```
10 已受理 → 20 通道已受理 → 30 已送达
                         ↘ 40 终态失败
           ↘ 45 结果未知 ──回执确认──→ 30 / 40
                        └─超时无回执─→ 40（兜底扫尾）
```

**判定原则**：只有能**确认为连接建立失败**时才判「未送达」；其余一律保守判「可能已送达」。因为误判为未送达会导致重复发送，而误判为未知只是延迟确认。

**实现**：
- `VendorClient` 按异常类型拆三种错误码，`isDefinitelyNotSent()` 向上遍历 cause 判定是否为 `ConnectException`
- `MsgStatus.UNKNOWN = 45`；`MessageDispatchExecutor.isRetryable()` 仅把 `VENDOR_TIMEOUT` 判为不可重试
- `ConsumerSendBridge` 统一消费侧失败处置，三个消费者不再重复该逻辑
- `CallbackService` 用显式 `set` 更新（`updateById` 会忽略 null，无法清空超时遗留的 `fail_reason`），回执是终态权威来源
- `UnknownStatusReaper`（现为 `StuckStatusReaper`）定时扫尾：`45` 超过 `unknown-timeout-seconds`（默认 120s）仍无回执则转 `40`

**端到端验证（真实 RocketMQ + MySQL + mock-vendor）**

| 场景 | 构造方式 | 结果 |
| :--- | :--- | :--- |
| 读超时 | `delayMs=7000` > `readTimeout=5000` | 消费后 **精确 5000ms** 报错 → `45`，**仅调用供应商 1 次** |
| 超时后回执到达 | mock 默认回调 | `45` → **`30`**，`vendor_msg_id` 回填，`fail_reason` 清空 |
| 连接拒绝 | 停掉 mock-vendor | 识别为 `VENDOR_UNREACHABLE` → 重试 `0/1/2` → `40` |
| 兜底扫尾 | 手工插入 10 分钟前的 `45` | `scheduling` 线程转为 `40`，`fail_reason=超时未收到供应商回执，结果无法确认` |

**关键效果**：超时消息**只发送一次**，最终状态由回执自动修正为 `30`——既不重复发短信，记录也不会停留在错误的 `40`。

全量测试 68 个通过（新增 `VendorClient` 错误分类 4 个、`MessageDispatchExecutor` 状态 7 个、`CallbackController` 45 收敛 2 个、`UnknownStatusReaper` 2 个）。

> **已知限制**：`mock-vendor` 不做按 `messageId` 的幂等去重，因此无法在本地验证「真实供应商重复发送」场景。生产中仍需与供应商约定幂等键，作为兜底。

##### 入口原子性：RocketMQ 事务消息（2026-12-08）

**问题（对应 issues 2.1）**：原 `MqDispatchHandler` 先 `insert` 流水（`status=10`）再 `syncSend`，两步之间进程崩溃会留下「库里有 `10`、MQ 里没消息」的悬空记录，且 `StuckStatusReaper` 只处理 `15/45`，不处理 `10`。

**方案**：改用 RocketMQ 事务消息，把「写初始流水」变成半消息的本地事务，由 broker 的提交/回查裁决两边的原子性。

| 类 | 职责 |
| :--- | :--- |
| `chain/handler/MqDispatchHandler` | 只生成 `messageId`、构造 task、调用 `TransactionalMessageSender`，不再直接写库/发消息 |
| `mq/TransactionalMessageSender` | `sendMessageInTransaction` 发半消息；按 `SendStatus` 与 `LocalTransactionState` 决定成功 / 4005 / 5000 |
| `mq/MsgRecordTransactionListener` | `@RocketMQTransactionListener`；`executeLocalTransaction` 用 `TransactionTemplate` 写 `10` 并返回 COMMIT/ROLLBACK；`checkLocalTransaction` 按 `messageId` 查库恢复状态 |

**时序**：producer 发半消息（消费者不可见）→ 同线程回调 `executeLocalTransaction` 写库并提交 → 返回 COMMIT → broker 转正 → 消费者可见。

| 崩溃位置 | 结果 |
| :--- | :--- |
| 半消息已发、写库未完成 | 库里无行，broker 回查 → ROLLBACK，半消息丢弃 |
| 写库已提交、回报 COMMIT 前崩溃 | 回查按 `messageId` 查到行 → COMMIT，消息补投 |
| 重复 bizId / 写库失败 | 本地事务回滚 → ROLLBACK，无悬空记录，上游收到 4005 / 5000 |

**关键约束**：`executeLocalTransaction` 必须用 `TransactionTemplate` 显式提交后再返回 COMMIT（`@Transactional` 的提交发生在方法返回之后，直接 return 会制造「消息已提交、流水未落库」的反向窗口）。生产调用链 `MessageService.sendMessage` 非事务方法，REQUIRED 传播在 `executeWithoutResult` 返回前完成真实提交。

**验证（真实 RocketMQ 5.1.4 + MySQL 8.0.44）**：

| 场景 | 结果 |
| :--- | :--- |
| 新 bizId 发送 | `code=0`，`msg_record.status=10`，topic offset +1 |
| 同 bizId 再发 | `code=4005`，topic offset 增量 0，库中仍 1 行（半消息被回滚） |
| 提交消息被消费（开启消费者） | `10 → 20`，`vendor_code=VENDOR_A`、`vendor_msg_id=VA_...`，证明消息体格式未变 |
| 回查分支 | 新增 `MsgRecordTransactionListenerTest` 3 例，覆盖 COMMIT / ROLLBACK |

全量测试 79 个通过（新增 3 个）。

**边界**：本方案只关闭入口「写库了但消息没进 MQ」的窗口。issues 2.3 的 `15 → 10` 回退后消息已被 ACK、不会自动重投的问题仍在，仍需单独的补偿重投任务。

##### 重试耗尽：结构化失败码 + 人工介入标记（2026-12-08）

**问题（对应 issues 2.2）**：消费端重试耗尽后 `markFailed(40)` 再 `return`，消息被 ACK，既没有告警也不会再投递，等同于静默失败；且 `fail_reason` 只有文本，无法按原因分类。

**本次采取轻量方案（暂不做自动补偿）**：

| 改动 | 说明 |
| :--- | :--- |
| `msg_record` 新增 `error_code`、`manual_review` | `error_code` 记录结构化失败码；`manual_review=1` 表示待人工处理 |
| `MessageDispatchExecutor.markFailed(messageId, reason, errorCode)` | 落 `40` 时写入 `error_code` 并置 `manual_review=1` |
| `ConsumerSendBridge` 耗尽分支 | 从异常取出 `BizException.code`（非业务异常用 5000），并输出 `[ALERT]` 日志 |

**运维方式**：`SELECT * FROM msg_record WHERE manual_review = 1 ORDER BY update_time;` 即可捞出所有重试耗尽、待人工介入的消息。

**验证**：全量测试通过；`ClaimIdempotencyTest` 新增用例在真实库上断言 `status=40`、`error_code=5001`、`manual_review=1`。

**后续**：自动补偿（扫 `status=40 AND error_code IN (5001,5002)` 重新投回 MQ、退避 + 次数上限）留到需要时再做，届时可直接复用 `error_code` 分类。

##### `15` 卡死：转结果未知 + 人工核对（2026-12-08）

**问题（对应 issues 2.3）**：原 `StuckStatusReaper.revertStuckSending` 把超时的 `15` 退回 `10`，但只是让状态变诚实，并不会把消息重新投回 MQ；若原消息已被 ACK，记录就永久悬空。

**为什么不能直接重投**：`15` 对应「已抢占、外发未回写」，既可能还没调用供应商，也可能已经发出，无法区分。盲目退回 `10` 再投递会有重复短信风险。而且旧行为是否恢复还取决于 broker 重投与 reaper 的时序，不确定。

**方案（保守）**：

| 改动 | 说明 |
| :--- | :--- |
| `StuckStatusReaper.markStaleSendingAsUnknown`（原 `revertStuckSending`） | `15` 超时后转 `45 结果未知`，置 `manual_review=1`，写 `fail_reason`，打 `[ALERT]`，不再退回 `10` |
| `reapExpiredUnknown` | `45` 超过阈值仍无回执 → `40`，保留 `manual_review`（由 15 转来的仍为 `1`） |
| `CallbackService` | 回执到达（30/40）时清空 `manual_review`，避免已确认的消息仍挂在待处理队列 |

**行为**：`15` 崩溃后不再自动重发；有回执则由回执收敛为 `30/40`，无回执则落到 `40 + manual_review=1`，由运维按 `messageId` 向供应商核对后决定补发或关闭。

**验证**：`StuckStatusReaperTest` 5 例、`CallbackControllerTest` 10 例通过，覆盖 `15→45+manual_review`、`45→40` 保留标记、回执清标记。

**前提/后续**：若后续供应商支持按 `messageId` 幂等，可再升级为「`15` 超时退回 `10` 并自动重投」，届时重发是安全的。

##### 补充对照：V1 在连接池 50 下的表现（2026-12-05）

为确认 V2 的连接池瓶颈结论、并验证 V1 的真实瓶颈归属，用 `git worktree` 检出 V1 提交 `5e2b986` 单独构建实测（`VENDOR_A` 延迟 `500ms`，`notify-core` 无 MQ 与消费者）。

| 场景 | 池大小 | 并发 | 样本 | QPS | 平均 | P99 |
| :--- | :---: | :---: | ---: | ---: | ---: | ---: |
| V1 复现基线 | 10 | 200 | 16013 | 356.4 | 553ms | 977ms |
| V1 扩容连接池 | 50 | 200 | 16250 | 362.1 | 541ms | 1214ms |
| V1 扩容 + 加压 | 50 | 500 | 17483 | 383.4 | 1283ms | 1462ms |
| V2 默认池 | 10 | 200 | 58416 | 1310.8 | 151ms | 439ms |
| V2 扩容连接池 | 50 | 200 | 172326 | 3882.3 | 50ms | 179ms |

**连接池真实生效验证**：压测期间每 250ms 采样 `show status like 'Threads_connected'`，全程稳定在 `51`（50 个池连接 + 1 个采样连接），排除「参数未生效」的可能。

**结论**：

1. **V1 的瓶颈与数据库连接池无关**。池 10 → 50 后 QPS 几乎不动（356 → 362），平均耗时不变（553 → 541ms）；500 并发下 QPS 仍锁在 383，平均耗时劣化到 1283ms，与原始 V1 的 500 并发基线（378 QPS / 1302ms）完全吻合。V1 的瓶颈是 **Tomcat 线程被同步 HTTP 调用占满**——扩容 DB 连接毫无帮助。
2. **V2 的瓶颈才是连接池**。同样从 10 → 50，V2 的 QPS 从 1310 涨到 3882（近 3 倍），平均耗时 151 → 50ms。这是因为 V2 已把外部调用移出请求线程，入口只剩「校验 + 1 次 SELECT + 1 次 INSERT」，压力自然转移到 DB。
3. **两组数据互为反证**：V1 扩容无效、V2 扩容有效，恰好说明两者的瓶颈位置不同——V1 卡在外部 I/O 同步占用线程，V2 卡在自身 DB 写入。这比单独看任一组数据更有说服力。

> 复现方式：`git worktree add /tmp/v1-baseline 5e2b986 && mvn -q -DskipTests package`，启动时加 `--spring.datasource.hikari.maximum-pool-size=50`。

---

### Phase 3：V3 人群包流式分片撤回、黑名单与模板多级缓存（第 9～13 天）

> **核心策略**：接入 Redis 与 Caffeine，落地**大流量人群包 `BufferedReader` 流式读取 + 分批投递防 OOM + 消费前二次校验秒级撤回**；补全黑名单过滤与请求幂等防重（使用基础 `SETNX` 拦截并发重放，无需 Lua）；搭建 `Caffeine + Redis` 多级缓存并经 RocketMQ 广播实现多实例毫秒级热更新。

#### 3.1 本阶段接口清单与作用
- [ ] **`POST /api/v1/tasks/batch-send`**（新增 — 大流量人群包流式分片群发接口）
  - **接口作用**：接收运营上传的人群包文件（CSV/TXT，包含十万至百万级接收人及变量），以极低内存占用流式分批投递低优群发任务，防止大文件一次性读入内存引发 OOM。
  - **核心逻辑**：接收 `MultipartFile`、`templateCode`，生成唯一 `taskId` 并在 Redis 初始化任务状态（`RUNNING`）后立即返回 `taskId`；后台线程通过 `BufferedReader` 逐行流式读取，过滤黑名单及基础非法行后，每攒满 `500` 条封装为一个批消息（携带 `taskId` 与本批明细）投递至 `MSG_SMS_LOW_TOPIC`；读取循环内同步检查撤回标记，若任务已取消则立即中止读取并停止后续分片入队。
- [ ] **`POST /api/v1/tasks/{taskId}/cancel`**（新增 — 群发任务秒级撤回接口）
  - **接口作用**：发现群发文案、价格或人群圈选出错时，一键叫停队列中尚未消费外发的批次，实现秒级止损。
  - **核心逻辑**：在 Redis 写入撤回标志（`SET notify:task:cancel:{taskId} 1 EX 86400`），并向 `MSG_TASK_CANCEL_TOPIC` 发送 `BROADCASTING` 广播使各节点本地 Caffeine 撤回集合同步刷新；`LowPrioritySmsConsumer` 在拆分批次并每次真正调用外部供应商前**二次校验任务状态**，命中取消标记则立即中断该批次、记录取消拦截流水（`status = 40`）并直接 ACK 丢弃。
- [ ] **`POST /api/v1/blacklist`**（新增 — 拉黑接收人）
  - **接口作用**：将投诉/退订的手机号或邮箱加入 Redis Set 黑名单（按渠道区分，如 `notify:blacklist:SMS`），阻断后续低优营销触达。
  - **核心逻辑**：入参 `receiver`、`channelType`（默认 `SMS`），执行 Redis `SADD`。
- [ ] **`DELETE /api/v1/blacklist`**（新增 — 解封接收人）
  - **接口作用**：客服处理用户误退订，将指定手机号或邮箱从黑名单中移除，恢复其正常接收权限。
  - **核心逻辑**：Query 参数 `receiver`、`channelType`（默认 `SMS`），执行 Redis `SREM`。
- [ ] **改造 `PUT /api/v1/templates/{templateCode}`**（多级缓存同步与广播热更新）
  - **改造后新增作用**：后台修改或启停模板更新 DB 与 Redis 后，发送 `MSG_TEMPLATE_REFRESH_TOPIC` 广播消息通知所有 `notify-core` 节点秒级失效本地 Caffeine 旧模板，确保集群配置热更新一致性。

#### 3.2 核心实现细节
- [ ] 引入 `spring-boot-starter-data-redis` 与 `com.github.ben-manes.caffeine:caffeine`。
- [ ] **补全责任链 `BlacklistHandler` 与轻量 `SETNX` 防重**：
  - 查询 `SISMEMBER notify:blacklist:{channelType} {receiver}`；低优消息命中直接拦截并记录 `status = 40`，高优验证码配置允许跳过。
  - 对单条发送请求通过 Redis 基础 `setIfAbsent("notify:idem:" + bizId, "1", Duration.ofHours(24))` 在入队前挡住并发重复 `bizId`（避免打穿 MySQL 触发 `DuplicateKeyException`）。
- [ ] **大流量人群包流式分片与撤回状态校验**：
  - 实现 `BatchTaskService`：严格使用 `BufferedReader` 逐行流式解析（严禁 `Files.readAllLines` 或全量加载列表），按 `500` 条/批构建 `BatchDispatchMessage` 投递 MQ，保证堆内存占用恒定在几 MB 内。
  - 消费者侧在调用 `ChannelRouter` 发送前二次校验 `taskId` 取消状态（本地 Caffeine 取消缓存 + Redis `EXISTS notify:task:cancel:{taskId}`），确保队列积压分片秒级停发。
- [ ] **模板多级缓存与广播热更新**：
  - 搭建 `TemplateCacheService`：`Caffeine (L1, maximumSize + expireAfterWrite) -> Redis (L2, 空值防穿透 + 随机 TTL) -> MySQL (L3)`，替换 `TemplateRenderHandler` 的模板读取方式。
  - 定义广播 Topic `MSG_TEMPLATE_REFRESH_TOPIC`，`TemplateRefreshConsumer` 设置 `messageModel = MessageModel.BROADCASTING`，收到更新事件后精准 `invalidate(templateCode)`，实现多实例毫秒级热更新。

#### 3.3 验收与并发压测（必做）
- [ ] **流式分片防 OOM 测试**：以 `-Xmx128m` 启动 `notify-core`，生成一份 `20 万` 行的人群包 CSV 文件调用 `POST /api/v1/tasks/batch-send`，观察控制台 GC 日志/JConsole 堆内存曲线及 MQ 投递消息数（预期全程无 `OutOfMemoryError`，堆内存保持平稳，MQ 共生成 `400` 条批消息）。
- [ ] **群发任务秒级撤回测试**：发起 `10 万` 人群包群发任务，在消费到约 `30%` 时调用 `POST /api/v1/tasks/{taskId}/cancel`，统计从调用撤回接口到 `mock-vendor` 完全不再收到该任务新请求的耗时（预期在 `1` 秒内彻底停发，剩余分片直接 ACK 拦截）。
- [ ] **双实例模板多级缓存热更新测试**：本地同时启动两个 `notify-core` 实例（`8080` 与 `8082` 端口），分别请求预热双方 Caffeine 缓存；调 `8080` 的 `PUT /api/v1/templates/SMS_LOGIN_OTP` 修改文案后，立刻调 `8082` 发送消息，查单确认渲染内容已毫秒级切换为新版；高频压测期间观察 MySQL `Com_select`，确认 `msg_template` 读穿透接近于零。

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
- [ ] **全链路综合回归与成果沉淀**：混合高低优流量、中途注入 `VENDOR_A` 故障、触发群发任务撤回、敏感词拦截与修改模板热更新，跑完一轮 `5` 分钟综合压测；将全部对比数据填入第四节表格并整理写入项目 `README.md`。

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
| **V3 流式与缓存版** | `BufferedReader` 分片投递 + 秒级撤回 + Caffeine 广播热更新 | `-Xmx128m` 20 万人群包 / 双实例热更新 | | — | | | 零 OOM、撤回停发耗时、读穿透 ≈ 0 |
| **V4 容灾切流版** | `httpclient5` 独立连接池 + Resilience4j 主备切流 | 20 QPS 下注入 `VENDOR_A` 80% 报错 | | — | | | 故障窗口总体发送成功率 ≥ 99% |
| **V5 攒批落库版** | `MSG_LOG_TOPIC` 攒批 + `rewriteBatchedStatements=true` | 连续写入 5 万条流水（对比直写） | 50000 | | | | 落库总耗时对比 & 乱序/5次重放零回退 |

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
