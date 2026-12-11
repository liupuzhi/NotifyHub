# NotifyHub 压测指南（JMeter）

本目录存放 V1 / V2 / V4 压测脚本与复现说明，全部参数通过 `-J` 传入，无需修改 `.jmx`。

| 脚本 | 用途 | 常用 `-J` 参数（默认值） |
| :--- | :--- | :--- |
| `v1_baseline.jmx` | 通用发送压测（慢通道 / 故障雪崩 / 并发重放 / 连接池扫描） | `threads(200)`、`ramp(5)`、`duration(45)`、`scenario(slow)`、`bizId(v1_replay_fixed)`、`assertMode(success\|replay)`、`continueForever(true)`、`loops` |
| `backlog_injector.jmx` | 低优队列积压注入（固定发送 `SMS_MARKETING_LOW`） | `threads(50)`、`ramp(0)`、`duration(30)` |
| `v4_failover.jmx` | V4 恒定 QPS 故障切流与自愈演练（含 `ConstantThroughputTimer`） | `threads(10)`、`ramp(1)`、`duration(55)`、`throughputPerMin(1200)`、`scenario(v4fault)` |

- `scenario=fixed` 时所有线程复用同一 `bizId`（用于并发重放）；`assertMode=replay` 额外放行业务码 `4005`。
- 原始明细 `jmeter/*.jtl` 与 HTML 报告 `jmeter/report_*/` 已加入 `.gitignore`，仅作本地基线证据留存。

---

## 一、压测前准备

```bash
# 1. 启动服务（先 mock-vendor 8081，再 notify-core 8080；V2 需先启动 RocketMQ）
podman start rocketmq-namesrv rocketmq-broker
java -jar mock-vendor/target/mock-vendor-0.0.1-SNAPSHOT.jar
java -jar notify-core/target/notify-core-0.0.1-SNAPSHOT.jar

# 2. 清理历史数据（流水表 + 供应商侧幂等表）
mysql -uroot -p807523 -e "TRUNCATE TABLE notify_hub.msg_record;"
curl -s -X POST http://localhost:8081/mock/idempotency/reset

# 3. V2 压测前务必清空 MQ 主题与消费组，防止上一轮残留消息污染队列
for t in MSG_SMS_HIGH_TOPIC MSG_SMS_LOW_TOPIC MSG_EMAIL_TOPIC; do
  podman exec rocketmq-broker sh mqadmin deleteTopic -n rocketmq-namesrv:9876 -c DefaultCluster -t "$t"
done
for g in notify-core-sms-high-group notify-core-sms-low-group notify-core-email-group; do
  podman exec rocketmq-broker sh mqadmin deleteSubGroup -n rocketmq-namesrv:9876 -c DefaultCluster -g "$g"
done

# 4. 配置 mock-vendor（按具体场景调整）
curl -s -X POST http://localhost:8081/mock/config \
  -H 'Content-Type: application/json' \
  -d '{"vendorCode":"VENDOR_A","delayMs":500,"failRate":0.0,"callbackDelayMs":200,"callbackFailRate":0.0}'
```

> **踩坑提示**：
> - 未清 MQ 主题会导致上一轮残留消息在 `TRUNCATE msg_record` 后被重新消费，触发大量「消息流水不存在」且堵塞高优队列。
> - 本机 14G 内存下若 RocketMQ Broker 堆过大（默认约 3.8G），会与 MySQL 争抢内存并推高 load；做 DB 极限压测建议将 Broker 调至 `-Xmx1g`。

---

## 二、V1 基线压测

### 复现命令

```bash
# 1. 慢通道阻塞（VENDOR_A delayMs=500，可调 threads=200/500/1000）
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
  -Jscenario=slow -JassertMode=success \
  -l jmeter/results_v1_slow.jtl -e -o jmeter/report_v1_slow

# 2. 故障雪崩（先将 VENDOR_A 设为 delayMs=3000, failRate=0.8）
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
  -Jscenario=fault -JassertMode=success \
  -l jmeter/results_v1_fault.jtl -e -o jmeter/report_v1_fault

# 3. 并发重放（同 bizId 50 并发单轮）
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=50 -Jramp=0 -JcontinueForever=false -Jloops=1 \
  -Jduration=30 -Jscenario=fixed -JbizId=v1_replay_once50 -JassertMode=replay \
  -l jmeter/results_v1_replay50.jtl -e -o jmeter/report_v1_replay50

# 4. V1 连接池反证（检出 V1 提交 5e2b986，以池 50 启动复测慢通道）
git worktree add /tmp/v1-baseline 5e2b986 && (cd /tmp/v1-baseline && mvn -q -DskipTests package)
java -jar /tmp/v1-baseline/notify-core/target/notify-core-0.0.1-SNAPSHOT.jar \
  --spring.datasource.hikari.maximum-pool-size=50
```

### 实测结果（12 核 / 14G，MySQL 8.0.44，JMeter 5.6.3）

| 场景 | 样本数 | QPS | 平均耗时 | P99 | 错误率 / 结论 |
| :--- | ---: | ---: | ---: | ---: | :--- |
| 慢通道 200 并发（默认池 10） | 16445 | 365.9 | 543ms | 750ms | 0%，Tomcat 200 线程占满 |
| 慢通道 500 并发（默认池 10） | 17288 | 378.0 | 1302ms | 1794ms | 0%，耗时线性劣化 |
| 慢通道 1000 并发（默认池 10） | 17996 | 383.7 | 2531ms | 2725ms | 0%，QPS 锁死在 ~380 |
| 慢通道 200 并发（池 50 反证） | 16250 | 362.1 | 541ms | 1214ms | 扩容无效（`Threads_connected=51`），瓶颈不在 DB |
| 故障雪崩 200 并发 | 3000 | 64.3 | 3052ms | 3236ms | 79.37%（2381 条落 `40`），故障 1:1 雪崩 |
| 并发重放 50 并发单轮 | 50 | — | 49ms | 134ms | 1 成功 / 49 撞 `uk_biz_id` |
| 并发重放 50 并发持续 10s | 16425 | 1635.0 | 27ms | — | 1 成功 / 16424 撞 `uk_biz_id` |

---

## 三、V2 异步化与隔离压测

### 1. 入口同步响应与 HikariCP 连接池扫描

```bash
# 同口径 200 并发 & 低排队 50 并发（VENDOR_A delayMs=500）
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
  -Jscenario=v2sync -JassertMode=success \
  -l jmeter/results_v2_sync.jtl -e -o jmeter/report_v2_sync

jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=50 -Jramp=0 -Jduration=30 \
  -Jscenario=v2sync50 -JassertMode=success \
  -l jmeter/results_v2_sync50.jtl -e -o jmeter/report_v2_sync50

# 连接池容量扫描（关闭消费者排除干扰，依次测 5 / 10 / 20 / 30 / 50 / 80 / 120）
for SIZE in 5 10 20 30 50 80 120; do
  pkill -f 'notify-core-0.0.1-SNAPSHOT.jar'; sleep 2
  java -jar notify-core/target/notify-core-0.0.1-SNAPSHOT.jar \
    --notify.mq.consumers-enabled=false \
    --spring.datasource.hikari.maximum-pool-size="$SIZE" &
  # 等待 8080 端口就绪后执行：
  jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
    -Jscenario="pool$SIZE" -JassertMode=success \
    -l "jmeter/results_pool_${SIZE}.jtl" -e -o "jmeter/report_pool_${SIZE}"
done
```

**入口对比**：V1 200 并发 `365.9 QPS / 543ms` → V2 50 并发 `1463.9 QPS / 34ms`（单请求 `5 ~ 7ms`）；池 30 达 `3300 QPS / 59ms`（`9.0x`），池 50 达 `3882 ~ 4133 QPS / 47 ~ 50ms`（`10.6x+`）。

**连接池容量扫描（200 并发 45s，关闭消费者）**：

| 池大小 | 样本数 | QPS | 相对增益 | 平均 | P50 | P95 | P99 |
| :---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 5 | 36661 | 822 | — | 242ms | 223ms | 399ms | 644ms |
| 10 | 65523 | 1472 | +79% | 135ms | 123ms | 239ms | 366ms |
| 20 | 111928 | 2518 | +71% | 79ms | 68ms | 152ms | 220ms |
| **30（定值）** | **146500** | **3300** | **+31%** | **59ms** | **51ms** | **115ms** | **166ms** |
| 50 | 182840 | 4133 | +25% | 47ms | 39ms | 98ms | 148ms |
| 80 | 194299 | 4376 | +6% | 45ms | 38ms | 84ms | 149ms |
| 120 | 204356 | 4597 | +5% | 43ms | 36ms | 83ms | 135ms |

### 2. 高低优物理隔离抗积压

```bash
# 1. 注入低优积压（需预置 priority=2 的 SMS_MARKETING_LOW 模板）
jmeter -n -t jmeter/backlog_injector.jmx -Jthreads=100 -Jramp=0 -Jduration=45 \
  -l jmeter/results_backlog.jtl -e -o jmeter/report_backlog

# 2. 确认积压量（Diff 合计应达 5 万以上）
podman exec rocketmq-broker sh mqadmin consumerProgress \
  -n rocketmq-namesrv:9876 -g notify-core-sms-low-group

# 3. 积压期间逐条发送 10 条高优验证码
for i in $(seq 1 10); do
  curl -s -o /dev/null -X POST http://localhost:8080/api/v1/messages/send \
    -H 'Content-Type: application/json' \
    -d "{\"bizId\":\"sig_$(date +%s%N)_$i\",\"templateCode\":\"SMS_LOGIN_OTP\",\"receiver\":\"13800138000\",\"params\":{\"code\":\"9$i\"}}"
  sleep 0.8
done
```

**实测**：低优积压约 `7 万` 条（低优消费速率约 `8 TPS`）期间，10 条高优验证码全部 `30 已送达`，端到端 `P50 = 1.0s`（含 `0.5s` 供应商延迟），零队头阻塞。

### 3. DFA 敏感词与计费护栏基准

三类拦截均在责任链前置拒绝、不写 `msg_record`：
- 敏感词命中（含「赌博」）：`4007 触发敏感词拦截: 赌博`
- 占位符缺失 / 残留：`4004 模板占位符参数缺失`
- 计费超限（205 字预估 4 条 > 上限 3）：`4010 短信预计计费条数 4 超出上限 3`
- DFA 扫描均值（10 词词库，20 万次循环）：命中 12 字 `0.11 μs`、未命中 24 字 `0.17 μs`、未命中 200 字 `0.65 μs`。

---

## 四、V4 外部容灾切流与自愈演练

### 复现命令

```bash
# 1. 初始化双供应商为健康态（delayMs=50, failRate=0, callbackDelayMs=100）
curl -s -X POST http://localhost:8081/mock/config -H 'Content-Type: application/json' \
  -d '{"vendorCode":"VENDOR_A","delayMs":50,"failRate":0,"callbackDelayMs":100,"callbackFailRate":0}'
curl -s -X POST http://localhost:8081/mock/config -H 'Content-Type: application/json' \
  -d '{"vendorCode":"VENDOR_B","delayMs":50,"failRate":0,"callbackDelayMs":100,"callbackFailRate":0}'

# 2. 启动 20 QPS（1200/min）持续 55s 压测（后台运行或另开终端）
jmeter -n -t jmeter/v4_failover.jmx -Jthreads=10 -Jramp=1 -Jduration=55 \
  -JthroughputPerMin=1200 -Jscenario=fault_demo \
  -l jmeter/results_v4_fault.jtl -e -o jmeter/report_v4_fault

# 3. 演练中途（T=8s）注入 VENDOR_A 80% 报错（或改 delayMs=3000 演练慢调用熔断）
curl -s -X POST http://localhost:8081/mock/config -H 'Content-Type: application/json' \
  -d '{"vendorCode":"VENDOR_A","delayMs":50,"failRate":0.8}'

# 4. 每秒观测熔断器状态面板与通道统计计数
watch -n 1 'curl -s http://localhost:8080/api/v1/monitor/circuit-breakers'

# 5. 等待 >15s 后（T=26s）恢复 VENDOR_A，观察 OPEN → HALF_OPEN（5 次探测）→ CLOSED 自动自愈
curl -s -X POST http://localhost:8081/mock/config -H 'Content-Type: application/json' \
  -d '{"vendorCode":"VENDOR_A","delayMs":50,"failRate":0.0}'

# 6. 压测结束等待回执落盘后核对 MySQL 流水守恒
mysql -uroot -p807523 notify_hub -e \
  "SELECT status, vendor_code, COUNT(*) FROM msg_record WHERE biz_id LIKE 'v4_fault_demo_%' GROUP BY status, vendor_code;"
```

### 实测结果（2026-12-11，20 QPS 持续 55s，T=8s 注入故障，T=26s 恢复）

| 场景 | 样本数 | 入口 QPS | 平均 | P50 | P95 | P99 | `VENDOR_A` 送达 / 失败 | `VENDOR_B` 送达 / 失败 | 核心验证结论 |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | :---: | :---: | :--- |
| 80% 报错切流 + 自愈 | 1092 | 20.08 | 18.9ms | 12ms | 21ms | 142ms | 463 / 19 | 629 / 0 | <1s 跳闸 `OPEN`（`failRate=70%`）；未恢复 `HALF_OPEN` 5 次探测失败 `492ms` 重回 `OPEN`；恢复后 `494ms` 5 探测成功回切 `CLOSED`；全周期 `1092/1092`（**100%**）落 `30` |
| 3000ms 慢调用切流 + 自愈 | 1097 | 20.18 | 10.6ms | 8ms | 11ms | 143ms | 692 / 0 | 405 / 0 | 两轮 8 线程慢调用推至 `slowRate=80%` 跳闸 `OPEN`，`1.5s` 内经 `VENDOR_B` 排空积压 `103` 条；15s 冷却到期 `166ms` 5 探测自愈 `CLOSED`；全周期 `1097/1097`（**100%**）落 `30` |
