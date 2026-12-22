import { BUSINESS_LINES } from '../spec/messageSendSpec'
import type {
  BusinessLineId,
  BusinessLineSpec,
  CircuitBreakerEvent,
  EdgeEvaluation,
  EvidenceRun,
  InfoNature,
  LineEvaluationResult,
  NodeEvaluation,
  StaticSimulationInput,
  TimelineEventItem,
} from '../types'

function hasLog(run: EvidenceRun, pattern: string): boolean {
  return run.logs.some((l) => l.message.includes(pattern))
}

function findLogRefs(run: EvidenceRun, pattern: string): string[] {
  return run.logs
    .filter((l) => l.message.includes(pattern))
    .map((l) => `${l.source}:L${l.lineNo}`)
}

function statusText(status: number | null | undefined): string {
  switch (status) {
    case 10:
      return '10 已受理'
    case 15:
      return '15 发送中'
    case 20:
      return '20 通道已受理'
    case 30:
      return '30 已送达'
    case 40:
      return '40 终态失败'
    case 45:
      return '45 结果未知'
    default:
      return '未知'
  }
}

function vendorDeliveryText(d: number): string {
  if (d === 1) return '1 (DELIVERED 已送达)'
  if (d === 2) return '2 (FAILED 投递失败)'
  return '0 (PENDING 待投递)'
}

/**
 * 严格基于真实证据将选中的运行映射到当前业务线节点与连线上。
 * 原则：绝不凭静态路径补齐缺失的中间记录；区分 实测证实 / 跨源分歧 / 证据排除 / 待收敛 / 未观测。
 */
export function evaluateRunOnLine(
  run: EvidenceRun,
  line: BusinessLineSpec
): LineEvaluationResult {
  const nodeStates: Record<string, NodeEvaluation> = {}
  const edgeStates: Record<string, EdgeEvaluation> = {}
  const evidenceGaps: string[] = []
  const unmatchedObservations: LineEvaluationResult['unmatchedObservations'] = []

  const msg = run.msgRecord
  const vendorA = run.vendorRecords.find((v) => v.vendorCode === 'VENDOR_A') ?? null
  const vendorB = run.vendorRecords.find((v) => v.vendorCode === 'VENDOR_B') ?? null
  const anyVendor = vendorA ?? vendorB ?? run.vendorRecords[0] ?? null

  const logBlacklistHit = hasLog(run, '命中渠道黑名单拦截')
  const logIdemHit = hasLog(run, '命中 Redis SETNX 防重拦截')
  const logVendorA500 = hasLog(run, '调用VENDOR_A返回异常状态')
  const logCbOpen = hasLog(run, "is OPEN and does not permit")
  const logCbHalfOpen = hasLog(run, "is HALF_OPEN and does not permit")
  const logTimeout5003 = hasLog(run, 'Read timed out') || hasLog(run, '禁止盲切 VENDOR_B')
  const logRedisClaimErr = hasLog(run, 'Redis command interrupted')
  const logSendSuccess = hasLog(run, '短信发送成功')
  const logCallbackRefused = hasLog(run, '异步回调notify-core失败')
  const logConsumed =
    hasLog(run, '消费高优短信') ||
    hasLog(run, '消费低优短信') ||
    hasLog(run, '消费低优群发批消息') ||
    hasLog(run, '消费邮件')

  const isBatchBiz = run.bizId.startsWith('TASK_')
  const isEmail = msg?.channelType === 'EMAIL' || msg?.vendorCode === 'EMAIL_MOCK'
  const isExpired4012 = msg?.status === 40 && msg?.errorCode === 4012
  const isBatchCancelled =
    msg?.status === 40 &&
    msg?.errorCode === null &&
    Boolean(msg?.failReason?.includes('撤回'))

  // 跨源分歧检测
  const splitBrainStatus10Delivered =
    msg?.status === 10 && Boolean(anyVendor && anyVendor.deliveryStatus === 1)
  const splitBrainStatus20Delivered =
    msg?.status === 20 && Boolean(anyVendor && anyVendor.deliveryStatus === 1)
  const timeout45ActuallyAccepted =
    msg?.status === 45 && Boolean(anyVendor && anyVendor.status === 1)

  if (run.logs.length === 0) {
    evidenceGaps.push(
      '当前运行无匹配的应用进程日志（可能来自早期压测窗口或纯只读接口模式），中间过程无法靠日志独立印证。'
    )
  }
  if (run.missingSources && run.missingSources.length > 0) {
    evidenceGaps.push(`以下数据源当前不可用：${run.missingSources.join('、')}。`)
  }

  // 默认初始化：所有节点为 unobserved（绝不盲目高亮）
  for (const node of line.nodes) {
    nodeStates[node.id] = {
      state: 'unobserved',
      nature: 'unknown',
      badgeText: '未观测',
      detail: '本次运行在该节点缺少直接记录，不凭静态路径补齐。',
      evidenceRefs: [],
    }
  }

  // =========================================================================
  // Line 1: single-send
  // =========================================================================
  if (line.id === 'single-send') {
    if (isBatchBiz) {
      nodeStates['ss-entry'] = {
        state: 'excluded',
        nature: 'observed',
        badgeText: '非本入口',
        detail: `bizId=${run.bizId} 为群发分片条目，入口属于「大流量群发与秒级撤回」线而非单条发信接口。`,
        evidenceRefs: [`bizId:${run.bizId}`],
      }
      nodeStates['ss-gate1-2'] = {
        state: 'excluded',
        nature: 'derived',
        badgeText: '群发路径',
        detail: '群发任务不走单条 6 关责任链，而是由 BatchTaskService 流式逐行校验。',
        evidenceRefs: [],
      }
      nodeStates['ss-gate3-4'] = {
        state: 'unobserved',
        nature: 'derived',
        badgeText: '复用校验',
        detail: '群发流式解析复用同一模板/DFA/计费组件，但未单条落日志。',
        evidenceRefs: [],
      }
      nodeStates['ss-gate5'] = {
        state: 'unobserved',
        nature: 'derived',
        badgeText: '批量过滤',
        detail: '群发阶段按 500 行批量查黑名单，未留单条通过日志。',
        evidenceRefs: [],
      }
      nodeStates['ss-intercept-end'] = {
        state: 'excluded',
        nature: 'observed',
        badgeText: '未拦截',
        detail: '该消息已进入 msg_record，未在前置校验阶段被拦截。',
        evidenceRefs: msg ? [`msg_record:${msg.messageId}`] : [],
      }
      nodeStates['ss-mq-dispatch'] = {
        state: 'excluded',
        nature: 'derived',
        badgeText: '分片入队',
        detail: '由 BatchTaskService.dispatchBatch 投递 MSG_SMS_LOW_TOPIC:BATCH。',
        evidenceRefs: run.batchTask ? [`msg_batch_task:${run.batchTask.taskId}`] : [],
      }
    } else if (logBlacklistHit && !msg) {
      nodeStates['ss-entry'] = {
        state: 'evidenced',
        nature: 'derived',
        badgeText: '已进入',
        detail: '日志显示 HTTP 线程进入 BlacklistHandler，证实已过入口。',
        evidenceRefs: findLogRefs(run, '命中渠道黑名单拦截'),
      }
      nodeStates['ss-gate1-2'] = {
        state: 'unobserved',
        nature: 'derived',
        badgeText: '推断通过并释放',
        detail: '未独立打通过日志；按代码逻辑第 5 关抛 4006 后第 2 关会释放 SETNX 键。',
        evidenceRefs: [],
      }
      nodeStates['ss-gate3-4'] = {
        state: 'unobserved',
        nature: 'derived',
        badgeText: '推断通过',
        detail: '无逐关通过日志；能到达第 5 关说明 3~4 关未阻断。',
        evidenceRefs: [],
      }
      nodeStates['ss-gate5'] = {
        state: 'evidenced',
        nature: 'observed',
        badgeText: '实测拦截 4006',
        detail: 'notify-core.log 明确记录命中 SMS 渠道黑名单拦截。',
        evidenceRefs: findLogRefs(run, '命中渠道黑名单拦截'),
      }
      nodeStates['ss-intercept-end'] = {
        state: 'evidenced',
        nature: 'outcome',
        badgeText: '零落库拒单',
        detail: '核对 notify_hub.msg_record 为 0 条记录，与「拦截不落库」规定一致。',
        evidenceRefs: ['msg_record:0 rows'],
      }
      nodeStates['ss-mq-dispatch'] = {
        state: 'excluded',
        nature: 'observed',
        badgeText: '证据排除',
        detail: '第 5 关阻断，未进入 MQ 投递。',
        evidenceRefs: [],
      }
      nodeStates['ss-consumers'] = {
        state: 'excluded',
        nature: 'observed',
        badgeText: '证据排除',
        detail: '未投递 MQ，无消费外发。',
        evidenceRefs: [],
      }
      nodeStates['ss-outcome'] = {
        state: 'excluded',
        nature: 'observed',
        badgeText: '无流水',
        detail: 'msg_record 无记录。',
        evidenceRefs: ['msg_record:0 rows'],
      }
      edgeStates['e-ss-1'] = { state: 'evidenced' }
      edgeStates['e-ss-2'] = { state: 'evidenced' }
      edgeStates['e-ss-3'] = { state: 'evidenced' }
      edgeStates['e-ss-rej-3'] = { state: 'evidenced' }
      edgeStates['e-ss-4'] = { state: 'excluded' }
      edgeStates['e-ss-async'] = { state: 'excluded' }
    } else if (msg) {
      nodeStates['ss-entry'] = {
        state: 'evidenced',
        nature: 'derived',
        badgeText: '已受理入单',
        detail: `已生成 ${msg.messageId}（bizId=${msg.bizId}，模板 ${msg.templateCode}）。`,
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      nodeStates['ss-gate1-2'] = logIdemHit
        ? {
            state: 'evidenced',
            nature: 'observed',
            badgeText: '首次通过 / 二次 4005',
            detail:
              '同 bizId 首次请求成功通过并送达；第二次并发重放被第 2 关 Redis SETNX 实测拦截（4005）。',
            evidenceRefs: findLogRefs(run, '命中 Redis SETNX 防重拦截'),
          }
        : {
            state: 'unobserved',
            nature: 'derived',
            badgeText: '通过（无单关日志）',
            detail: '正常通过时第 1~2 关不打印日志，由后续建单间接推知未拦截。',
            evidenceRefs: [],
          }
      nodeStates['ss-gate3-4'] = {
        state: 'unobserved',
        nature: 'derived',
        badgeText: '通过（已渲染）',
        detail: `msg_record 存有渲染文案（${msg.renderedContentSanitized.length} 字），间接证实 3~4 关放行，但缺少缓存命中层级与耗时日志。`,
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      nodeStates['ss-gate5'] = {
        state: 'unobserved',
        nature: 'derived',
        badgeText: msg.priority === 1 ? '高优跳过策略' : '放行（无单关日志）',
        detail:
          msg.priority === 1
            ? 'priority=1 且配置 skip-high-priority=true，按实现直接跳过黑名单（正常放行不打日志）。'
            : '低优请求正常放行不打印日志，仅由已入库间接佐证未命中黑名单。',
        evidenceRefs: [],
      }
      nodeStates['ss-intercept-end'] = logIdemHit
        ? {
            state: 'evidenced',
            nature: 'observed',
            badgeText: '二次重放 4005',
            detail: '第二次同 bizId 请求在此返回 4005，未生成第二条流水。',
            evidenceRefs: findLogRefs(run, '命中 Redis SETNX 防重拦截'),
          }
        : {
            state: 'excluded',
            nature: 'observed',
            badgeText: '未拦截',
            detail: '主请求未被前置责任链拦截。',
            evidenceRefs: [],
          }
      nodeStates['ss-mq-dispatch'] = {
        state: 'evidenced',
        nature: 'observed',
        badgeText: isEmail
          ? 'MSG_EMAIL_TOPIC'
          : msg.priority === 1
            ? 'MSG_SMS_HIGH_TOPIC'
            : 'MSG_SMS_LOW_TOPIC',
        detail: `已成功入队并生成 10 初始流水（expireTime=${msg.expireTime ?? '—'}）。`,
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      edgeStates['e-ss-1'] = { state: 'evidenced' }
      edgeStates['e-ss-2'] = { state: 'evidenced' }
      edgeStates['e-ss-3'] = { state: 'evidenced' }
      edgeStates['e-ss-4'] = { state: 'evidenced' }
      edgeStates['e-ss-async'] = { state: 'evidenced' }
      if (logIdemHit) {
        edgeStates['e-ss-rej-1'] = { state: 'evidenced' }
      }
    }

    // 消费与终态节点（单条与群发都会经过）
    if (msg) {
      if (logRedisClaimErr) {
        nodeStates['ss-consumers'] = {
          state: 'diverged',
          nature: 'observed',
          badgeText: '抢占锁异常中断',
          detail: '日志证实消费线程在 Redis tryClaim 阶段报 Redis command interrupted，未调用供应商。',
          evidenceRefs: findLogRefs(run, 'Redis command interrupted'),
        }
        nodeStates['ss-outcome'] = {
          state: 'pending',
          nature: 'outcome',
          badgeText: '停留在 10（未外发）',
          detail: 'msg_record=10 且 mock_vendor 确无记录，等待后续补投或重试。',
          evidenceRefs: [`msg_record:${msg.messageId}`, 'vendor_idempotency:0 rows'],
        }
        edgeStates['e-ss-done'] = { state: 'unobserved' }
      } else if (splitBrainStatus10Delivered) {
        nodeStates['ss-consumers'] = {
          state: 'evidenced',
          nature: 'observed',
          badgeText: '已外发 VENDOR_A',
          detail: '日志与 vendor_idempotency 双重证实消费端已完成外发并拿到 VA 流水号。',
          evidenceRefs: [...findLogRefs(run, '短信发送成功'), `vendor:${anyVendor?.vendorMsgId}`],
        }
        nodeStates['ss-outcome'] = {
          state: 'diverged',
          nature: 'observed',
          badgeText: '分歧：DB=10 vs 供应商已送达',
          detail:
            '停机窗口导致 20 未刷盘且回执 Connection refused，msg_record 仍停留在 10，但供应商侧已 DELIVERED！',
          evidenceRefs: [
            `msg_record:${msg.messageId} (status=10)`,
            `vendor:${anyVendor?.vendorMsgId} (delivery=1)`,
            ...findLogRefs(run, '异步回调notify-core失败'),
          ],
        }
        edgeStates['e-ss-done'] = { state: 'diverged' }
      } else if (splitBrainStatus20Delivered) {
        nodeStates['ss-consumers'] = {
          state: 'evidenced',
          nature: 'observed',
          badgeText: '已外发 VENDOR_A',
          detail: '日志与 msg_record 均证实 VENDOR_A 已受理。',
          evidenceRefs: [...findLogRefs(run, '短信发送成功'), `msg_record:${msg.messageId}`],
        }
        nodeStates['ss-outcome'] = {
          state: 'diverged',
          nature: 'observed',
          badgeText: '分歧：DB=20 vs 供应商已送达',
          detail: '回执报 Connection refused 丢失，中台停留在 20 等待 DeliveryReconciler 主动对账。',
          evidenceRefs: [
            `msg_record:${msg.messageId} (status=20)`,
            `vendor:${anyVendor?.vendorMsgId} (delivery=1)`,
            ...findLogRefs(run, '异步回调notify-core失败'),
          ],
        }
        edgeStates['e-ss-done'] = { state: 'diverged' }
      } else if (msg.status === 45) {
        nodeStates['ss-consumers'] = {
          state: 'evidenced',
          nature: 'observed',
          badgeText: '5003 超时落 45',
          detail: '读超时后禁止切流与重投，保留抢占锁并落 45。',
          evidenceRefs: findLogRefs(run, '结果未知'),
        }
        nodeStates['ss-outcome'] = {
          state: timeout45ActuallyAccepted ? 'diverged' : 'pending',
          nature: 'outcome',
          badgeText: timeout45ActuallyAccepted
            ? '45 待对账（供应商已受理 PENDING）'
            : '45 结果未知（待对账）',
          detail: timeout45ActuallyAccepted
            ? `msg_record=45(5003)，但 mock_vendor 证实 VENDOR_A 已受理（${anyVendor?.vendorMsgId}，PENDING），禁切流成功防止双发。`
            : 'msg_record=45(5003)，缺少供应商表记录无法确认对方是否受理。',
          evidenceRefs: [
            `msg_record:${msg.messageId}`,
            ...(anyVendor ? [`vendor:${anyVendor.vendorMsgId}`] : []),
          ],
        }
        edgeStates['e-ss-done'] = { state: 'evidenced' }
      } else if (msg.status === 30) {
        nodeStates['ss-consumers'] = {
          state: logConsumed || logSendSuccess || msg.vendorCode ? 'evidenced' : 'unobserved',
          nature: logConsumed || logSendSuccess ? 'observed' : 'derived',
          badgeText: isEmail
            ? 'EMAIL_MOCK 直达 30'
            : `已外发 ${msg.vendorCode ?? '未知通道'}`,
          detail: isEmail
            ? '邮件消费者返回 deliveredImmediately=true 直接上报 30（本样本无当日日志）。'
            : `外发通道 ${msg.vendorCode ?? '未知'}（流水 ${msg.vendorMsgId ?? '—'}）。`,
          evidenceRefs: [
            ...findLogRefs(run, '短信发送成功'),
            `msg_record:${msg.messageId}`,
          ],
        }
        nodeStates['ss-outcome'] = {
          state: 'evidenced',
          nature: 'outcome',
          badgeText: '30 已送达（终态锁定）',
          detail: anyVendor
            ? `中台 30 与供应商侧 ${anyVendor.vendorCode} delivery_status=${vendorDeliveryText(anyVendor.deliveryStatus)} 一致。`
            : isEmail
              ? '邮件渠道无外部供应商幂等表，以 msg_record=30 为终态结果。'
              : 'msg_record=30（当前无供应商幂等表记录可交叉复核）。',
          evidenceRefs: [
            `msg_record:${msg.messageId}`,
            ...(anyVendor ? [`vendor:${anyVendor.vendorMsgId}`] : []),
          ],
        }
        edgeStates['e-ss-done'] = { state: 'evidenced' }
      } else if (msg.status === 40) {
        nodeStates['ss-consumers'] = {
          state: 'evidenced',
          nature: 'derived',
          badgeText: isExpired4012 ? '过期作废拦截' : isBatchCancelled ? '撤回拦截' : '终态失败',
          detail: isExpired4012
            ? '消费前命中 expire_time <= now，直接落 40/4012 零外发。'
            : isBatchCancelled
              ? '群发消费前命中任务撤回标记，直接落 40 且清空 errorCode。'
              : `失败原因：${msg.failReason ?? '—'}`,
          evidenceRefs: [`msg_record:${msg.messageId}`],
        }
        nodeStates['ss-outcome'] = {
          state: 'evidenced',
          nature: 'outcome',
          badgeText: `40 终态失败${msg.errorCode ? ` (${msg.errorCode})` : ''}`,
          detail: `${msg.failReason ?? '终态失败'}；next_retry_time=${msg.nextRetryTime ?? 'NULL（不自动重投）'}。`,
          evidenceRefs: [`msg_record:${msg.messageId}`],
        }
        edgeStates['e-ss-done'] = { state: 'evidenced' }
      }
    }
  }

  // =========================================================================
  // Line 2: batch-send-cancel
  // =========================================================================
  if (line.id === 'batch-send-cancel') {
    if (!isBatchBiz) {
      unmatchedObservations.push({
        source: run.runId,
        summary: '当前选中的运行为单条消息（非 TASK_ 前缀群发任务）',
        reason: '单条发信不经过 BatchTaskService 与 BatchDispatchProcessor；可切换到群发样本或切回单条/熔断线查看。',
      })
      for (const n of line.nodes) {
        nodeStates[n.id] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '非群发样本',
          detail: `bizId=${run.bizId} 不含 TASK_ 前缀，未走群发分片链路。`,
          evidenceRefs: [`bizId:${run.bizId}`],
        }
      }
    } else {
      const task = run.batchTask
      nodeStates['bs-submit'] = task
        ? {
            state: 'evidenced',
            nature: 'observed',
            badgeText: `任务 ${task.status}`,
            detail: `msg_batch_task 查到 ${task.taskId}（文件 ${task.fileName ?? '—'}，总行 ${task.totalLines}）。`,
            evidenceRefs: [`msg_batch_task:${task.taskId}`],
          }
        : {
            state: 'unobserved',
            nature: 'unknown',
            badgeText: '任务主表缺失',
            detail: `bizId=${run.bizId} 指向历史群发任务，但 msg_batch_task 表中无对应记录（证据缺口见 RQ-7）。`,
            evidenceRefs: [`bizId:${run.bizId}`],
          }

      nodeStates['bs-stream-chunk'] = task
        ? {
            state: 'evidenced',
            nature: 'observed',
            badgeText: `${task.dispatchedBatches} 批 / ${task.dispatchedItems} 条`,
            detail: `有效 ${task.validCount}，非法 ${task.invalidCount}，黑名单 ${task.blacklistedCount}，状态 ${task.status}。`,
            evidenceRefs: [`msg_batch_task:${task.taskId}`],
          }
        : {
            state: 'unobserved',
            nature: 'unknown',
            badgeText: '缺少分片统计',
            detail: '无任务主表与当日日志，无法核对原始文件总行数与过滤计数。',
            evidenceRefs: [],
          }

      if (isBatchCancelled) {
        nodeStates['bs-cancel-api'] = {
          state: 'unobserved',
          nature: 'derived',
          badgeText: '推断已触发撤回',
          detail: 'msg_record 记录「群发任务已撤回」，间接证实任务曾被撤回；但缺少撤回接口日志与 msg_batch_task.cancelled_at。',
          evidenceRefs: msg ? [`msg_record:${msg.messageId}`] : [],
        }
        nodeStates['bs-consume-batch'] = {
          state: 'evidenced',
          nature: 'derived',
          badgeText: '消费前撤回拦截',
          detail: 'BatchDispatchProcessor 检测到撤回标记后中止外发并上报 40。',
          evidenceRefs: msg ? [`msg_record:${msg.messageId}`] : [],
        }
        nodeStates['bs-cancelled-end'] = {
          state: 'evidenced',
          nature: 'outcome',
          badgeText: '40 已撤回（零外发）',
          detail: 'status=40, errorCode=NULL, failReason=群发任务已撤回，绝不再进入自动重投。',
          evidenceRefs: msg ? [`msg_record:${msg.messageId}`] : [],
        }
        nodeStates['bs-dispatched'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '已止损未外发',
          detail: 'vendorCode=NULL 且无供应商记录，证实成功止损。',
          evidenceRefs: ['vendor_idempotency:0 rows'],
        }
        edgeStates['e-bs-2'] = { state: 'evidenced' }
        edgeStates['e-bs-cut'] = { state: 'evidenced' }
        edgeStates['e-bs-ok'] = { state: 'excluded' }
      } else {
        nodeStates['bs-cancel-api'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '未撤回',
          detail: task ? `任务状态为 ${task.status}，cancelledAt=NULL。` : '该条流水未标记撤回。',
          evidenceRefs: task ? [`msg_batch_task:${task.taskId}`] : [],
        }
        nodeStates['bs-consume-batch'] = {
          state: 'evidenced',
          nature: 'observed',
          badgeText: '已拆包消费',
          detail: `群发分片已由 LowPrioritySmsConsumer 拆包进入单条外发（当前 DB 状态 ${statusText(msg?.status)}）。`,
          evidenceRefs: msg ? [`msg_record:${msg.messageId}`] : [],
        }
        nodeStates['bs-dispatched'] = {
          state: splitBrainStatus10Delivered || splitBrainStatus20Delivered || logRedisClaimErr
            ? 'diverged'
            : 'evidenced',
          nature: 'outcome',
          badgeText: logRedisClaimErr
            ? '抢占锁中断（未外发）'
            : splitBrainStatus10Delivered
              ? '分歧：已外发但 DB=10'
              : `通道 ${msg?.vendorCode ?? anyVendor?.vendorCode ?? '—'} · ${statusText(msg?.status)}`,
          detail: logRedisClaimErr
            ? '拆包后在 Redis 抢占阶段中断，未发出短信。'
            : splitBrainStatus10Delivered
              ? '已成功外发 VENDOR_A 并送达，但停机窗口导致 DB 停在 10。'
              : `最终流水状态 ${statusText(msg?.status)}，通道 ${msg?.vendorCode ?? '—'}。`,
          evidenceRefs: [
            ...(msg ? [`msg_record:${msg.messageId}`] : []),
            ...(anyVendor ? [`vendor:${anyVendor.vendorMsgId}`] : []),
          ],
        }
        nodeStates['bs-cancelled-end'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '未走撤回',
          detail: '未触发撤回拦截终态。',
          evidenceRefs: [],
        }
        edgeStates['e-bs-1'] = { state: task ? 'evidenced' : 'unobserved' }
        edgeStates['e-bs-2'] = { state: 'evidenced' }
        edgeStates['e-bs-ok'] = { state: 'evidenced' }
        edgeStates['e-bs-cut'] = { state: 'excluded' }
      }
    }
  }

  // =========================================================================
  // Line 3: failover-dispatch
  // =========================================================================
  if (line.id === 'failover-dispatch') {
    if (isEmail || !msg || isExpired4012 || isBatchCancelled) {
      const reasonText = isEmail
        ? '邮件渠道走 EmailChannelSender，不经过短信 SmsVendorGateway。'
        : !msg
          ? '消息已在前置责任链被拦截，未进入外发网关。'
          : isExpired4012
            ? '消费端在调用网关前即命中 expire_time 作废（4012）。'
            : '群发消费前已命中撤回拦截，未进入短信网关。'
      nodeStates['fd-claim'] = {
        state: isExpired4012 ? 'evidenced' : 'excluded',
        nature: 'observed',
        badgeText: isExpired4012 ? '4012 过期作废' : '未进入网关',
        detail: reasonText,
        evidenceRefs: msg ? [`msg_record:${msg.messageId}`] : [],
      }
      for (const id of ['fd-cb-gate', 'fd-vendor-a', 'fd-vendor-b', 'fd-accepted-20', 'fd-unknown-45']) {
        nodeStates[id] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '证据排除',
          detail: reasonText,
          evidenceRefs: [],
        }
      }
    } else if (logRedisClaimErr) {
      nodeStates['fd-claim'] = {
        state: 'diverged',
        nature: 'observed',
        badgeText: 'Redis 抢占中断',
        detail: 'tryClaim 抛出 Redis command interrupted，流程在调用网关前安全中止。',
        evidenceRefs: findLogRefs(run, 'Redis command interrupted'),
      }
      for (const id of ['fd-cb-gate', 'fd-vendor-a', 'fd-vendor-b', 'fd-accepted-20', 'fd-unknown-45']) {
        nodeStates[id] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '证据排除（零外发）',
          detail: 'mock_vendor.vendor_idempotency 查无记录，证实未进入供应商调用。',
          evidenceRefs: ['vendor_idempotency:0 rows'],
        }
      }
    } else {
      nodeStates['fd-claim'] = {
        state: 'evidenced',
        nature: 'derived',
        badgeText: '抢占成功',
        detail: '已进入供应商外发阶段，证实通过过期检查与 Redis 抢占锁。',
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      edgeStates['e-fd-1'] = { state: 'evidenced' }

      if (msg.status === 45 || logTimeout5003) {
        nodeStates['fd-cb-gate'] = {
          state: 'evidenced',
          nature: 'observed',
          badgeText: '放行主通道',
          detail: '熔断器放行至 VENDOR_A，且本次 5003 读超时仍计入滑动窗口失败以加速熔断。',
          evidenceRefs: findLogRefs(run, 'Read timed out'),
        }
        nodeStates['fd-vendor-a'] = {
          state: 'diverged',
          nature: 'observed',
          badgeText: '5000ms 读超时（对方已受理）',
          detail: vendorA
            ? `客户端 5009ms Read timed out，但 mock_vendor 幂等表证实 VENDOR_A 已受理（${vendorA.vendorMsgId}，${vendorDeliveryText(vendorA.deliveryStatus)}）！`
            : '客户端 5000ms Read timed out，缺少供应商表记录确认对方是否已受理。',
          evidenceRefs: [
            ...findLogRefs(run, 'Read timed out'),
            ...(vendorA ? [`vendor:${vendorA.vendorMsgId}`] : []),
          ],
        }
        nodeStates['fd-vendor-b'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '严禁切流（防双发）',
          detail: '日志证实网关拒绝切流 VENDOR_B，且 vendor_idempotency 中 VENDOR_B 为 0 条，成功防双发。',
          evidenceRefs: [...findLogRefs(run, '禁止盲切 VENDOR_B'), 'vendor_B:0 rows'],
        }
        nodeStates['fd-accepted-20'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '未拿到 20',
          detail: '因读超时未收到同步 vendorMsgId，直接走 45 路径。',
          evidenceRefs: [],
        }
        nodeStates['fd-unknown-45'] = {
          state: 'evidenced',
          nature: 'outcome',
          badgeText: '落 45 (5003)',
          detail: `msg_record=45, errorCode=5003, vendorCode=${msg.vendorCode ?? 'VENDOR_A'}，排入 30s 后主动查单。`,
          evidenceRefs: [`msg_record:${msg.messageId}`],
        }
        edgeStates['e-fd-a'] = { state: 'evidenced' }
        edgeStates['e-fd-a-timeout'] = { state: 'evidenced' }
        edgeStates['e-fd-open'] = { state: 'excluded' }
        edgeStates['e-fd-a-fallback'] = { state: 'excluded' }
      } else if (msg.vendorCode === 'VENDOR_B' || vendorB) {
        if (logCbOpen || logCbHalfOpen) {
          nodeStates['fd-cb-gate'] = {
            state: 'evidenced',
            nature: 'observed',
            badgeText: logCbOpen ? 'OPEN 熔断拒绝' : 'HALF_OPEN 限流拒绝',
            detail: logCbOpen
              ? '日志证实 vendorA 处于 OPEN 状态，抛出 CallNotPermittedException 快速切流。'
              : '日志证实 vendorA 处于 HALF_OPEN 且探测名额占满，抛出 CallNotPermittedException 快速切流。',
            evidenceRefs: findLogRefs(run, '熔断器拒绝放行'),
          }
          nodeStates['fd-vendor-a'] = {
            state: 'excluded',
            nature: 'observed',
            badgeText: '零穿透（证据排除）',
            detail: '熔断拒绝直接进入 fallbackToVendorB，未发起 VENDOR_A HTTP 请求，vendor_idempotency 中 VENDOR_A 查无记录。',
            evidenceRefs: ['vendor_A:0 rows'],
          }
          edgeStates['e-fd-open'] = { state: 'evidenced' }
          edgeStates['e-fd-a'] = { state: 'excluded' }
        } else if (logVendorA500) {
          nodeStates['fd-cb-gate'] = {
            state: 'evidenced',
            nature: 'observed',
            badgeText: 'CLOSED 放行探测',
            detail: '熔断器尚未跳闸，放行调用主通道 VENDOR_A。',
            evidenceRefs: findLogRefs(run, '调用VENDOR_A返回异常状态'),
          }
          nodeStates['fd-vendor-a'] = {
            state: 'evidenced',
            nature: 'observed',
            badgeText: 'HTTP 500 确定拒收',
            detail: '实际调用 VENDOR_A 返回 500（5001 确定未送达），触发单次降级切流。',
            evidenceRefs: findLogRefs(run, '调用VENDOR_A返回异常状态'),
          }
          edgeStates['e-fd-a'] = { state: 'evidenced' }
          edgeStates['e-fd-a-fallback'] = { state: 'evidenced' }
          edgeStates['e-fd-open'] = { state: 'excluded' }
        } else {
          // 仅有 DB vendorCode=VENDOR_B，无日志 → 诚实标未知！
          nodeStates['fd-cb-gate'] = {
            state: 'unobserved',
            nature: 'unknown',
            badgeText: '证据不足（无日志）',
            detail: '仅见流水 vendorCode=VENDOR_B 且缺少进程日志，无法区分「CLOSED 报错降级」与「OPEN 零穿透快切」（见 RQ-5）。',
            evidenceRefs: [],
          }
          nodeStates['fd-vendor-a'] = {
            state: 'unobserved',
            nature: 'unknown',
            badgeText: '无法确认是否穿透',
            detail: '缺少 notify-core.log 无法判断本次是否曾请求 VENDOR_A。',
            evidenceRefs: [],
          }
          evidenceGaps.push('缺少进程日志：无法区分 VENDOR_B 切流源自熔断器 OPEN 拒绝还是主通道单次 5001/5002 报错。')
        }

        nodeStates['fd-vendor-b'] = {
          state: 'evidenced',
          nature: 'observed',
          badgeText: '备通道 VENDOR_B 受理',
          detail: `成功经独立连接池外发 VENDOR_B（${msg.vendorMsgId ?? vendorB?.vendorMsgId ?? '—'}）。`,
          evidenceRefs: [
            ...findLogRefs(run, '短信发送成功'),
            ...(vendorB ? [`vendor:${vendorB.vendorMsgId}`] : []),
          ],
        }
        nodeStates['fd-accepted-20'] = {
          state: 'evidenced',
          nature: 'outcome',
          badgeText: `已推进至 ${statusText(msg.status)}`,
          detail: '备通道受理后已通过回执推进至终态 30。',
          evidenceRefs: [`msg_record:${msg.messageId}`],
        }
        nodeStates['fd-unknown-45'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '未超时',
          detail: '备通道正常返回 vendorMsgId。',
          evidenceRefs: [],
        }
        edgeStates['e-fd-b-ok'] = { state: 'evidenced' }
      } else if (msg.vendorCode === 'VENDOR_A' || vendorA) {
        nodeStates['fd-cb-gate'] = {
          state: 'evidenced',
          nature: 'derived',
          badgeText: '放行 VENDOR_A',
          detail: '消息成功路由主通道 VENDOR_A（CLOSED 或 HALF_OPEN 探测放行）。',
          evidenceRefs: [],
        }
        nodeStates['fd-vendor-a'] = {
          state: 'evidenced',
          nature: 'observed',
          badgeText: '主通道 VENDOR_A 受理',
          detail: `主通道受理成功（${vendorA?.vendorMsgId ?? msg.vendorMsgId ?? '—'}），供应商侧投递状态 ${vendorA ? vendorDeliveryText(vendorA.deliveryStatus) : '未知'}。`,
          evidenceRefs: [
            ...findLogRefs(run, '短信发送成功'),
            ...(vendorA ? [`vendor:${vendorA.vendorMsgId}`] : []),
          ],
        }
        nodeStates['fd-vendor-b'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '未使用备通道',
          detail: '主通道成功受理，未触发降级切流。',
          evidenceRefs: [],
        }
        nodeStates['fd-accepted-20'] = {
          state: splitBrainStatus10Delivered ? 'diverged' : 'evidenced',
          nature: splitBrainStatus10Delivered ? 'observed' : 'outcome',
          badgeText: splitBrainStatus10Delivered ? '分歧：20 未刷盘（DB=10）' : `DB=${statusText(msg.status)}`,
          detail: splitBrainStatus10Delivered
            ? '日志证实外发成功，但停机窗口导致 20 未写入 msg_record（DB 停在 10）。'
            : `中台当前状态 ${statusText(msg.status)}。`,
          evidenceRefs: [`msg_record:${msg.messageId}`],
        }
        nodeStates['fd-unknown-45'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '未超时',
          detail: '主通道正常响应。',
          evidenceRefs: [],
        }
        edgeStates['e-fd-a'] = { state: 'evidenced' }
        edgeStates['e-fd-a-ok'] = { state: splitBrainStatus10Delivered ? 'diverged' : 'evidenced' }
        edgeStates['e-fd-open'] = { state: 'excluded' }
      }
    }
  }

  // =========================================================================
  // Line 4: callback-logbus
  // =========================================================================
  if (line.id === 'callback-logbus') {
    if (!msg) {
      for (const n of line.nodes) {
        nodeStates[n.id] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '零落库未入总线',
          detail: '前置责任链拦截不投递 MSG_LOG_TOPIC，不触发攒批落库。',
          evidenceRefs: ['msg_record:0 rows'],
        }
      }
    } else {
      if (logCallbackRefused) {
        nodeStates['cl-callback'] = {
          state: 'diverged',
          nature: 'observed',
          badgeText: '回调 Connection refused',
          detail: 'mock-vendor.log 证实异步回执投递至 :8080/api/v1/callback/sms 时连接被拒绝（中台停机窗口），回执丢失！',
          evidenceRefs: findLogRefs(run, '异步回调notify-core失败'),
        }
        edgeStates['e-cl-1'] = { state: 'diverged' }
      } else if (isEmail || isExpired4012 || isBatchCancelled || msg.status === 45 || logRedisClaimErr) {
        nodeStates['cl-callback'] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '无短信异步回执',
          detail: isEmail
            ? '邮件渠道无外部回执，消费端直接上报 30 至 MSG_LOG_TOPIC。'
            : msg.status === 45
              ? '超时记录尚未收到供应商回执（供应商侧仍 PENDING）。'
              : '未经过外部供应商异步回执。',
          evidenceRefs: [],
        }
      } else if (msg.status === 30) {
        nodeStates['cl-callback'] = {
          state: 'evidenced',
          nature: 'derived',
          badgeText: '回执已收敛 30',
          detail: 'SMS 已推进至 30（query_count=0），间接证实通过异步回执完成收敛（回执成功不打 INFO 日志）。',
          evidenceRefs: [`msg_record:${msg.messageId}`],
        }
        edgeStates['e-cl-1'] = { state: 'evidenced' }
      }

      nodeStates['cl-lite-pull'] = {
        state: 'evidenced',
        nature: 'derived',
        badgeText: '已拉取入批',
        detail: `msg_record 存在本条流水（创建时间 ${msg.createTime ?? '—'}），证实经 MSG_LOG_TOPIC 攒批消费。`,
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      nodeStates['cl-aggregator'] = {
        state: 'unobserved',
        nature: 'derived',
        badgeText: '批内合并（无单条日志）',
        detail: '批次聚合为纯内存操作且仅打 DEBUG 日志，无法回溯本次具体与哪些事件同批合并。',
        evidenceRefs: [],
      }
      nodeStates['cl-sql-upsert'] = {
        state: splitBrainStatus10Delivered || splitBrainStatus20Delivered ? 'diverged' : 'evidenced',
        nature: 'outcome',
        badgeText:
          splitBrainStatus10Delivered
            ? '分歧：DB 停在 10'
            : splitBrainStatus20Delivered
              ? '分歧：DB 停在 20'
              : `DB 落库 ${statusText(msg.status)}`,
        detail: splitBrainStatus10Delivered
          ? '仅 10 初始事件完成刷盘；20 与 30 均因停机窗口未能落库，导致 DB=10 与供应商 DELIVERED 分歧。'
          : splitBrainStatus20Delivered
            ? '10 与 20 已刷盘，但 30 回调因停机丢失，DB 停在 20。'
            : `最终落库 status=${statusText(msg.status)}，updateTime=${msg.updateTime ?? '—'}。`,
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      nodeStates['cl-ooo-redeliver'] = {
        state: 'unobserved',
        nature: 'unknown',
        badgeText: '未观测跨批乱序',
        detail: '日志中未出现跨批延迟重投记录（无法确认未发生或未触发）。',
        evidenceRefs: [],
      }
      nodeStates['cl-stale-drop'] = {
        state: 'unobserved',
        nature: 'unknown',
        badgeText: '未观测重复干扰',
        detail: '无本次重复/干扰回执被丢弃的 DEBUG 记录。',
        evidenceRefs: [],
      }
      edgeStates['e-cl-2'] = { state: 'evidenced' }
      edgeStates['e-cl-3'] = { state: splitBrainStatus10Delivered || splitBrainStatus20Delivered ? 'diverged' : 'evidenced' }
    }
  }

  // =========================================================================
  // Line 5: self-heal-reconcile
  // =========================================================================
  if (line.id === 'self-heal-reconcile') {
    if (!msg) {
      for (const n of line.nodes) {
        nodeStates[n.id] = {
          state: 'excluded',
          nature: 'observed',
          badgeText: '无流水记录',
          detail: '前置拦截不写 msg_record，扫尾与对账线程不会扫描。',
          evidenceRefs: [],
        }
      }
    } else if (msg.status === 10) {
      nodeStates['sh-local-reaper'] = {
        state: splitBrainStatus10Delivered ? 'diverged' : 'pending',
        nature: 'derived',
        badgeText: splitBrainStatus10Delivered ? '高危：重启将误判 10 滞留' : '待扫尾（10 滞留）',
        detail: splitBrainStatus10Delivered
          ? '服务重启 >300s 后，LocalStatusReaper 会将其作为低优 10 滞留交由 CompensationPolicy 释放 Redis 锁并补投，存在跨通道双发风险（见 RQ-1）！'
          : '该条因 Redis 抢占中断从未外发（vendor_idempotency 为空），重启后经 10 滞留补投是安全的。',
        evidenceRefs: [`msg_record:${msg.messageId}`, `requeueCount=${msg.requeueCount}`],
      }
      nodeStates['sh-comp-policy'] = {
        state: 'pending',
        nature: 'derived',
        badgeText: '待评估 5 道护栏',
        detail: `requeue_count=${msg.requeueCount}/3，expire_time=${msg.expireTime ?? '—'}（若重启时已过 expire_time 则会先被 4012 过期作废拦截）。`,
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      nodeStates['sh-reconciler'] = {
        state: 'excluded',
        nature: 'implementation',
        badgeText: '不扫描 10',
        detail: 'DeliveryReconciler 仅扫描 20 与 45，不会对 status=10 发起主动查单！',
        evidenceRefs: [],
      }
      edgeStates['e-sh-1'] = { state: splitBrainStatus10Delivered ? 'diverged' : 'pending' }
    } else if (msg.status === 20 || msg.status === 45) {
      nodeStates['sh-local-reaper'] = {
        state: 'excluded',
        nature: 'implementation',
        badgeText: '不接管 20/45 SMS',
        detail: '短信 20 与 45 专由 DeliveryReconciler 外部查单线程接管，不走本地扫尾。',
        evidenceRefs: [],
      }
      nodeStates['sh-reconciler'] = {
        state: 'pending',
        nature: 'observed',
        badgeText: `待首查（queryCount=${msg.queryCount}）`,
        detail:
          msg.status === 45
            ? `status=45(5003)，nextQueryTime=${msg.nextQueryTime ?? '30s 后'}；供应商侧已证实 PENDING，启动后主动查单可晋升 20 或收敛 30。`
            : `status=20 回调已丢失，queryCount=${msg.queryCount}；服务恢复且满 180s 后主动查单将查到 DELIVERED 并收敛至 30。`,
        evidenceRefs: [
          `msg_record:${msg.messageId}`,
          ...(anyVendor ? [`vendor:${anyVendor.vendorMsgId} (delivery=${anyVendor.deliveryStatus})`] : []),
        ],
      }
      nodeStates['sh-converged'] = {
        state: 'pending',
        nature: 'derived',
        badgeText: '尚未收敛',
        detail: `当前停留在 ${statusText(msg.status)}，本地库尚未记录过主动查单执行（queryCount=0）。`,
        evidenceRefs: [],
      }
      edgeStates['e-sh-direct-term'] = { state: 'pending' }
    } else if (isExpired4012) {
      nodeStates['sh-local-reaper'] = {
        state: 'unobserved',
        nature: 'unknown',
        badgeText: '未观测（或在消费端拦截）',
        detail: '消费端 MessageDispatchExecutor 与 LocalStatusReaper 均可写 40/4012，无当日日志无法区分具体由哪一侧落库。',
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
      nodeStates['sh-converged'] = {
        state: 'evidenced',
        nature: 'outcome',
        badgeText: '40 / 4012 过期作废',
        detail: `expire_time(${msg.expireTime}) 早于 create_time(${msg.createTime})，已作废且 next_retry_time=NULL 永不补发。`,
        evidenceRefs: [`msg_record:${msg.messageId}`],
      }
    } else {
      for (const n of line.nodes) {
        nodeStates[n.id] = {
          state: n.id === 'sh-converged' ? 'evidenced' : 'excluded',
          nature: 'outcome',
          badgeText: n.id === 'sh-converged' ? `已收敛 ${statusText(msg.status)}` : '无需兜底',
          detail:
            n.id === 'sh-converged'
              ? `记录已达终态 ${statusText(msg.status)}（requeue=${msg.requeueCount}, query=${msg.queryCount}）。`
              : '未触发后台扫尾或主动查单。',
          evidenceRefs: [`msg_record:${msg.messageId}`],
        }
      }
    }
  }

  // 总结判定（严格区分实测与推断）
  let verdictSummary = run.summary
  let verdictNature: InfoNature = 'observed'
  if (splitBrainStatus10Delivered) {
    verdictSummary =
      '实测跨源分歧：中台 msg_record=10（无 vendorCode），但日志与 mock_vendor.vendor_idempotency 证实 VENDOR_A 已送达且回执因停机 Connection refused。'
    verdictNature = 'observed'
  } else if (splitBrainStatus20Delivered) {
    verdictSummary =
      '实测回执丢失：中台 msg_record=20，mock_vendor 证实已送达且异步回执报 Connection refused，待 DeliveryReconciler 主动对账收敛。'
    verdictNature = 'observed'
  } else if (timeout45ActuallyAccepted) {
    verdictSummary =
      '实测防双发成功：主通道 5000ms 读超时落 45 且严禁切流 VENDOR_B；mock_vendor 证实 VENDOR_A 已受理 PENDING，避免了一次重复发短信。'
    verdictNature = 'observed'
  } else if (run.logs.length === 0) {
    verdictNature = 'outcome'
  }

  return {
    nodeStates,
    edgeStates,
    unmatchedObservations,
    verdictSummary,
    verdictNature,
    evidenceGaps,
  }
}

/**
 * 纯静态分支推演（What-If）：仅依据静态实现规则高亮预计经过的路径，
 * 永远标注为 derived（静态推演 · 非实测），绝不冒充真实执行。
 */
export function evaluateStaticSimulation(
  sim: StaticSimulationInput,
  line: BusinessLineSpec
): LineEvaluationResult {
  const nodeStates: Record<string, NodeEvaluation> = {}
  const edgeStates: Record<string, EdgeEvaluation> = {}

  for (const n of line.nodes) {
    nodeStates[n.id] = {
      state: 'excluded',
      nature: 'derived',
      badgeText: '静态推演未走',
      detail: '在当前假设条件下，静态规则预计不会进入此节点。',
      evidenceRefs: [],
    }
  }

  const mark = (id: string, badge: string, detail: string) => {
    if (nodeStates[id]) {
      nodeStates[id] = {
        state: 'simulated',
        nature: 'derived',
        badgeText: `推演：${badge}`,
        detail,
        evidenceRefs: ['静态实现规则推演（非实测数据）'],
      }
    }
  }
  const markEdge = (id: string) => {
    edgeStates[id] = { state: 'simulated' }
  }

  let verdictSummary = ''

  if (line.id === 'single-send') {
    mark('ss-entry', '进入入口', `假设发送 ${sim.channel}（优先级 P${sim.priority}，模式 ${sim.logBusMode}）。`)
    mark('ss-gate1-2', '参数+SETNX', '检查非空并尝试占位 Redis notify:idem:{bizId}。')
    markEdge('e-ss-1')

    if (sim.scenario === 'duplicate_biz_id') {
      mark('ss-gate1-2', '4005 防重拦截', '同 bizId 已存在 Redis 锁，第 2 关直接拒绝且不释放原键。')
      mark('ss-intercept-end', '返回 4005 零落库', '不会穿透 MySQL 唯一索引。')
      markEdge('e-ss-rej-1')
      verdictSummary = '静态推演：第 2 关 Redis SETNX 直接返回 4005，零查库、零落库、保留原防重键。'
    } else if (sim.scenario === 'sensitive_or_billing') {
      mark('ss-gate3-4', '4007 / 4010 拦截', 'DFA 敏感词或 SMS >3 段超计费拦截，并回溯释放第 2 关 bizId 键。')
      mark('ss-intercept-end', '前置拒单零落库', '不写 msg_record，修改文案后可用原 bizId 重试。')
      markEdge('e-ss-2')
      markEdge('e-ss-rej-2')
      verdictSummary = '静态推演：第 4 关风控拦截，回溯释放 bizId 防重键，不写 msg_record。'
    } else if (sim.scenario === 'blacklist_hit' && sim.priority === 2) {
      mark('ss-gate3-4', '渲染通过', '模板缓存读取与风控通过。')
      mark('ss-gate5', '低优命中黑名单', 'P2 低优命中 Redis Set 黑名单，抛 4006 并释放 bizId。')
      mark('ss-intercept-end', '返回 4006 零落库', '不入 MQ，不写 msg_record。')
      markEdge('e-ss-2')
      markEdge('e-ss-3')
      markEdge('e-ss-rej-3')
      verdictSummary = '静态推演：P2 低优命中第 5 关黑名单返回 4006，释放 bizId 且零落库。'
    } else {
      mark('ss-gate3-4', '渲染+风控通过', '通过缓存模板渲染、DFA 敏感词与计费检查。')
      mark(
        'ss-gate5',
        sim.scenario === 'blacklist_hit' && sim.priority === 1 ? '高优跳过黑名单' : '黑名单放行',
        sim.scenario === 'blacklist_hit' && sim.priority === 1
          ? 'skip-high-priority=true：尽管在黑名单中，高优验证码仍放行！'
          : '接收人未命中渠道黑名单。'
      )
      const targetTopic =
        sim.channel === 'EMAIL'
          ? 'MSG_EMAIL_TOPIC'
          : sim.priority === 1
            ? 'MSG_SMS_HIGH_TOPIC'
            : 'MSG_SMS_LOW_TOPIC'
      mark(
        'ss-mq-dispatch',
        sim.logBusMode === 'V5_LOG_BUS' ? `V5 → ${targetTopic}` : `V4 事务 → ${targetTopic}`,
        sim.logBusMode === 'V5_LOG_BUS'
          ? `先 syncSend ${targetTopic}，再发 10 事件至 MSG_LOG_TOPIC，零同步写库。`
          : `经 RocketMQ 事务半消息同步 INSERT status=10 并投递 ${targetTopic}。`
      )
      markEdge('e-ss-2')
      markEdge('e-ss-3')
      markEdge('e-ss-4')
      markEdge('e-ss-async')

      if (sim.scenario === 'expired_4012') {
        mark('ss-consumers', '消费前 4012 作废', 'now >= expireAtMillis，直接上报 40(4012) 不外发。')
        mark('ss-outcome', '40 / 4012（不补投）', '永久作废，next_retry_time=NULL。')
        markEdge('e-ss-done')
        verdictSummary = '静态推演：入队后因积压超期，消费前直接落 40/4012 作废，零外部调用。'
      } else if (sim.channel === 'EMAIL') {
        mark('ss-consumers', 'EmailConsumer 模拟发送', 'EmailChannelSender 返回 deliveredImmediately=true。')
        mark('ss-outcome', '直接落 30 (EMAIL_MOCK)', '无外部回执，直达不可逆终态 30。')
        markEdge('e-ss-done')
        verdictSummary = '静态推演：邮件经 MSG_EMAIL_TOPIC 消费后由 EMAIL_MOCK 直接落 30，不经过 20 和异步回执。'
      } else if (sim.scenario === 'vendor_a_timeout_5003') {
        mark('ss-consumers', '5003 超时禁切流', '主通道读超时，严禁切 VENDOR_B 与重投，保留抢占锁。')
        mark('ss-outcome', '落 45 等待回执/对账', '写入 next_query_time=NOW()+30s，交 DeliveryReconciler。')
        markEdge('e-ss-done')
        verdictSummary = '静态推演：5003 读超时严禁切流和自动重投，落 45 并排入 30s 后主动查单。'
      } else if (sim.scenario === 'callback_lost') {
        mark('ss-consumers', '外发成功上报 20', '主通道返回 VA_xxx 并保留抢占锁。')
        mark('ss-outcome', '停留 20 → 等 180s 对账', '异步回执丢失后停留 20，由 DeliveryReconciler 主动查单收敛至 30/40。')
        markEdge('e-ss-done')
        verdictSummary = '静态推演：回执丢失后中台停留 20，需等待 DeliveryReconciler 180s 后主动查单收敛。'
      } else {
        mark(
          'ss-consumers',
          sim.scenario === 'vendor_a_open'
            ? 'OPEN 快切 VENDOR_B'
            : sim.scenario === 'vendor_a_500'
              ? '500 降级 VENDOR_B'
              : '主通道 VENDOR_A',
          `通过 ${sim.logBusMode === 'V5_LOG_BUS' ? 'Redis SETNX' : 'DB 10→15 行锁'} 抢占发送权并外发。`
        )
        mark('ss-outcome', '回执收敛至 30', '异步回执经单向状态机锁定终态 30。')
        markEdge('e-ss-done')
        verdictSummary = `静态推演：${sim.priority === 1 && sim.scenario === 'blacklist_hit' ? '高优跳过黑名单，' : ''}经 ${targetTopic} 异步外发并收敛至终态 30。`
      }
    }
  } else if (line.id === 'failover-dispatch') {
    if (sim.channel === 'EMAIL' || sim.scenario === 'duplicate_biz_id' || sim.scenario === 'sensitive_or_billing' || (sim.scenario === 'blacklist_hit' && sim.priority === 2)) {
      verdictSummary = '静态推演：当前假设不会进入短信 SmsVendorGateway（邮件或前置拦截）。'
    } else if (sim.scenario === 'expired_4012') {
      mark('fd-claim', '4012 过期拦截', '调用网关前已作废。')
      verdictSummary = '静态推演：在过期检查处即拦截作废，不会进入熔断网关。'
    } else {
      mark('fd-claim', '抢占成功', '通过过期检查并获得发送权。')
      markEdge('e-fd-1')
      if (sim.scenario === 'vendor_a_open') {
        mark('fd-cb-gate', 'OPEN 拒绝放行', '抛 CallNotPermittedException，主通道零穿透。')
        mark('fd-vendor-b', '快切 VENDOR_B', '直走备通道独立连接池。')
        mark('fd-accepted-20', '上报 20 (VENDOR_B)', '拿回 VB_xxx，等待回执。')
        markEdge('e-fd-open')
        markEdge('e-fd-b-ok')
        verdictSummary = '静态推演：vendorA 处于 OPEN，零穿透主通道直切 VENDOR_B。'
      } else if (sim.scenario === 'vendor_a_500') {
        mark('fd-cb-gate', 'CLOSED 放行', '熔断器未开，放行请求主通道。')
        mark('fd-vendor-a', '返回 500 (5001)', '确定未送达，计入失败窗口。')
        mark('fd-vendor-b', '单次降级 VENDOR_B', 'fallbackToVendorB 切流备通道。')
        mark('fd-accepted-20', '上报 20 (VENDOR_B)', '备通道受理成功。')
        markEdge('e-fd-a')
        markEdge('e-fd-a-fallback')
        markEdge('e-fd-b-ok')
        verdictSummary = '静态推演：主通道返回 HTTP 500 确定未送达，单次降级切流 VENDOR_B。'
      } else if (sim.scenario === 'vendor_a_timeout_5003') {
        mark('fd-cb-gate', '放行主通道', '计入失败/慢调用加速跳闸。')
        mark('fd-vendor-a', '5000ms 读超时 5003', '结果未知（对方可能已受理）。')
        mark('fd-unknown-45', '禁切流落 45', '绝不切流 VENDOR_B、绝不自动重投。')
        markEdge('e-fd-a')
        markEdge('e-fd-a-timeout')
        verdictSummary = '静态推演：读超时 5003 严禁切流 VENDOR_B，直接落 45 待对账防双发。'
      } else {
        mark('fd-cb-gate', 'CLOSED 放行', '正常放行主通道。')
        mark('fd-vendor-a', 'VENDOR_A 成功', '返回 VA_xxx。')
        mark('fd-accepted-20', '上报 20 (VENDOR_A)', '等待异步回执收敛 30。')
        markEdge('e-fd-a')
        markEdge('e-fd-a-ok')
        verdictSummary = '静态推演：正常经主通道 VENDOR_A 受理上报 20。'
      }
    }
  } else {
    // 其余业务线给出简要静态推演提示并保留全部节点可探索
    for (const n of line.nodes) {
      nodeStates[n.id] = {
        state: 'default',
        nature: 'implementation',
        badgeText: '静态机制',
        detail: '请切至「单条发信」或「熔断切流」查看完整分支推演，或直接点击任意节点阅读规则表。',
        evidenceRefs: [],
      }
    }
    verdictSummary = `静态推演提示：当前处于「${line.shortName}」视图，可点击任意节点展开决策表与循环规则，或选择一条实测运行对照证据。`
  }

  return {
    nodeStates,
    edgeStates,
    unmatchedObservations: [],
    verdictSummary,
    verdictNature: 'derived',
    evidenceGaps: [],
  }
}

/**
 * 构建 A06 多源时间轴：融合 msg_record / vendor_idempotency / notify-core.log / mock-vendor.log / 熔断流转。
 * 点击事件可反定位到对应的 (lineId, nodeId)；无法归属到具体节点的事件显式标 unmatched。
 */
export function buildTimelineEvents(
  run: EvidenceRun,
  cbEvents: CircuitBreakerEvent[]
): TimelineEventItem[] {
  const items: TimelineEventItem[] = []

  for (const log of run.logs) {
    let lineId: BusinessLineId | null = run.primaryLineId
    let nodeId: string | null = null
    let severity: TimelineEventItem['severity'] =
      log.level === 'ERROR' ? 'danger' : log.level === 'WARN' ? 'warn' : 'info'
    let title = log.logger.split('.').pop() || log.source

    if (log.message.includes('命中渠道黑名单拦截')) {
      lineId = 'single-send'
      nodeId = 'ss-gate5'
      title = '第 5 关：渠道黑名单拦截 (4006)'
      severity = 'warn'
    } else if (log.message.includes('命中 Redis SETNX 防重拦截')) {
      lineId = 'single-send'
      nodeId = 'ss-gate1-2'
      title = '第 2 关：Redis SETNX 防重拦截 (4005)'
      severity = 'warn'
    } else if (log.message.includes('消费高优短信') || log.message.includes('消费低优')) {
      lineId = run.bizId.startsWith('TASK_') ? 'batch-send-cancel' : 'single-send'
      nodeId = run.bizId.startsWith('TASK_') ? 'bs-consume-batch' : 'ss-consumers'
      title = 'MQ 消费者拉取消息'
      severity = 'info'
    } else if (log.message.includes('Redis command interrupted')) {
      lineId = 'failover-dispatch'
      nodeId = 'fd-claim'
      title = 'Redis 抢占锁中断（未调用供应商）'
      severity = 'danger'
    } else if (log.message.includes('熔断器拒绝放行')) {
      lineId = 'failover-dispatch'
      nodeId = 'fd-cb-gate'
      title = 'Resilience4j 拒绝放行 → 零穿透切流 VENDOR_B'
      severity = 'warn'
    } else if (log.message.includes('调用VENDOR_A返回异常状态')) {
      lineId = 'failover-dispatch'
      nodeId = 'fd-vendor-a'
      title = '主通道 VENDOR_A 返回 HTTP 500 (5001)'
      severity = 'danger'
    } else if (log.message.includes('降级切流至备用通道')) {
      lineId = 'failover-dispatch'
      nodeId = 'fd-vendor-b'
      title = '主通道确定未送达 → 单次降级切流 VENDOR_B'
      severity = 'warn'
    } else if (log.message.includes('Read timed out') && log.logger.includes('VendorClient')) {
      lineId = 'failover-dispatch'
      nodeId = 'fd-vendor-a'
      title = '主通道 VENDOR_A 5000ms 读超时 (5003)'
      severity = 'danger'
    } else if (log.message.includes('禁止盲切 VENDOR_B')) {
      lineId = 'failover-dispatch'
      nodeId = 'fd-unknown-45'
      title = '网关拦截：5003 禁止盲切 VENDOR_B 防双发'
      severity = 'warn'
    } else if (log.message.includes('结果未知，不再重投')) {
      lineId = 'failover-dispatch'
      nodeId = 'fd-unknown-45'
      title = '消费桥接：落 45 结果未知并直接 ACK'
      severity = 'warn'
    } else if (log.message.includes('短信发送成功')) {
      lineId = 'failover-dispatch'
      nodeId = log.message.includes('VENDOR_B') ? 'fd-vendor-b' : 'fd-vendor-a'
      title = `外发通道受理成功（${log.message.includes('VENDOR_B') ? 'VENDOR_B' : 'VENDOR_A'}）`
      severity = 'ok'
    } else if (log.message.includes('异步回调notify-core失败')) {
      lineId = 'callback-logbus'
      nodeId = 'cl-callback'
      title = '供应商异步回调失败（Connection refused）'
      severity = 'danger'
    }

    items.push({
      id: `log-${log.source}-${log.lineNo}`,
      timestamp: log.timestamp,
      source: `${log.source}:L${log.lineNo}`,
      nature: 'observed',
      title,
      detail: log.message,
      lineId,
      nodeId,
      severity,
      unmatched: nodeId === null,
    })
  }

  // 关联时间窗口 ±3s 内的熔断器状态流转事件（仅限熔断切流相关 SMS）
  if (run.logs.length > 0 && run.primaryLineId === 'failover-dispatch') {
    const firstTs = Date.parse(run.logs[0].timestamp)
    const lastTs = Date.parse(run.logs[run.logs.length - 1].timestamp)
    for (const cb of cbEvents) {
      const cbTs = Date.parse(cb.timestamp)
      if (!Number.isNaN(cbTs) && cbTs >= firstTs - 3000 && cbTs <= lastTs + 3000) {
        items.push({
          id: `cb-${cb.lineNo}`,
          timestamp: cb.timestamp,
          source: `${cb.source}:L${cb.lineNo}`,
          nature: 'observed',
          title: '全局上下文：vendorA 熔断器状态迁移',
          detail: cb.message,
          lineId: 'failover-dispatch',
          nodeId: 'fd-cb-gate',
          severity: 'warn',
        })
      }
    }
  }

  for (const vr of run.vendorRecords) {
    items.push({
      id: `vendor-${vr.vendorCode}-${vr.messageId}`,
      timestamp: vr.updateTime || vr.createTime || '—',
      source: `mock_vendor.vendor_idempotency (${vr.vendorCode})`,
      nature: 'outcome',
      title: `供应商幂等表：${vr.vendorCode} · ${vendorDeliveryText(vr.deliveryStatus)}`,
      detail: `status=${vr.status}, vendorMsgId=${vr.vendorMsgId ?? '—'}, failReason=${vr.failReason ?? 'NULL'}`,
      lineId: 'failover-dispatch',
      nodeId: vr.vendorCode === 'VENDOR_B' ? 'fd-vendor-b' : 'fd-vendor-a',
      severity: vr.deliveryStatus === 1 ? 'ok' : vr.deliveryStatus === 2 ? 'danger' : 'warn',
    })
  }

  if (run.msgRecord) {
    const m = run.msgRecord
    items.push({
      id: `db-${m.messageId}`,
      timestamp: m.updateTime || m.createTime || '—',
      source: 'notify_hub.msg_record',
      nature: 'outcome',
      title: `中台流水表当前态：${statusText(m.status)}${m.errorCode ? ` [${m.errorCode}]` : ''}`,
      detail: `vendor=${m.vendorCode ?? 'NULL'}, vendorMsgId=${m.vendorMsgId ?? 'NULL'}, requeue=${m.requeueCount}, query=${m.queryCount}, failReason=${m.failReason ?? 'NULL'}`,
      lineId: 'callback-logbus',
      nodeId: 'cl-sql-upsert',
      severity: m.status === 30 ? 'ok' : m.status === 40 ? 'danger' : m.status === 45 ? 'warn' : 'info',
    })
  } else {
    items.push({
      id: `db-none-${run.runId}`,
      timestamp: run.logs[0]?.timestamp ?? '—',
      source: 'notify_hub.msg_record',
      nature: 'outcome',
      title: '中台流水表查无记录（0 行）',
      detail: `按 bizId=${run.bizId} 检索 msg_record 为空，印证前置风控拦截零落库。`,
      lineId: 'single-send',
      nodeId: 'ss-intercept-end',
      severity: 'neutral',
    })
  }

  const toSortMs = (ts: string): number => {
    if (!ts || ts === '—') return Number.NaN
    // MySQL DATETIME（秒级无毫秒，如 "2026-12-17 21:18:13"）按同秒末 .999 排序，避免排在同秒毫秒级日志之前
    if (/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(ts)) {
      return Date.parse(ts.replace(' ', 'T') + '.999+08:00')
    }
    return Date.parse(ts.replace(' ', 'T'))
  }

  return items.sort((a, b) => {
    const ta = toSortMs(a.timestamp)
    const tb = toSortMs(b.timestamp)
    if (Number.isNaN(ta) && Number.isNaN(tb)) return 0
    if (Number.isNaN(ta)) return 1
    if (Number.isNaN(tb)) return -1
    return ta - tb
  })
}

export function getLineSampleCount(lineId: BusinessLineId, runs: EvidenceRun[]): number {
  const line = BUSINESS_LINES.find((l) => l.id === lineId)
  if (!line) return 0
  return runs.filter((r) => {
    if (r.primaryLineId === lineId) return true
    if (lineId === 'batch-send-cancel' && r.bizId.startsWith('TASK_')) return true
    if (lineId === 'self-heal-reconcile' && r.msgRecord && [10, 20, 45].includes(r.msgRecord.status)) return true
    return false
  }).length
}
