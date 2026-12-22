import { adminApi } from '@/lib/api'
import type { MsgRecord } from '@/lib/types'
import rawLocalSnapshot from '../data/localSnapshot.json'
import type {
  BusinessLineId,
  EvidenceRun,
  ReviewQuestionSpec,
  SnapshotPayload,
} from '../types'

export function getBundledSnapshot(): SnapshotPayload {
  return rawLocalSnapshot as unknown as SnapshotPayload
}

function maskPhone(val: string): string {
  return val.replace(/\b(1[3-9]\d)\d{4}(\d{4})\b/g, '$1****$2')
}

function maskEmail(val: string): string {
  return val.replace(
    /\b([A-Za-z0-9._%+-])([A-Za-z0-9._%+-]*)(@[A-Za-z0-9.-]+\.[A-Za-z]{2,})\b/g,
    '$1***$3'
  )
}

function maskOtp(val: string): string {
  return val.replace(/(验证码(?:是|为)?\s*[:：]?\s*)(\d{4,8})/g, '$1******')
}

export function sanitizeDisplayText(raw: string | null | undefined): string {
  if (!raw) return '—'
  return maskOtp(maskEmail(maskPhone(raw)))
}

export function maskReceiverSafe(raw: string | null | undefined): string {
  if (!raw) return '—'
  if (raw.includes('****') || raw.includes('***@')) return raw
  if (raw.includes('@')) return maskEmail(raw)
  if (/^1[3-9]\d{9}$/.test(raw)) return `${raw.slice(0, 3)}****${raw.slice(7)}`
  if (raw.length <= 4) return '****'
  return `${raw.slice(0, 2)}****${raw.slice(-2)}`
}

/**
 * 校验用户手动导入的快照 JSON 结构，仅接收白名单字段，并对接收人/文案二次脱敏。
 */
export function parseUploadedSnapshot(rawJson: string): SnapshotPayload {
  let parsed: unknown
  try {
    parsed = JSON.parse(rawJson)
  } catch {
    throw new Error('文件不是合法的 JSON 格式')
  }
  if (!parsed || typeof parsed !== 'object') {
    throw new Error('快照根结构必须为 JSON 对象')
  }
  const obj = parsed as Partial<SnapshotPayload>
  if (!Array.isArray(obj.runs)) {
    throw new Error('快照缺少 runs 数组，请使用 workbench:snapshot:message-send 导出的格式')
  }

  const sanitizedRuns: EvidenceRun[] = obj.runs.map((r, idx) => ({
    runId: String(r.runId || `UPLOADED_${idx + 1}`),
    messageId: r.messageId ? String(r.messageId) : null,
    bizId: String(r.bizId || 'UNKNOWN_BIZ'),
    title: sanitizeDisplayText(r.title || r.messageId || `导入运行 #${idx + 1}`),
    category: r.category ?? 'normal',
    primaryLineId: r.primaryLineId ?? 'single-send',
    relatedQuestions: Array.isArray(r.relatedQuestions) ? r.relatedQuestions.map(String) : [],
    summary: sanitizeDisplayText(r.summary || ''),
    dataOrigin: 'uploaded_snapshot',
    msgRecord: r.msgRecord
      ? {
          ...r.msgRecord,
          receiverMasked: maskReceiverSafe(r.msgRecord.receiverMasked),
          renderedContentSanitized: sanitizeDisplayText(r.msgRecord.renderedContentSanitized),
          failReason: r.msgRecord.failReason ? sanitizeDisplayText(r.msgRecord.failReason) : null,
        }
      : null,
    vendorRecords: Array.isArray(r.vendorRecords)
      ? r.vendorRecords.map((v) => ({
          ...v,
          receiverMasked: maskReceiverSafe(v.receiverMasked),
          failReason: v.failReason ? sanitizeDisplayText(v.failReason) : null,
        }))
      : [],
    batchTask: r.batchTask ?? null,
    logs: Array.isArray(r.logs)
      ? r.logs.map((l) => ({
          ...l,
          message: sanitizeDisplayText(l.message),
        }))
      : [],
    missingSources: Array.isArray(r.missingSources) ? r.missingSources : undefined,
  }))

  const fallback = getBundledSnapshot()
  return {
    schemaVersion: String(obj.schemaVersion || '1.0.0'),
    generatedAt: String(obj.generatedAt || new Date().toISOString()),
    gitCommit: String(obj.gitCommit || 'uploaded'),
    sourceDescription: sanitizeDisplayText(
      obj.sourceDescription || '用户手动导入的脱敏运行快照'
    ),
    coverageNotes: obj.coverageNotes ?? {
      fullDbRecordCount: sanitizedRuns.length,
      curatedRunCount: sanitizedRuns.length,
      vendorIdempotencyCount: 0,
      coreLogLinesScanned: 0,
      vendorLogLinesScanned: 0,
      knownGaps: ['该快照由用户本地导入，覆盖范围以导入文件内 runs 为准。'],
    },
    globalStats: obj.globalStats ?? fallback.globalStats,
    circuitBreakerEvents: Array.isArray(obj.circuitBreakerEvents) ? obj.circuitBreakerEvents : [],
    runs: sanitizedRuns,
  }
}

/**
 * 将实时 /api/v1/admin/messages 返回的 MsgRecord 转换为只读脱敏 EvidenceRun。
 * 显式标明缺少 mock_vendor.vendor_idempotency 与进程日志，不伪造未观测数据。
 */
export function mapLiveMsgRecordToRun(rec: MsgRecord): EvidenceRun {
  const isBatch = rec.bizId.startsWith('TASK_')
  let primaryLineId: BusinessLineId = 'single-send'
  if (rec.status === 45 || rec.vendorCode === 'VENDOR_B') {
    primaryLineId = 'failover-dispatch'
  } else if (isBatch) {
    primaryLineId = 'batch-send-cancel'
  } else if (rec.status === 20 || rec.status === 10) {
    primaryLineId = 'self-heal-reconcile'
  }

  return {
    runId: rec.messageId,
    messageId: rec.messageId,
    bizId: rec.bizId,
    title: `[实时只读] ${rec.templateCode} · status=${rec.status}${rec.vendorCode ? ` · ${rec.vendorCode}` : ''}`,
    category: 'live',
    primaryLineId,
    relatedQuestions:
      rec.status === 45
        ? ['RQ-3']
        : rec.vendorCode === 'VENDOR_B'
          ? ['RQ-5']
          : rec.status === 20
            ? ['RQ-2']
            : rec.status === 10
              ? ['RQ-1']
              : [],
    summary: `来自实时只读接口 GET /api/v1/admin/messages/${rec.messageId}（仅含中台流水表字段，不含供应商幂等表与进程日志）。`,
    dataOrigin: 'live_admin_api',
    msgRecord: {
      messageId: rec.messageId,
      bizId: rec.bizId,
      templateCode: rec.templateCode,
      channelType: rec.channelType,
      priority: rec.priority,
      receiverMasked: maskReceiverSafe(rec.receiver),
      renderedContentSanitized: sanitizeDisplayText(rec.renderedContent),
      vendorCode: rec.vendorCode,
      vendorMsgId: rec.vendorMsgId,
      status: rec.status,
      failReason: rec.failReason ? sanitizeDisplayText(rec.failReason) : null,
      errorCode: rec.errorCode,
      expireTime: rec.expireTime,
      requeueCount: rec.requeueCount ?? 0,
      queryCount: rec.queryCount ?? 0,
      nextQueryTime: rec.nextQueryTime,
      nextRetryTime: rec.nextRetryTime,
      createTime: rec.createTime,
      updateTime: rec.updateTime,
    },
    vendorRecords: [],
    batchTask: null,
    logs: [],
    missingSources: [
      'mock_vendor.vendor_idempotency（在线管理端接口不直连供应商库）',
      'logs/notify-core.log 与 logs/mock-vendor.log（需导出本地快照查看日志级证据）',
    ],
  }
}

/**
 * 纯只读查询实时最近消息列表（绝不触发发信、撤回或对账写入）。
 */
export async function fetchLiveRecentRuns(params?: {
  messageId?: string
  status?: string
  size?: number
}): Promise<{ runs: EvidenceRun[]; totalInWindow: number }> {
  if (params?.messageId && params.messageId.trim()) {
    const rec = await adminApi.getMessage(params.messageId.trim())
    return { runs: [mapLiveMsgRecordToRun(rec)], totalInWindow: 1 }
  }
  const page = await adminApi.listMessages({
    status: params?.status || undefined,
    page: 1,
    size: params?.size ?? 20,
  })
  return {
    runs: page.records.map(mapLiveMsgRecordToRun),
    totalInWindow: page.total,
  }
}

/**
 * 生成可预览、严格脱敏的最小交接上下文 YAML（遵守 references/evidence.md 白名单规范）。
 */
export function buildSanitizedHandoffYaml(input: {
  gitCommit: string
  lineName: string
  nodeLabel: string
  question: ReviewQuestionSpec | null
  run: EvidenceRun | null
  verdictSummary: string
  evidenceGaps: string[]
  comment: string
}): string {
  const esc = (s: string) => JSON.stringify(sanitizeDisplayText(s))
  const evidenceRefs: string[] = []
  if (input.run?.msgRecord) {
    evidenceRefs.push(
      `msg_record:${input.run.msgRecord.messageId}(status=${input.run.msgRecord.status},vendor=${input.run.msgRecord.vendorCode ?? 'NULL'})`
    )
  } else if (input.run) {
    evidenceRefs.push(`msg_record:0_rows(bizId=${input.run.bizId})`)
  }
  for (const v of input.run?.vendorRecords ?? []) {
    evidenceRefs.push(`vendor_idempotency:${v.vendorCode}/${v.vendorMsgId ?? 'NULL'}(delivery=${v.deliveryStatus})`)
  }
  for (const l of (input.run?.logs ?? []).slice(0, 4)) {
    evidenceRefs.push(`${l.source}:L${l.lineNo}`)
  }

  const unknownText =
    input.evidenceGaps.length > 0
      ? input.evidenceGaps.join('；')
      : input.question?.evidenceGap || '当前无额外未观测缺口'

  const lines = [
    `question: ${esc(input.question ? `${input.question.id} ${input.question.title}` : `核查节点「${input.nodeLabel}」的行为与证据`)}`,
    `scope:`,
    `  revision: ${esc(input.gitCommit)}`,
    `  flow: ${esc(input.lineName)}`,
    `  node: ${esc(input.nodeLabel)}`,
    `  run: ${esc(input.run ? `${input.run.runId} (${input.run.dataOrigin})` : 'static_spec_only')}`,
    `expected: ${esc(input.question ? `${input.question.expectedSpec} [${input.question.expectedSource}]` : '按节点机制规则表执行')}`,
    `observed: ${esc(input.run ? input.verdictSummary : '未选中运行记录（仅静态机制审阅）')}`,
    `evidence:`,
    ...(evidenceRefs.length > 0 ? evidenceRefs.map((r) => `  - ${esc(r)}`) : ['  - "static_code_spec_only"']),
    `unknown: ${esc(unknownText)}`,
    `comment: ${esc(input.comment.trim() || '请按引用复核实现版本、输入范围与跨源状态一致性')}`,
  ]
  return lines.join('\n')
}
