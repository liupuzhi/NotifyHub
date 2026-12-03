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
