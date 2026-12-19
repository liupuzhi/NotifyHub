# NotifyHub — 企业级统一消息触达与推送中台

> 面向高并发业务场景的多渠道消息推送中台：基于 **Spring Boot 3 + RocketMQ 5 + Redis + Caffeine + Resilience4j + Apache HttpClient 5 + MyBatis-Plus / JDBC 真批处理**（配套 **React 19 + TypeScript + Vite** 管理台 `notify-console`），完整覆盖「责任链风控与计费护栏 → 高低优物理隔离 → 百万级人群包流式分片与秒级撤回 → 模板多级缓存热更新 → 外部弱依赖熔断切流自愈 → MQ 日志总线攒批落库与单向状态机防乱序」全链路能力，所有架构演进均留存 Azure 云服务器同机同口径 JMeter 实测对比数据。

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
   - 拆分为 `MSG_SMS_HIGH_TOPIC`（高优 1s 极速重投）、`MSG_SMS_LOW_TOPIC`（低优）、`MSG_EMAIL_TOPIC` 三个独立 Topic 与独立消费组线程池，云端实测在 **3,435 → 3,319 条低优持续积压** 下，高优验证码仍 `10/10` **`P50=763ms`**（含 `500ms` 供应商延迟 + `200ms` 回执，中台纯开销仅 **`~63ms`**）送达、零队头阻塞。
   - 区分确定未送达（`5001/5002` 可自动重投）与读超时结果未知（`5003` 不盲目重投、落 `45` 中间态防双发，由回执或 `DeliveryReconciler` 主动查单收敛），配合 `mock-vendor` 侧唯一索引业务幂等表杜绝重复发送。

3. **大流量人群包流式分片防 OOM + 秒级撤回止损**
   - `BatchTaskService` 严格使用 `InputStream#transferTo` 落盘暂存 + `BufferedReader#readLine` 逐行流式解析，每 `500` 条封装为一个 `BatchDispatchMessage` 投递；云端 **`-Xmx128m`** 限堆下处理 **20 万行**人群包（`4.32s` 产出 `400` 批，容器总内存稳定 `268.8 MiB`）全程零 OOM。
   - **秒级撤回闭环**：`POST /api/v1/tasks/{taskId}/cancel` 写 Redis 撤回键 + 发送 RocketMQ `BROADCASTING` 广播刷新全集群本地 Caffeine 撤回集合；消费端发送前二次校验，云端双实例（`8080` + `8082`）实测 3 万人群包撤回接口响应 `46.5ms`、**`216.9ms`** 彻底停发（`1,239+28,761=30,000`，止损率 **`95.87%`**）；5 分钟综合回归中 2 万人群包撤回接口耗时 **`27ms`**（`122+19,878=20,000`，止损率 **`99.39%`**，精确守恒）。

4. **Caffeine + Redis 多级模板缓存与广播热更新**
   - `Caffeine L1 → Redis L2（空值防穿透 + 随机 TTL 防雪崩）→ MySQL L3`；后台更新模板后经 `MSG_TEMPLATE_REFRESH_TOPIC` 广播失效各节点 L1 缓存。
   - 云端双实例实测广播热更新 **`18.1ms`** 失效本地 Caffeine（PUT 发起后 `264.2ms` 探针已渲染新文案），并发 `500` 次正常模板请求 `msg_template` 读穿透 **`0` 次**、`100` 次不存在模板仅回源 **`1` 次**。

5. **外部弱依赖隔离与 Resilience4j 自动熔断切流自愈**
   - 基于 `Apache HttpClient 5` 的 `PoolingHttpClientConnectionManager` 为 `VENDOR_A` 与 `VENDOR_B` 分配独立连接池与超时隔离，避免慢通道拖垮备通道。
   - Resilience4j 保护主通道 `vendorA`：`80%` 报错 **`<1s`** 跳闸 `OPEN` 无感切流 `VENDOR_B`（`OPEN` 期对主通道零穿透），故障恢复经 `15s` 冷却 + `5` 次 `HALF_OPEN` 探测分别在 **`491ms`** / **`426ms`** 自动回切 `CLOSED`，两组全周期送达率均 **`100.00%`**。

6. **V5 MQ 日志总线攒批落库 + 严格单向状态机防乱序**
   - 发送入口、消费外发与异步回执全面解耦，零同步写 MySQL，统一投递 `MSG_LOG_TOPIC`；`LogArchiveConsumer` 基于 `DefaultLitePullConsumer` 关闭自动提交（先落库成功再同步提交精确位点防丢数据），攒满 `100` 条或等待 `500ms` 触发刷盘。
   - 配合 MySQL `rewriteBatchedStatements=true` 实现真多值 `INSERT ... ON DUPLICATE KEY UPDATE` 与 JDBC 批量条件更新；内存批内聚合 + SQL 终态锁（`WHERE status NOT IN (30, 40) AND status < ?`）+ 跨批次 `30` 先于 `10` 阶梯延迟重投兜底，彻底免疫回执乱序与重复/伪造干扰重放。

---

## 三、V1 → V5 云服务器全阶段实测对比总表

> 测试环境：**Azure 云服务器**（Ubuntu `24.04.5 LTS` / `Standard_B2s`，**2 vCPU / 3.8 GiB RAM + 4.0 GiB Swap**，61 GiB SSD），Docker Compose 单机 6 容器同机部署（`notify-core` `-Xmx512m`、`TOMCAT_MAX_THREADS=64`、`HIKARI_MAX_POOL=15`；`mock-vendor` `-Xmx256m`、`HIKARI_MAX_POOL=15`；MySQL `8.0` `buffer_pool=256M`；Redis `7-alpine` `maxmemory=128mb`；RocketMQ `5.1.4` NameSrv `256m` + Broker `512m`）；全部压测在云主机本机容器内通过 **JMeter 5.6.3**（`--network host`）直打 `127.0.0.1:8080`，消除跨境公网 RTT 干扰。全部复现命令与脚本见 [jmeter/README.md](jmeter/README.md)。

| 版本阶段 | 对应提交 | 压测场景与并发数（2C4G） | 样本总数 | 吞吐量 (QPS) | 平均耗时 (ms) | P99 耗时 (ms) | 异常率 / 核心验证结果 |
| :--- | :---: | :--- | :---: | :---: | :---: | :---: | :--- |
| **V1 基线版（慢通道）** | `5e2b986` | 同步直连 `VENDOR_A`（`delayMs=500`）+ 直写 DB，64 / 200 并发 30s | 2,754 / 3,432 | `93.7` / `113.7` | `658.7` / `1,684.7` | `1,079.7` / `1,962.0` | `0%` 报错；并发 64→200 时 QPS 锁死 `<128` 理论上限（均值劣化 **2.56x**）；`POOL=50` 反证仅 `102.7 QPS / 1,866.0ms`，瓶颈在同步外部 HTTP 占满 Tomcat 线程 |
| **V1 基线版（外部故障）** | `5e2b986` | 同步直连 `VENDOR_A`（`delayMs=3000, failRate=0.80`），64 并发 30s | 608 | `19.1` | `3,108.9` | `3,341.9` | 业务错误率 **`83.72%`**（`509` 条 `5001` 落 `40`，仅 `99` 条落 `30`），故障 1:1 雪崩至上游 |
| **V1 基线版（并发重放）** | `5e2b986` | 无缓存防重，直写 MySQL 唯一索引，同 `bizId` 50 并发单轮（`delayMs=100`） | 50 | `46.3` | `957.5` | `1,073.0` | `1` 条成功 / `49` 条穿透至 MySQL 撞 `uk_biz_id` 抛 `DuplicateKeyException` |
| **V2 隔离版（异步削峰）** | `1833862` | 责任链 + RocketMQ 分级入队（`delayMs=500`）：串行 / 50 并发 / 连接池扫描（64 并发关消费，Pool `10`→`50`） | 8 / 4,050 / 5,655~6,032 | `—` / `139.3` / **`237.1~253.6`** | **`31.1`** / `350.8` / `265.9~249.1` | `—` / `827.5` / `766.4`~`788.7` | 单请求入口耗时从 `>500ms` 降至 **`31.1ms`（-94%）**；连接池 `5→10` QPS 跳升 **`+78.8%`**（`132.6→237.1`），`10` 后进入 2 核 CPU 平台期（`Pool=30` P99 `688.1ms`，`Pool=50` P99 `788.7ms`）；200 并发（开消费）为 `148.8 QPS / 1,313.3ms` |
| **V2 隔离版（抗积压 & 风控）** | `1833862` | 低优持续积压 `3,435→3,319` 条期间发 10 条高优验证码 + 3 类风控护栏 | 10 / 3 | — | 入口 `22.3` / E2E **`763`** | — | 高优 `10/10` 全部 `30` 送达，端到端 `P50=763ms`（`min 744 / max 819`，含 `500ms` 供应商 + `200ms` 回执，中台纯开销 **`~63ms`**），零队头阻塞；`4007/4004/4010` 精准拦截且 `0` 行落库 |
| **V3 流式与缓存版** | `810e714` | `-Xmx128m` 20 万 CSV / 双实例 3 万撤回 / 双实例热更新+600 并发穿透 / 同 `bizId` 50 并发 | 200k / 30k / 600 / 50 | — | 撤回 **`216.9`** / 广播 **`18.1`** / SETNX `222.3` | SETNX `272.5` | 20 万行流式 `4.32s` 产出 `400` 批、**`0 OOM`**（容器内存 `268.8 MiB`）；双实例撤回接口 `46.5ms`、**`216.9ms`** 停发（`1,239+28,761=30,000`，止损 **`95.87%`**）；热更新 **`18.1ms`** 失效，500 并发正常模板 DB 读 **`0` 次**、100 并发空模板回源 **`1` 次**；SETNX 防重提速 **4.3x** 且 **`0` 次 `DuplicateKeyException`** |
| **V4 容灾切流版** | `810e714` | 20 QPS 持续 55s，`T=8s` 注入 `VENDOR_A` 80% 报错 / 3000ms 慢响应，`T=26s` 恢复 | 1,081 / 1,082 | `20.09` / `20.13` | `61.2` / `51.8` | `389.6` / `339.7` | 80% 报错 **`<1s`** 跳闸 `OPEN`（`OPEN` 期零穿透，累计 `failedCount=19`=`14+5`），恢复后 `491ms` 自愈 `CLOSED`；3000ms 慢调用 `slowRate=80%~85%` 跳闸，恢复后 `426ms` 自愈；两组送达率均 **`100.00%`**（零 `40/45`） |
| **V5 攒批落库版（1 万同台对比）** | `b66d345` | `MSG_LOG_TOPIC` 攒批（100 条/500ms）+ `rewriteBatchedStatements=true`，50 并发 × 200 轮精确 10,000 条（vs V4 同步直写，`POOL=15`） | 10,000 | **`257.3`** (vs V4 `183.1`) | **`184.8`** (vs V4 `261.4`) | **`388.0`** (vs V4 `608.0`) | 发送端 QPS **`+40.5%`**、均值 **`-29.3%`**、P99 **`-36.2%`**；收敛 `119.39s → 75.16s`（**`-37.0%` / `1.59x`**，**`10,000/10,000` 100% 送达 `30`** vs V4 超 60s TTL 过期 `1,227` 条）；HikariCP 活跃峰值 **`15→2`**（均值 `12.83→0.75`，等待线程 **`51→0`**）；`Com_insert` **`10,000→154`（`-98.5%`）**、`Com_commit` **`10,000→306`（`-96.9%`）**、`ERROR/ALERT` **`1,227→0`** |
| **V5 高压压力（5 万条）** | `b66d345` | 同上（`delayMs=0, POOL=15`），200 并发 × 250 轮连续写入 50,000 条 | 50,000 | **`394.7`**（峰值 `564.3`） | `491.4` | `2,083.0` | 入口 `0%` 报错；HikariCP 活跃峰值 **`2/15`（等待 `0`）**，`Com_insert=636`（`-98.7%`），`Com_commit=1,115`（`-97.8%`），`Threads_running` 峰值 `4`，Swap 仅用 `9.8 MiB`；2C 下排队超 `60s` TTL 的消息按设计自动作废（`39,824` 条，送达 `10,176` 条） |
| **V5 乱序重放 & 5 分钟综合回归** | `b66d345` | 全栈能力联调（高低优 + 邮件 + 风控 + 熔断自愈 + 2 万撤回 + 热更新 + 3×5 次重放），300s 持续 40 QPS | 11,945 (+20,000 群发) | `40.02` | **`15.99`**（P50 **`4.0`**） | `308.6` | `0.00%` 报错、`0 ERROR/ALERT`；常规短信 `8,958/8,958` 及邮件 `1,494/1,494` **100% 送达**；2 万群发撤回 **`122+19,878=20,000`** 精确守恒（止损 **`99.39%`**）；乱序与 3×5 次重放零回退零脏写；HikariCP 活跃峰值 **`1/15`**（均值 `0.16`），4 消费组 `Diff=0` |

> **云端 2C4G 关键发现**：在受限的 `HIKARI_MAX_POOL=15` 连接池下，V5 攒批落库收益更具决定性——V4 同步直写仅 1 万条即打满连接池（`15/15`、峰值 `51` 线程排队）并引发 `1,227` 条验证码超 `60s` TTL 过期，而 V5 将活跃连接压低至峰值 `2/15`（零排队），实现 `10,000/10,000` 准时送达。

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
│       ├── admin/                   # /api/v1/admin/** 管理端 JWT 鉴权、查询聚合、手动对账与演练代理
│       ├── batch/                   # 人群包流式解析、任务状态存储与 Caffeine 撤回检测
│       ├── chain/                   # 发送责任链（参数 / 防重 / 模板 / DFA&计费 / 黑名单 / 入队）
│       ├── channel/                 # 渠道策略路由器与 SMS / EMAIL 发送实现
│       ├── client/                  # HttpClient 5 独立连接池、VendorClient 与 Resilience4j 网关
│       ├── config/                  # 连接池、RocketMQ、日志总线、管理端鉴权与线程池配置
│       ├── controller/              # REST 接口层
│       ├── mapper/                  # MyBatis-Plus Mapper 与原子状态更新 SQL
│       ├── mq/                      # 事务/异步投递、Redis 抢占锁、消费者与 LitePull 归档器
│       ├── risk/                    # DFA 敏感词前缀树与短信计费段数计算器
│       └── service/                 # 模板多级缓存、群发、回执、攒批归档、单向状态机与对账扫尾
├── mock-vendor/                     # 模拟外部多通道供应商服务（端口 8081）
│   └── src/main/java/com/notifyhub/mock/
│       ├── controller/              # VENDOR_A / VENDOR_B 收单、查单、故障注入、回执重放接口
│       └── service/                 # 独立幂等表防双发、延迟/失败注入与异步/并发回执推送
└── notify-console/                  # 前端运营管控与容灾演练台（React 19 + TS + Vite + Nginx）
    ├── Dockerfile / nginx.conf      # 多阶段构建（nginx:1.27-alpine 反代 /api/*，client_max_body_size 100m）
    └── src/                         # 监控概览、模板、发信调试、群发撤回、发送流水、风控黑名单、Chaos Lab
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

> **管理端接口域**：面向 `notify-console` 的查询分页、大盘聚合、单条手动对账（`POST /api/v1/admin/messages/{messageId}/reconcile`）、群发双阶段收敛、风控在线试测与演练代理统一收口于 `/api/v1/admin/**`（受轻量 JWT 拦截器保护，原 `/api/v1/**` 接口语义零改动）。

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
# 运行全部单元测试与集成测试（notify-core 244 + mock-vendor 49）并打包
mvn package
```

### 3. 启动后端双服务与前端控制台

```bash
# 先启动模拟供应商（8081），再启动中台主服务（8080）
java -jar mock-vendor/target/mock-vendor-0.0.1-SNAPSHOT.jar &
java -jar notify-core/target/notify-core-0.0.1-SNAPSHOT.jar &

# 可选：启动前端运营与演练台（默认账号 admin / admin123，访问 http://localhost:5173）
cd notify-console && npm install && npm run dev

# 发送一条高优验证码短信
curl -s -X POST http://localhost:8080/api/v1/messages/send \
  -H 'Content-Type: application/json' \
  -d '{"bizId":"demo_001","templateCode":"SMS_LOGIN_OTP","receiver":"13800138000","params":{"code":"123456"}}'

# 等待 1s 后查单（预期 status=30 已送达，vendorCode=VENDOR_A）
curl -s http://localhost:8080/api/v1/messages/<返回的messageId>
```

### 4. 压测与故障演练复现
V1 慢通道阻塞/雪崩、V2 隔离抗积压与连接池容量扫描、V4 故障熔断切流自愈、V5 乱序重放、V4 vs V5 5 万条写库对比以及 5 分钟全链路综合回归的完整命令均整理在 [jmeter/README.md](jmeter/README.md)。
