#!/usr/bin/env node
/**
 * NotifyHub 发送消息审阅工作台 — 只读脱敏证据快照导出脚本
 *
 * 仅执行只读 SELECT 与日志文件读取，严禁任何数据库写入或业务接口触发。
 * 导出结果写入 notify-console/src/workbench/message-send/data/localSnapshot.json，
 * 所有手机号、邮箱、验证码与敏感凭据在落盘前统一脱敏。
 */

import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const CONSOLE_ROOT = path.resolve(__dirname, '../..')
const REPO_ROOT = path.resolve(CONSOLE_ROOT, '..')
const OUTPUT_PATH = path.join(
  CONSOLE_ROOT,
  'src/workbench/message-send/data/localSnapshot.json'
)

const CORE_LOG_PATH = path.join(REPO_ROOT, 'logs/notify-core.log')
const VENDOR_LOG_PATH = path.join(REPO_ROOT, 'logs/mock-vendor.log')
const APP_YML_PATH = path.join(REPO_ROOT, 'notify-core/src/main/resources/application.yml')

function readLocalDbDefaults() {
  const defaults = {
    host: process.env.NOTIFY_DB_HOST || '127.0.0.1',
    port: process.env.NOTIFY_DB_PORT || '3306',
    user: process.env.NOTIFY_DB_USER || 'root',
    password: process.env.NOTIFY_DB_PASSWORD || '',
  }
  if (!defaults.password && fs.existsSync(APP_YML_PATH)) {
    const yml = fs.readFileSync(APP_YML_PATH, 'utf8')
    const dsSection = yml.match(/datasource:[\s\S]*?(?=\n\S|$)/)
    if (dsSection) {
      const pwMatch = dsSection[0].match(/password:\s*([^\s#]+)/)
      if (pwMatch) defaults.password = pwMatch[1].replace(/^['"]|['"]$/g, '')
    }
  }
  return defaults
}

function queryMysqlTsv(sql) {
  const db = readLocalDbDefaults()
  const args = [
    '-h',
    db.host,
    '-P',
    String(db.port),
    '-u',
    db.user,
    '--batch',
    '--raw',
    '--default-character-set=utf8mb4',
    '-e',
    sql,
  ]
  const env = { ...process.env }
  if (db.password) {
    env.MYSQL_PWD = db.password
  }
  const stdout = execFileSync('mysql', args, {
    encoding: 'utf8',
    env,
    maxBuffer: 16 * 1024 * 1024,
  })
  const lines = stdout.split(/\r?\n/).filter((l) => l.length > 0)
  if (lines.length === 0) return []
  const headers = lines[0].split('\t')
  return lines.slice(1).map((line) => {
    const cols = line.split('\t')
    const row = {}
    headers.forEach((h, idx) => {
      const val = cols[idx]
      row[h] = val === 'NULL' || val === undefined ? null : val
    })
    return row
  })
}

function maskPhone(val) {
  return val.replace(/\b(1[3-9]\d)\d{4}(\d{4})\b/g, '$1****$2')
}

function maskEmail(val) {
  return val.replace(/\b([A-Za-z0-9._%+-])([A-Za-z0-9._%+-]*)(@[A-Za-z0-9.-]+\.[A-Za-z]{2,})\b/g, '$1***$3')
}

function maskOtp(val) {
  return val.replace(/(验证码(?:是|为)?\s*[:：]?\s*)(\d{4,8})/g, '$1******')
}

function sanitizeText(raw) {
  if (raw == null) return null
  return maskOtp(maskEmail(maskPhone(String(raw))))
}

function maskReceiver(raw) {
  if (!raw) return '—'
  if (raw.includes('@')) return maskEmail(raw)
  if (/^1[3-9]\d{9}$/.test(raw)) return `${raw.slice(0, 3)}****${raw.slice(7)}`
  if (raw.length <= 4) return '****'
  return `${raw.slice(0, 2)}****${raw.slice(-2)}`
}

function parseLogFile(filePath, sourceName) {
  if (!fs.existsSync(filePath)) return []
  const text = fs.readFileSync(filePath, 'utf8')
  const entries = []
  const lineRe =
    /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}[+-]\d{2}:\d{2})\s+(INFO|WARN|ERROR|DEBUG)\s+\d+\s+---\s+\[[^\]]+\]\s+\[([^\]]+)\]\s+(\S+)\s+:\s+(.*)$/
  const lines = text.split(/\r?\n/)
  lines.forEach((line, idx) => {
    const m = line.match(lineRe)
    if (!m) return
    entries.push({
      source: sourceName,
      lineNo: idx + 1,
      timestamp: m[1],
      level: m[2],
      thread: m[3],
      logger: m[4],
      message: sanitizeText(m[5]),
    })
  })
  return entries
}

function getGitCommit() {
  try {
    return execFileSync('git', ['-C', REPO_ROOT, 'rev-parse', '--short', 'HEAD'], {
      encoding: 'utf8',
    }).trim()
  } catch {
    return 'unknown'
  }
}

const CURATED_RUN_SPECS = [
  {
    runId: 'MSG_857fe4a93fd246d2be77453297400644',
    messageId: 'MSG_857fe4a93fd246d2be77453297400644',
    bizId: 'CHAOS_F3_OTP_bd7e8faf',
    title: '高优验证码跳过黑名单并经 VENDOR_A 送达',
    category: 'normal',
    primaryLineId: 'single-send',
    relatedQuestions: ['RQ-4'],
    summary:
      '同一黑名单接收人（138****4006）触发高优 SMS_LOGIN_OTP，第 5 关依据 skip-high-priority=true 放行，经主通道 VENDOR_A 送达并收敛至 30。',
  },
  {
    runId: 'INTERCEPT_CHAOS_F3_PROMO_bd7e8faf',
    messageId: null,
    bizId: 'CHAOS_F3_PROMO_bd7e8faf',
    title: '同黑名单号发低优营销在第 5 关被拦截（零落库）',
    category: 'intercepted',
    primaryLineId: 'single-send',
    relatedQuestions: ['RQ-4'],
    summary:
      '与上一条同接收人但为低优营销短信，第 5 关 BlacklistHandler 拒绝（4006），回溯释放第 2 关 SETNX 防重键，不写 msg_record 与 MQ。',
  },
  {
    runId: 'MSG_6786cf7a775347c091d7a0653f1e2e77',
    messageId: 'MSG_6786cf7a775347c091d7a0653f1e2e77',
    bizId: 'CHAOS_F6_IDEM_a6f9ceb9',
    title: '同 bizId 并发重放：首次送达 + 第二次命中 SETNX 防重',
    category: 'normal',
    primaryLineId: 'single-send',
    relatedQuestions: ['RQ-4'],
    summary:
      '首次请求抢占 notify:idem:{bizId} 并正常送达（30）；4ms 后同 bizId 重放直接被第 2 关 IdempotencyHandler 以 4005 拦截，未穿透 MySQL 唯一索引。',
  },
  {
    runId: 'MSG_df8e63221e2f49e99619169c33867d62',
    messageId: 'MSG_df8e63221e2f49e99619169c33867d62',
    bizId: 'CHAOS_F1_f3042583_26',
    title: 'VENDOR_A 返回 HTTP 500 → 单次降级切流 VENDOR_B 送达',
    category: 'failover',
    primaryLineId: 'failover-dispatch',
    relatedQuestions: ['RQ-5'],
    summary:
      '熔断器尚未跳闸（CLOSED），实际调用 VENDOR_A 并收到 HTTP 500（5001 确定未送达），fallbackToVendorB 切流 VENDOR_B 成功送达（30）。',
  },
  {
    runId: 'MSG_68a631fe447548b99720d443aeaa3d44',
    messageId: 'MSG_68a631fe447548b99720d443aeaa3d44',
    bizId: 'CHAOS_F1_f3042583_12',
    title: 'vendorA 熔断器 OPEN → 零穿透快速切流 VENDOR_B 送达',
    category: 'failover',
    primaryLineId: 'failover-dispatch',
    relatedQuestions: ['RQ-5'],
    summary:
      '表象与上条完全一致（均为 30 + VENDOR_B），但日志证实 vendorA 已 OPEN，抛出 CallNotPermittedException 零穿透主通道，3ms 内直切 VENDOR_B。',
  },
  {
    runId: 'MSG_e31fccf21b524337a1714245b9fe74dd',
    messageId: 'MSG_e31fccf21b524337a1714245b9fe74dd',
    bizId: 'TASK_66de9cbc506c438a8129d231e19b2a7b_1001',
    title: '群发低优遇 HALF_OPEN 探测限流 → 快速切流 VENDOR_B 送达',
    category: 'failover',
    primaryLineId: 'failover-dispatch',
    relatedQuestions: ['RQ-5'],
    summary:
      '冷却 15s 进入 HALF_OPEN 后，5 个探测名额占满，群发分片内该消息被熔断器快速拒绝并直切 VENDOR_B；52ms 后探测成功熔断器自愈 CLOSED。',
  },
  {
    runId: 'MSG_7aca172c3a7548679f7e2ee3aa425394',
    messageId: 'MSG_7aca172c3a7548679f7e2ee3aa425394',
    bizId: 'CHAOS_F2_TIMEOUT_4e3ef6ea_1',
    title: 'VENDOR_A 5000ms 读超时 → 禁切流落 45（供应商已受理 PENDING）',
    category: 'anomaly',
    primaryLineId: 'failover-dispatch',
    relatedQuestions: ['RQ-3'],
    summary:
      '主通道读超时触发 5003，网关严禁盲切 VENDOR_B 且消费端不重投，中台落 45；核对 mock_vendor 幂等表证实 VENDOR_A 实际已受理（PENDING），禁切流成功防止双发。',
  },
  {
    runId: 'MSG_67c2278275474804a6e78b90195a62eb',
    messageId: 'MSG_67c2278275474804a6e78b90195a62eb',
    bizId: 'TASK_66de9cbc506c438a8129d231e19b2a7b_1217',
    title: '【跨源分歧】中台停在 10，供应商已送达且回执 Connection refused',
    category: 'divergence',
    primaryLineId: 'callback-logbus',
    relatedQuestions: ['RQ-1', 'RQ-2'],
    summary:
      'V5 不落 15 发送中；停机前外发 VENDOR_A 成功，但 20 事件未刷盘且回执因停机 Connection refused。中台流水停在 10（无 vendorCode），与供应商侧 DELIVERED 明显分歧。',
  },
  {
    runId: 'MSG_a805412b813d4687a662ee6334a69423',
    messageId: 'MSG_a805412b813d4687a662ee6334a69423',
    bizId: 'TASK_66de9cbc506c438a8129d231e19b2a7b_613',
    title: '【对照样本】同为中台 10，Redis 抢占中断，供应商确无记录',
    category: 'divergence',
    primaryLineId: 'self-heal-reconcile',
    relatedQuestions: ['RQ-1'],
    summary:
      '在 msg_record 中与 MSG_67c22782 完全同形（status=10, vendorCode=NULL），但日志与供应商幂等表证实它在 Redis tryClaim 阶段中断、从未调用供应商，可安全补投。',
  },
  {
    runId: 'MSG_66966ecb01d84c07a1cf6febe432df00',
    messageId: 'MSG_66966ecb01d84c07a1cf6febe432df00',
    bizId: 'TASK_66de9cbc506c438a8129d231e19b2a7b_1216',
    title: '【回执丢失】中台停在 20，供应商已送达但回执 Connection refused',
    category: 'divergence',
    primaryLineId: 'self-heal-reconcile',
    relatedQuestions: ['RQ-2'],
    summary:
      '20 通道已受理已刷盘，但 55ms 后供应商异步回调命中中台停机窗口报 Connection refused；中台停在 20，需依赖 DeliveryReconciler（180s 后主动查单）收敛至 30。',
  },
  {
    runId: 'MSG_2a07a2ab3e3b4f3a8fd7a2ec57d94363',
    messageId: 'MSG_2a07a2ab3e3b4f3a8fd7a2ec57d94363',
    bizId: 'v5reg_email_4777241318446_0',
    title: '邮件渠道直达 30（EMAIL_MOCK 立即送达，无异步回执）',
    category: 'normal',
    primaryLineId: 'single-send',
    relatedQuestions: [],
    summary:
      '经 MSG_EMAIL_TOPIC 由 EmailConsumer 消费，EmailChannelSender 返回 deliveredImmediately=true 直接上报 30 事件（不经 20 与回调）；无当前进程日志（历史压测数据）。',
  },
  {
    runId: 'MSG_fec5d7c44dfa437c84c322a7b96c9ef1',
    messageId: 'MSG_fec5d7c44dfa437c84c322a7b96c9ef1',
    bizId: 'TASK_ca4d97a47d1b4c87bd3566123842f038_501',
    title: '超期作废落 40 / 4012（消费前过期检查拦截，零外发）',
    category: 'anomaly',
    primaryLineId: 'self-heal-reconcile',
    relatedQuestions: ['RQ-4'],
    summary:
      'expire_time（12-13）早于消费入库时间（12-17），MessageDispatchExecutor 在外发前命中 task.isExpired 直接落 40 / 4012，不调用供应商，也不进入 40 后台重投。',
  },
  {
    runId: 'MSG_fd928582a1e74243b8b357a3dd8951ec',
    messageId: 'MSG_fd928582a1e74243b8b357a3dd8951ec',
    bizId: 'TASK_168e9717152b4cf1ab0a9272c2d8d265_19700',
    title: '群发消费前命中撤回标记落 40（errorCode=NULL，历史无任务表）',
    category: 'anomaly',
    primaryLineId: 'batch-send-cancel',
    relatedQuestions: ['RQ-4', 'RQ-7'],
    summary:
      'BatchDispatchProcessor 检测到 taskId 已撤回，直接上报 40 群发任务已撤回且清空 errorCode（防进入 40 重投）；同时演示证据缺口：msg_batch_task 表中无对应历史任务元数据。',
  },
]

function main() {
  const coreLogs = parseLogFile(CORE_LOG_PATH, 'notify-core.log')
  const vendorLogs = parseLogFile(VENDOR_LOG_PATH, 'mock-vendor.log')

  const globalBreakdown = queryMysqlTsv(`
    SELECT
      COALESCE(channel_type, 'UNKNOWN') AS channelType,
      COALESCE(priority, 0) AS priority,
      COALESCE(vendor_code, 'NONE') AS vendorCode,
      status,
      COALESCE(error_code, 0) AS errorCode,
      COUNT(*) AS cnt
    FROM notify_hub.msg_record
    GROUP BY channel_type, priority, vendor_code, status, error_code
    ORDER BY status, cnt DESC;
  `).map((r) => ({
    channelType: r.channelType,
    priority: Number(r.priority),
    vendorCode: r.vendorCode === 'NONE' ? null : r.vendorCode,
    status: Number(r.status),
    errorCode: Number(r.errorCode) === 0 ? null : Number(r.errorCode),
    count: Number(r.cnt),
  }))

  const totalMsgRecords = globalBreakdown.reduce((acc, r) => acc + r.count, 0)

  const vendorBreakdown = queryMysqlTsv(`
    SELECT vendor_code AS vendorCode, status, delivery_status AS deliveryStatus, COUNT(*) AS cnt
    FROM mock_vendor.vendor_idempotency
    GROUP BY vendor_code, status, delivery_status
    ORDER BY vendor_code, delivery_status;
  `).map((r) => ({
    vendorCode: r.vendorCode,
    status: Number(r.status),
    deliveryStatus: Number(r.deliveryStatus),
    count: Number(r.cnt),
  }))

  const templates = queryMysqlTsv(`
    SELECT template_code AS templateCode, channel_type AS channelType, priority, ttl_seconds AS ttlSeconds, content, status
    FROM notify_hub.msg_template
    ORDER BY id;
  `).map((t) => ({
    templateCode: t.templateCode,
    channelType: t.channelType,
    priority: Number(t.priority),
    ttlSeconds: t.ttlSeconds !== null ? Number(t.ttlSeconds) : null,
    content: sanitizeText(t.content),
    status: Number(t.status),
  }))

  const batchTasks = queryMysqlTsv(`
    SELECT task_id AS taskId, template_code AS templateCode, file_name AS fileName, status,
           total_lines AS totalLines, valid_count AS validCount, invalid_count AS invalidCount,
           blacklisted_count AS blacklistedCount, dispatched_batches AS dispatchedBatches,
           dispatched_items AS dispatchedItems, fail_reason AS failReason,
           cancelled_at AS cancelledAt, create_time AS createTime, update_time AS updateTime
    FROM notify_hub.msg_batch_task
    ORDER BY create_time DESC;
  `).map((t) => ({
    taskId: t.taskId,
    templateCode: t.templateCode,
    fileName: t.fileName,
    status: t.status,
    totalLines: Number(t.totalLines),
    validCount: Number(t.validCount),
    invalidCount: Number(t.invalidCount),
    blacklistedCount: Number(t.blacklistedCount),
    dispatchedBatches: Number(t.dispatchedBatches),
    dispatchedItems: Number(t.dispatchedItems),
    failReason: sanitizeText(t.failReason),
    cancelledAt: t.cancelledAt,
    createTime: t.createTime,
    updateTime: t.updateTime,
  }))

  const messageIds = CURATED_RUN_SPECS.map((s) => s.messageId).filter(Boolean)
  const inClause = messageIds.map((id) => `'${id.replace(/'/g, '')}'`).join(',')

  const msgRows = queryMysqlTsv(`
    SELECT message_id AS messageId, biz_id AS bizId, template_code AS templateCode,
           channel_type AS channelType, priority, receiver, rendered_content AS renderedContent,
           vendor_code AS vendorCode, vendor_msg_id AS vendorMsgId, status,
           fail_reason AS failReason, error_code AS errorCode, expire_time AS expireTime,
           requeue_count AS requeueCount, query_count AS queryCount,
           next_query_time AS nextQueryTime, next_retry_time AS nextRetryTime,
           create_time AS createTime, update_time AS updateTime
    FROM notify_hub.msg_record
    WHERE message_id IN (${inClause});
  `)
  const msgById = new Map(msgRows.map((r) => [r.messageId, r]))

  const vendorRows = queryMysqlTsv(`
    SELECT vendor_code AS vendorCode, message_id AS messageId, receiver,
           content_hash AS contentHash, status, vendor_msg_id AS vendorMsgId,
           delivery_status AS deliveryStatus, fail_reason AS failReason,
           create_time AS createTime, update_time AS updateTime
    FROM mock_vendor.vendor_idempotency
    WHERE message_id IN (${inClause});
  `)
  const vendorById = new Map()
  for (const row of vendorRows) {
    const list = vendorById.get(row.messageId) || []
    list.push({
      vendorCode: row.vendorCode,
      messageId: row.messageId,
      receiverMasked: maskReceiver(row.receiver),
      contentHash: row.contentHash,
      status: Number(row.status),
      vendorMsgId: row.vendorMsgId,
      deliveryStatus: Number(row.deliveryStatus),
      failReason: sanitizeText(row.failReason),
      createTime: row.createTime,
      updateTime: row.updateTime,
    })
    vendorById.set(row.messageId, list)
  }

  const circuitBreakerEvents = coreLogs
    .filter((e) => e.message.includes('[CIRCUIT-BREAKER]'))
    .map((e) => ({
      timestamp: e.timestamp,
      source: e.source,
      lineNo: e.lineNo,
      message: e.message,
    }))

  const runs = CURATED_RUN_SPECS.map((spec) => {
    const rawMsg = spec.messageId ? msgById.get(spec.messageId) || null : null
    const msgRecord = rawMsg
      ? {
          messageId: rawMsg.messageId,
          bizId: rawMsg.bizId,
          templateCode: rawMsg.templateCode,
          channelType: rawMsg.channelType,
          priority: rawMsg.priority !== null ? Number(rawMsg.priority) : null,
          receiverMasked: maskReceiver(rawMsg.receiver),
          renderedContentSanitized: sanitizeText(rawMsg.renderedContent),
          vendorCode: rawMsg.vendorCode,
          vendorMsgId: rawMsg.vendorMsgId,
          status: Number(rawMsg.status),
          failReason: sanitizeText(rawMsg.failReason),
          errorCode: rawMsg.errorCode !== null ? Number(rawMsg.errorCode) : null,
          expireTime: rawMsg.expireTime,
          requeueCount: Number(rawMsg.requeueCount || 0),
          queryCount: Number(rawMsg.queryCount || 0),
          nextQueryTime: rawMsg.nextQueryTime,
          nextRetryTime: rawMsg.nextRetryTime,
          createTime: rawMsg.createTime,
          updateTime: rawMsg.updateTime,
        }
      : null

    const vendorRecords = spec.messageId ? vendorById.get(spec.messageId) || [] : []

    const matchedCoreLogs = coreLogs.filter((entry) => {
      if (spec.messageId && entry.message.includes(spec.messageId)) return true
      if (spec.bizId && entry.message.includes(spec.bizId)) return true
      return false
    })
    const matchedVendorLogs = vendorLogs.filter((entry) => {
      if (spec.messageId && entry.message.includes(spec.messageId)) return true
      return false
    })

    const matchedBatchTask =
      spec.bizId && spec.bizId.startsWith('TASK_')
        ? batchTasks.find((t) => spec.bizId.startsWith(`${t.taskId}_`)) || null
        : null

    return {
      ...spec,
      dataOrigin: 'real_local_snapshot',
      msgRecord,
      vendorRecords,
      batchTask: matchedBatchTask,
      logs: [...matchedCoreLogs, ...matchedVendorLogs].sort((a, b) =>
        a.timestamp.localeCompare(b.timestamp)
      ),
    }
  })

  const snapshot = {
    schemaVersion: '1.0.0',
    generatedAt: new Date().toISOString(),
    gitCommit: getGitCommit(),
    sourceDescription:
      '本地只读脱敏快照（采集自 MySQL notify_hub / mock_vendor 与 logs/notify-core.log、logs/mock-vendor.log；所有手机号、邮箱与验证码已脱敏）',
    coverageNotes: {
      fullDbRecordCount: totalMsgRecords,
      curatedRunCount: runs.length,
      vendorIdempotencyCount: vendorBreakdown.reduce((acc, r) => acc + r.count, 0),
      coreLogLinesScanned: coreLogs.length,
      vendorLogLinesScanned: vendorLogs.length,
      knownGaps: [
        '当前本地 MySQL 中 requeue_count > 0 与 query_count > 0 均为 0 条，后台自动补投/主动查单循环缺少实测记录（静态机制可完整展开，实测状态显式标为未观测）。',
        'logs/notify-core.log 仅覆盖 2026-12-17 进程运行窗口，12-13 历史压测流水（如邮件 EMAIL_MOCK、12-13 撤回与 4012 过期样本）无对应进程日志，工作台保留日志缺口而非推断补齐。',
        '入口 6 关责任链通过时（正常受理）不打印逐关 INFO 日志，因此正常消息的第 1~5 关仅能由入库结果间接佐证，无法区分单关耗时。',
      ],
    },
    globalStats: {
      totalMsgRecords,
      msgBreakdown: globalBreakdown,
      vendorBreakdown,
      templates,
      batchTasks,
    },
    circuitBreakerEvents,
    runs,
  }

  fs.mkdirSync(path.dirname(OUTPUT_PATH), { recursive: true })
  fs.writeFileSync(OUTPUT_PATH, JSON.stringify(snapshot, null, 2) + '\n', 'utf8')
  console.log(
    `[workbench] 已导出脱敏快照 -> ${path.relative(REPO_ROOT, OUTPUT_PATH)} ` +
      `(全库 ${totalMsgRecords} 条，精选实测运行 ${runs.length} 条，熔断流转 ${circuitBreakerEvents.length} 条)`
  )
}

main()
