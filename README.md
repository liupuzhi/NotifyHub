# NotifyHub — 企业级统一消息触达与推送中台

> 面向高并发业务场景的多渠道消息推送中台：基于 **Spring Boot 3 + RocketMQ 5 + Redis + Caffeine + Resilience4j + Apache HttpClient 5 + MyBatis-Plus / JDBC 真批处理**，完整覆盖「责任链风控与计费护栏 → 高低优物理隔离 → 百万级人群包流式分片与秒级撤回 → 模板多级缓存热更新 → 外部弱依赖熔断切流自愈 → MQ 日志总线攒批落库与单向状态机防乱序」全链路能力，所有架构演进均留存同机同口径 JMeter 实测对比数据。

---

## 一、系统架构

```mermaid
flowchart LR
    Client["业务方 / 运营后台"] --> Entry["POST /api/v1/messages/send\nPOST /api/v1/tasks/batch-send"]

    subgraph Pipeline["入口责任链（零同步写 DB）"]
        Entry --> P1["ParamCheck\n参数与格式校验"]
        P1 --> P2["Idempotency\nRedis SETNX 防重"]
        P2 --> P3["TemplateRender\nCaffeine L1 → Redis L2 → MySQL L3"]
        P3 --> P4["DFA 敏感词 + 短信计费预估"]
        P4 --> P5["Blacklist\nRedis Set 黑名单（高优跳过）"]
        P5 --> P6["MqDispatch\n投递业务 Topic + 10 事件"]
    end

    subgraph MQ["RocketMQ 物理隔离集群"]
        P6 --> T_HIGH["MSG_SMS_HIGH_TOPIC\n高优实时短信（8~32 线程，1s 重投）"]
        P6 --> T_LOW["MSG_SMS_LOW_TOPIC\n低优营销 & 500条人群分片（4~16 线程）"]
        P6 --> T_EMAIL["MSG_EMAIL_TOPIC\n邮件渠道（2~8 线程）"]
        P6 --> T_LOG["MSG_LOG_TOPIC\n统一流水状态事件总线"]
        T_BCAST["BROADCASTING 广播\n模板热更新 / 任务秒级撤回"]
    end

    subgraph Dispatch["策略路由 + 容灾切流"]
        T_HIGH --> Exec["MessageDispatchExecutor\nRedis 抢占锁 + ChannelRouter"]
        T_LOW --> CancelCheck["消费前二次撤回校验\nCaffeine + Redis"] --> Exec
        T_EMAIL --> EmailSender["EmailChannelSender"]
        Exec --> GW["SmsVendorGateway\nResilience4j CircuitBreaker(vendorA)"]
        GW -->|独立 HttpClient 5 连接池| VA["VENDOR_A（主通道）"]
        GW -->|熔断/故障无感切流| VB["VENDOR_B（备通道）"]
    end

    VA & VB -->|异步送达回执| CB["POST /api/v1/callback/sms\n零查库极速削峰入队"]
    Exec & EmailSender & CB -->|20 / 30 / 40 / 45 事件| T_LOG

    subgraph Archive["V5 异步攒批归档与单向状态机"]
        T_LOG --> Consumer["LogArchiveConsumer\nLitePull 手动提交（100条 / 500ms）"]
        Consumer --> Agg["MsgLogEventAggregator\n批内去重合并 + 终态互斥"]
        Agg --> Jdbc["LogArchiveService\nrewriteBatchedStatements=true\n单向条件更新 + 跨批乱序延迟重投"]
        Jdbc --> DB[("MySQL msg_record")]
    end

    Reaper["LocalStatusReaper & DeliveryReconciler\n过期作废 / 超时 45 主动查单对账 / 阶梯补投"] <--> DB
```

---

## 二、核心工程亮点（V1 → V5 演进脉络）

1. **责任链 + 策略模式解耦横切风控与渠道协议**
   - 发送前按序执行 `ParamCheck → Idempotency(Redis SETNX) → TemplateRender → SensitiveWordAndBilling → Blacklist → MqDispatch`，拦截型失败（敏感词 `4007`、计费超限 `4010`、黑名单 `4006`）前置拒绝且释放防重键，不占 `uk_biz_id`。
   - **DFA 前缀树敏感词过滤**：$O(N)$ 单次线性扫描，10 词词库 20 万次基准单条仅 **`0.11 ~ 0.65 μs`**；配套按 `<=70` 字 / 超长按 `67` 字向上取整的短信拆分计费护栏，阻断超长文案资损。
   - **渠道策略路由**：`ChannelRouter` 动态注册 `SmsChannelSender` / `EmailChannelSender`，新增渠道（如企微、钉钉、站内信）零改动主流程。

2. **RocketMQ 高低优双维度物理隔离与可靠性闭环**
   - 拆分为 `MSG_SMS_HIGH_TOPIC`（高优 1s 极速重投）、`MSG_SMS_LOW_TOPIC`（低优）、`MSG_EMAIL_TOPIC` 三个独立 Topic 与独立消费组线程池，在 **7 万条低优积压** 下高优验证码仍 **P50=1.0s（含 0.5s 供应商延迟）送达、零队头阻塞**。
   - 区分确定未送达（`5001/5002` 可自动重投）与读超时结果未知（`5003` 不盲目重投、落 `45` 中间态防双发，由回执或 `DeliveryReconciler` 主动查单收敛），配合 `mock-vendor` 侧唯一索引业务幂等表杜绝重复发送。

3. **大流量人群包流式分片防 OOM + 秒级撤回止损**
   - `BatchTaskService` 严格使用 `InputStream#transferTo` 落盘暂存 + `BufferedReader#readLine` 逐行流式解析，每 `500` 条封装为一个 `BatchDispatchMessage` 投递；在 **`-Xmx128m`** 限堆下处理 **20 万行**人群包全程零 OOM。
   - **秒级撤回闭环**：`POST /api/v1/tasks/{taskId}/cancel` 写 Redis 撤回键 + 发送 RocketMQ `BROADCASTING` 广播刷新全集群本地 Caffeine 撤回集合；消费端发送前二次校验，实测双实例 10 万人群包 **`57.2ms`** 彻底停发，5 分钟综合压测中 2 万人群包撤回耗时 **`17ms`**（止损率 `96.87%`，已发+撤回精确守恒）。

4. **Caffeine + Redis 多级模板缓存与广播热更新**
   - `Caffeine L1 → Redis L2（空值防穿透 + 随机 TTL 防雪崩）→ MySQL L3`；后台更新模板后经 `MSG_TEMPLATE_REFRESH_TOPIC` 广播失效各节点 L1 缓存。
   - 双实例实测热更新 **`79.5ms`** 全集群生效，1000 并发下 `msg_template` 读穿透 **`0` 次**。

5. **外部弱依赖隔离与 Resilience4j 自动熔断切流自愈**
   - 基于 `Apache HttpClient 5` 的 `PoolingHttpClientConnectionManager` 为 `VENDOR_A` 与 `VENDOR_B` 分配独立连接池与超时隔离，避免慢通道拖垮备通道。
   - Resilience4j 保护主通道 `vendorA`：`80%` 报错 **`<1s`** 跳闸 `OPEN` 无感切流 `VENDOR_B`（`OPEN` 期对主通道零穿透），故障恢复经 `15s` 冷却 + `5` 次 `HALF_OPEN` 探测自动回切 `CLOSED`，全周期送达率 **100.00%**。

6. **V5 MQ 日志总线攒批落库 + 严格单向状态机防乱序**
   - 发送入口、消费外发与异步回执全面解耦，零同步写 MySQL，统一投递 `MSG_LOG_TOPIC`；`LogArchiveConsumer` 基于 `DefaultLitePullConsumer` 关闭自动提交（先落库成功再同步提交精确位点防丢数据），攒满 `100` 条或等待 `500ms` 触发刷盘。
   - 配合 MySQL `rewriteBatchedStatements=true` 实现真多值 `INSERT ... ON DUPLICATE KEY UPDATE` 与 JDBC 批量条件更新；内存批内聚合 + SQL 终态锁（`WHERE status NOT IN (30, 40) AND status < ?`）+ 跨批次 `30` 先于 `10` 阶梯延迟重投兜底，彻底免疫回执乱序与重复/伪造干扰重放。

---

## 三、V1 → V5 全阶段真实压测对比总表

> 测试环境：本机 12 核 / 14G，OpenJDK 17.0.1，MySQL 8.0.44，Redis，RocketMQ 5.1.4，JMeter 5.6.3；全部复现命令与脚本见 [jmeter/README.md](jmeter/README.md)。

| 版本阶段 | 核心实现方案 | 压测场景与并发数 | 样本总数 | 吞吐量 (QPS) | 平均耗时 (ms) | P99 耗时 (ms) | 异常率 / 核心验证结果 |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **V1 基线版（慢通道）** | 同步直连 `VENDOR_A`（延迟 `500ms`）+ 直写 DB | `/send` 200 并发 | 16445 | 365.9 | 543 | 750 | 0% 报错；并发 500/1000 时 QPS 仍锁死 ~378，平均耗时劣化至 1302ms / 2531ms（Tomcat 200 线程占满）；池 10→50 无改善，反证瓶颈在同步外部 IO |
| **V1 基线版（外部故障）** | 同步直连 `VENDOR_A`（80% 报错 / `3000ms`） | `/send` 200 并发 | 3000 | 64.3 | 3052 | 3236 | 业务错误率 **79.37%**（2381 条落库 `40`），故障 1:1 雪崩至上游 |
| **V1 基线版（并发重放）** | 无缓存防重，直接写 MySQL 唯一索引 | 同 `bizId` 50 并发 | 50 | — | 49 | 134 | 1 条成功 / 49 条撞 `uk_biz_id` 抛 `DuplicateKeyException` |
| **V2 隔离版（异步削峰）** | 责任链 + DFA 校验 + RocketMQ 分级入队（`VENDOR_A` 仍 `500ms`） | `/send` 200 并发（默认池 10 / 池 30 / 池 50） | 58416 / 146500 | 1310.8 / **3300.0** | 151 / **59** | 439 / **166** | 相比 V1 QPS 提升 **9.0x**（池 50 达 3882 QPS / 10.6x）；50 并发入口均值 34ms（单请求 5~7ms） |
| **V2 隔离版（抗积压）** | 高/低优 Topic + 独立消费组（8 / 4 线程） | 低优 7 万积压 + 高优逐条 10 条 | 10 | — | 1000 | — | 高优全部 `30` 送达，端到端 `P50=1.0s`（含 0.5s 供应商延迟），零队头阻塞 |
| **V3 流式与缓存版** | `BufferedReader` 流式分片 + 广播秒级撤回 + Caffeine 多级缓存 + Redis `SETNX` 防重 | `-Xmx128m` 20 万人群包 / 10 万双实例撤回 / 双实例热更新 / 同 `bizId` 50 并发 | 200000 / 100000 / 1000 / 50 | — | 57.2 / 79.5 | — | 20 万流式零 OOM（400 批）；10 万撤回 **57.2ms** 停发；双实例模板热更新 **79.5ms** 生效、1000 并发 DB 读穿透 **0 次**；同 `bizId` 50 并发 **49 次拦截于 Redis、零 DB 冲突** |
| **V4 容灾切流版** | `httpclient5` 独立连接池 + Resilience4j 主备切流 | 20 QPS 持续 55s 下注入 `VENDOR_A` 80% 报错 / 3000ms 慢响应并自愈 | 1092 / 1097 | 20.08 / 20.18 | 18.9 / 10.6 | 142 / 143 | 80% 报错 **`<1s`** 跳闸 `OPEN`、3000ms 慢调用 `slowRate=80%` 跳闸；`OPEN` 期零穿透、15s 冷却后 5 探测自愈 `CLOSED`；两组送达成功率均 **100.00%** |
| **V5 攒批落库版（5 万对比）** | `MSG_LOG_TOPIC` 攒批（100 条/500ms）+ `rewriteBatchedStatements=true` + 单向状态机 | 200 并发连续写入 5 万条全链路（对比 V4 同步直写） | 50000 | **2625.2** (vs V4 1785.0) | **71.8** (vs V4 106.6) | **166** (vs V4 204) | 发送端 QPS **`+47.1%`**；5 万终态收敛耗时 `94.9s → 47.1s`（**2.02x**，**100% 送达 `30`** vs V4 过期 15,561 条）；HikariCP 活跃连接峰值 **`30 → 1`（-96.7%，等待线程 178 → 0）**；`Com_insert` `50,000 → 582`（**-98.8%**），`Com_commit` `50,000 → 1,500`（**-97.0%**） |
| **V5 乱序重放 & 5 分钟综合回归** | 全栈能力联调（高低优 + 邮件 + 风控 + 熔断自愈 + 2 万撤回 + 热更新 + 5 次伪造重放） | 300s 持续 75 QPS 混合压测 + 全事件动态注入 | 22480 (+20000 群发) | 75.1 | **2.2** | **4.0** | `0%` 报错、`0 ERROR/ALERT`；常规短信 `17,983/17,983` 及邮件 `2,998/2,998` **100% 送达**；2 万群发撤回精确守恒（`627+19,373`）；乱序与 3×5 次重放零回退零脏写；HikariCP 活跃峰值 **`1/30`**（均值 `0.03`） |

---

## 四、模块结构

```text
NotifyHub/
├── pom.xml                          # 父工程（Spring Boot 3.4.5 + Java 17 + 统一依赖版本管理）
├── sql/
│   └── init.sql                     # notify_hub & mock_vendor 建表与种子模板脚本
├── jmeter/
│   ├── README.md                    # V1 ~ V5 完整压测与故障演练复现指南
│   ├── v1_baseline.jmx              # 通用高并发发送 / 5 万条对比压测脚本
│   ├── backlog_injector.jmx         # 低优积压注入脚本
│   ├── v4_failover.jmx              # V4 恒定 QPS 故障切流与自愈脚本
│   └── v5_comprehensive.jmx         # V5 5 分钟全链路综合回归脚本
├── notify-core/                     # 中台主服务（端口 8080）
│   └── src/main/java/com/notifyhub/core/
│       ├── batch/                   # 人群包流式解析、任务状态存储与 Caffeine 撤回检测
│       ├── chain/                   # 发送责任链（参数 / 防重 / 模板 / DFA&计费 / 黑名单 / 入队）
│       ├── channel/                 # 渠道策略路由器与 SMS / EMAIL 发送实现
│       ├── client/                  # HttpClient 5 独立连接池、VendorClient 与 Resilience4j 网关
│       ├── config/                  # 连接池、RocketMQ、日志总线、状态补偿与线程池配置
│       ├── controller/              # REST 接口层
│       ├── mapper/                  # MyBatis-Plus Mapper 与原子状态更新 SQL
│       ├── mq/                      # 事务/异步投递、Redis 抢占锁、消费者与 LitePull 归档器
│       ├── risk/                    # DFA 敏感词前缀树与短信计费段数计算器
│       └── service/                 # 模板多级缓存、群发、回执、攒批归档、单向状态机与对账扫尾
└── mock-vendor/                     # 模拟外部多通道供应商服务（端口 8081）
    └── src/main/java/com/notifyhub/mock/
        ├── controller/              # VENDOR_A / VENDOR_B 收单、查单、故障注入、回执重放接口
        └── service/                 # 独立幂等表防双发、延迟/失败注入与异步/并发回执推送
```

---

## 五、核心接口清单

### 中台主服务 `notify-core`（`:8080`）

| 方法与路径 | 说明 |
| :--- | :--- |
| `POST /api/v1/templates` | 新增消息模板（支持 `SMS` / `EMAIL`、高低优先级、`${key}` 占位符与 TTL） |
| `PUT /api/v1/templates/{templateCode}` | 修改或启停模板，同步刷新 Redis 并通过 RocketMQ 广播失效全集群 Caffeine 缓存 |
| `POST /api/v1/messages/send` | 统一消息发送入口（责任链风控校验 → Redis 防重 → 投递隔离 Topic + `MSG_LOG_TOPIC`） |
| `GET /api/v1/messages/{messageId}` | 按全局消息 ID 查单（渲染文案、实际供应商、状态与失败原因） |
| `POST /api/v1/callback/sms` | 接收外部供应商异步送达/失败回执（V5 零查库投递 `MSG_LOG_TOPIC` 极速削峰） |
| `POST /api/v1/tasks/batch-send` | 上传 CSV/TXT 人群包流式分片群发（`500` 条/批，低内存防 OOM） |
| `POST /api/v1/tasks/{taskId}/cancel` | 群发任务秒级撤回（Redis 标记 + `BROADCASTING` 广播刷新本地缓存） |
| `POST /api/v1/blacklist` / `DELETE /api/v1/blacklist` | 按渠道拉黑 / 解封接收人（Redis Set） |
| `GET /api/v1/monitor/circuit-breakers` | 实时暴露 Resilience4j 熔断器状态、失败率、慢调用比例与滑动窗口计数 |

### 模拟供应商 `mock-vendor`（`:8081`）

| 方法与路径 | 说明 |
| :--- | :--- |
| `POST /mock/vendor-a/send` / `POST /mock/vendor-b/send` | 模拟主/备短信供应商收单（含唯一索引业务幂等与异步回执） |
| `GET /mock/vendor-a/messages/{messageId}` / `vendor-b/...` | 供应商侧投递状态主动查单对账接口 |
| `POST /mock/config` | 免重启动态调整 `delayMs` / `failRate` / `callbackDelayMs` / `callbackFailRate` 并返回统计计数 |
| `POST /mock/callback/replay` | 顺序或并发重放 `20/30/40` 混合回执，验证单向状态机防重放与防乱序 |
| `POST /mock/idempotency/reset` | 重置供应商侧幂等表（压测前清理使用） |

---

## 六、本地快速启动与验证

### 1. 环境依赖
- JDK 17+、Maven 3.9+
- MySQL 8.0+（执行 [sql/init.sql](sql/init.sql) 初始化 `notify_hub` 与 `mock_vendor` 库表及种子模板 `SMS_LOGIN_OTP`）
- Redis 6+（默认 `127.0.0.1:6379`）
- RocketMQ 5.x（NameServer `127.0.0.1:9876` + Broker，可用 Podman / Docker 或二进制包本地启动）

### 2. 编译与全量测试

```bash
# 运行全部单元测试与集成测试（notify-core 237 + mock-vendor 49）并打包
mvn package
```

### 3. 启动双服务并验证闭环

```bash
# 先启动模拟供应商（8081），再启动中台主服务（8080）
java -jar mock-vendor/target/mock-vendor-0.0.1-SNAPSHOT.jar &
java -jar notify-core/target/notify-core-0.0.1-SNAPSHOT.jar &

# 发送一条高优验证码短信
curl -s -X POST http://localhost:8080/api/v1/messages/send \
  -H 'Content-Type: application/json' \
  -d '{"bizId":"demo_001","templateCode":"SMS_LOGIN_OTP","receiver":"13800138000","params":{"code":"123456"}}'

# 等待 1s 后查单（预期 status=30 已送达，vendorCode=VENDOR_A）
curl -s http://localhost:8080/api/v1/messages/<返回的messageId>
```

### 4. 压测与故障演练复现
V1 慢通道阻塞/雪崩、V2 隔离抗积压与连接池容量扫描、V4 故障熔断切流自愈、V5 乱序重放、V4 vs V5 5 万条写库对比以及 5 分钟全链路综合回归的完整命令均整理在 [jmeter/README.md](jmeter/README.md)。
