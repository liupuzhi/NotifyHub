# V1 基线压测（JMeter）

脚本：`v1_baseline.jmx`，全部参数通过 `-J` 传入，无需改脚本即可复现各场景。

## 前置

```bash
# 1. 启动服务（先 mock-vendor 8081，再 notify-core 8080）
java -jar mock-vendor/target/mock-vendor-0.0.1-SNAPSHOT.jar
java -jar notify-core/target/notify-core-0.0.1-SNAPSHOT.jar

# 2. 清理流水表，避免上一轮数据干扰统计
mysql -uroot -p807523 -e "truncate table notify_hub.msg_record"

# 3. 调整供应商故障注入配置（按场景选择）
curl -s -X POST http://localhost:8081/mock/config \
  -H 'Content-Type: application/json' \
  -d '{"vendorCode":"VENDOR_A","delayMs":500,"failRate":0.0,"callbackDelayMs":200,"callbackFailRate":0.0}'
```

## 三组基线场景

```bash
# ① 慢通道阻塞：VENDOR_A delayMs=500，200 并发
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
  -Jscenario=slow -JassertMode=success \
  -l jmeter/results_v1_slow.jtl -e -o jmeter/report_v1_slow

# ② 故障雪崩：VENDOR_A delayMs=3000 failRate=0.8（先调 /mock/config），200 并发
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
  -Jscenario=fault -JassertMode=success \
  -l jmeter/results_v1_fault.jtl -e -o jmeter/report_v1_fault

# ③ 并发重放：同一 bizId 50 并发单轮
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=50 -Jramp=0 -JcontinueForever=false -Jloops=1 \
  -Jduration=30 -Jscenario=fixed -JbizId=v1_replay_once50 -JassertMode=replay \
  -l jmeter/results_v1_replay50.jtl -e -o jmeter/report_v1_replay50
```

## 参数说明

| 参数 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `threads` | 200 | 并发线程数 |
| `ramp` | 5 | 加压时间（秒） |
| `duration` | 45 | 持续压测时长（秒） |
| `scenario` | slow | 写入 bizId 的场景标识，`fixed` 表示所有请求复用同一 `bizId`（并发重放） |
| `bizId` | `v1_replay_fixed` | `scenario=fixed` 时使用的固定 `bizId` |
| `assertMode` | `success` | `success` 要求业务码为 0；`replay` 额外允许 `4005`（重复 bizId） |
| `continueForever` | true | 是否无限循环直到达到 `duration`；`false` 配 `loops` 跑固定轮次 |

## 实测结果（2026-12-03）

| 场景 | 样本数 | QPS | 平均耗时 | P99 | 错误率 |
| :--- | ---: | ---: | ---: | ---: | ---: |
| 慢通道 200 并发 | 16445 | 365.9 | 543ms | 750ms | 0% |
| 慢通道 500 并发 | 17288 | 378.0 | 1302ms | 1794ms | 0% |
| 慢通道 1000 并发 | 17996 | 383.7 | 2531ms | 2725ms | 0% |
| 故障雪崩 200 并发 | 3000 | 64.3 | 3052ms | 3236ms | 79.37% |
| 并发重放 50 并发单轮（计划书口径） | 50 | — | 49ms | 134ms | 1 成功 / 49 冲突 |
| 并发重放 50 并发循环 10s（加压对照） | 16425 | 1635.0 | 27ms | — | 1 成功 / 16424 冲突 |

> `results_*.jtl` 原始明细已加入 `.gitignore`，HTML 报告 `report_*/index.html` 作为基线证据留存。

---

# V2 压测（2.3 验收）

脚本：`v1_baseline.jmx`（复用，`-Jscenario` 区分批次）、`backlog_injector.jmx`（低优积压注入）。

## ① 同步响应对比

```bash
# VENDOR_A 延迟 500ms
curl -s -X POST http://localhost:8081/mock/config -H 'Content-Type: application/json' \
  -d '{"vendorCode":"VENDOR_A","delayMs":500,"failRate":0.0}'

# 200 并发（与 V1 同口径）
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
  -Jscenario=v2sync -JassertMode=success \
  -l jmeter/results_v2_sync.jtl -e -o jmeter/report_v2_sync

# 50 并发（贴近无排队真实入口耗时）
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=50 -Jramp=0 -Jduration=30 \
  -Jscenario=v2sync50 -JassertMode=success \
  -l jmeter/results_v2_sync50.jtl -e -o jmeter/report_v2_sync50

# 调大 DB 连接池后再压（定位瓶颈用）
java -jar notify-core/target/notify-core-0.0.1-SNAPSHOT.jar \
  --notify.mq.consumers-enabled=false --spring.datasource.hikari.maximum-pool-size=50
jmeter -n -t jmeter/v1_baseline.jmx -Jthreads=200 -Jramp=0 -Jduration=45 \
  -Jscenario=hikari50 -JassertMode=success \
  -l jmeter/results_v2_hikari50.jtl -e -o jmeter/report_v2_hikari50
```

**实测**：V1 200 并发 `365.9 QPS / 543ms`；V2 50 并发 `1463.9 QPS / 34ms`；池 50 后 200 并发 `3882.3 QPS / 50ms`。

## ② 物理隔离抗积压

```bash
# 先注入低优积压（需存在 SMS_MARKETING_LOW 模板，priority=2）
jmeter -n -t jmeter/backlog_injector.jmx -Jthreads=100 -Jramp=0 -Jduration=45 \
  -l jmeter/results_backlog.jtl -e -o jmeter/report_backlog

# 确认积压（Diff 合计应达 5 万以上）
podman exec rocketmq-broker sh mqadmin consumerProgress \
  -n rocketmq-namesrv:9876 -g notify-core-sms-low-group

# 积压中逐条发高优验证码
for i in $(seq 1 10); do
  curl -s -o /dev/null -X POST http://localhost:8080/api/v1/messages/send \
    -H 'Content-Type: application/json' \
    -d "{\"bizId\":\"sig_$(date +%s%N)_$i\",\"templateCode\":\"SMS_LOGIN_OTP\",\"receiver\":\"13800138000\",\"params\":{\"code\":\"9$i\"}}"
  sleep 0.8
done
```

**实测**：低优积压 7 万条期间，高优 10 条全部 `30 已送达`，端到端 P50 = 1.0s（含 0.5s 供应商延迟），零队头阻塞。

## ③ DFA 与计费护栏

三项拦截均不入库，直接返回错误码：

| 场景 | 响应 |
| :--- | :--- |
| 正文含「赌博」 | `4007 触发敏感词拦截: 赌博` |
| 模板 `${name}` 缺参数 | `4004 模板占位符参数缺失: name` |
| 205 字（4 条 > 上限 3） | `4010 短信预计计费条数 4 超出上限 3` |

DFA 单次扫描基准（10 词词库，20 万次循环）：命中 12 字 `0.11μs`、未命中 24 字 `0.17μs`、未命中 200 字 `0.65μs`。

## 踩坑记录

压测前务必清空 **MQ 主题与消费组**，否则上一轮遗留消息会混入：

```bash
for t in MSG_SMS_HIGH_TOPIC MSG_SMS_LOW_TOPIC MSG_EMAIL_TOPIC; do
  podman exec rocketmq-broker sh mqadmin deleteTopic -n rocketmq-namesrv:9876 -c DefaultCluster -t $t
done
for g in notify-core-sms-high-group notify-core-sms-low-group notify-core-email-group; do
  podman exec rocketmq-broker sh mqadmin deleteSubGroup -n rocketmq-namesrv:9876 -c DefaultCluster -g $g
done
```

不清会导致旧消息对应的 `msg_record` 已被 truncate，消费时报 `消息流水不存在`，且高优队列被旧数据占满、新验证码排在其后。
