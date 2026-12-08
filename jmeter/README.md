# NotifyHub 压测指南（JMeter）

本目录存放 V1 / V2 压测脚本与复现说明，全部参数通过 `-J` 传入，无需修改 `.jmx`。

| 脚本 | 用途 | 常用 `-J` 参数（默认值） |
| :--- | :--- | :--- |
| `v1_baseline.jmx` | 通用发送压测（慢通道 / 故障雪崩 / 并发重放 / 连接池扫描） | `threads(200)`、`ramp(5)`、`duration(45)`、`scenario(slow)`、`bizId(v1_replay_fixed)`、`assertMode(success\|replay)`、`continueForever(true)`、`loops` |
| `backlog_injector.jmx` | 低优队列积压注入（固定发送 `SMS_MARKETING_LOW`） | `threads(50)`、`ramp(0)`、`duration(30)` |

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
