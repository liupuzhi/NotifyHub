export type InfoNature =
  | 'spec'
  | 'implementation'
  | 'observed'
  | 'outcome'
  | 'derived'
  | 'unknown'

export type BusinessLineId =
  | 'single-send'
  | 'batch-send-cancel'
  | 'failover-dispatch'
  | 'callback-logbus'
  | 'self-heal-reconcile'

export type NodeKind =
  | 'entry'
  | 'gate'
  | 'process'
  | 'decision'
  | 'async_boundary'
  | 'external'
  | 'storage'
  | 'terminal'

export type SideEffectTag =
  | '无持久化'
  | '读/写 Redis'
  | '读/写 Caffeine'
  | '投递 RocketMQ'
  | '外部 HTTP 调用'
  | '写 MySQL'
  | '广播刷新'

export interface CodeAnchor {
  filePath: string
  lines: string
  symbol: string
  note: string
  configKeys?: string[]
  testFile?: string
}

export interface DecisionRuleRow {
  condition: string
  action: string
  nextOutcome: string
  codeOrStatus: string
}

export interface FlowNodeSpec {
  id: string
  lineId: BusinessLineId
  stepBadge: string
  label: string
  subtitle: string
  kind: NodeKind
  owner: string
  x: number
  y: number
  width?: number
  sideEffects: SideEffectTag[]
  sharedWithLines?: BusinessLineId[]
  mechanism: {
    responsibility: string
    inputs: string[]
    outputs: string[]
    stateChange: string
    failureBehavior: string
    rules: DecisionRuleRow[]
    specVsImplNote?: {
      spec: string
      impl: string
      divergenceWarning?: string
    }
  }
  codeAnchors: CodeAnchor[]
}

export interface LoopMetadata {
  unit: string
  stateDelta: string
  continueCondition: string
  returnTarget: string
  exitCondition: string
  loopType: 'iteration' | 'retry' | 'scheduled_sweep'
}

export interface FlowEdgeSpec {
  id: string
  lineId: BusinessLineId
  from: string
  to: string
  label: string
  condition?: string
  kind: 'main' | 'branch' | 'loop' | 'reject' | 'async'
  loopMeta?: LoopMetadata
  pathHint?: 'straight' | 'curve-top' | 'curve-bottom' | 'elbow'
}

export interface BusinessLineSpec {
  id: BusinessLineId
  name: string
  shortName: string
  summary: string
  entrypoints: string[]
  triggers: string
  persistencePoint: string
  completionCriteria: string
  feedbackTarget: string
  sharedObjects: string[]
  canvasWidth: number
  canvasHeight: number
  defaultNodeId: string
  nodes: FlowNodeSpec[]
  edges: FlowEdgeSpec[]
}

export interface ReviewQuestionSpec {
  id: string
  lineId: BusinessLineId
  nodeId: string
  edgeId?: string
  severity: 'high' | 'medium' | 'info'
  title: string
  surfaceSymptom: string
  expectedSpec: string
  expectedSource: string
  divergencePoint: string
  distinguishingEvidence: string[]
  evidenceGap: string
  sampleRunIds: string[]
  contrastPairs?: Array<{
    leftRunId: string
    leftLabel: string
    rightRunId: string
    rightLabel: string
    whyCompare: string
  }>
}

export interface SnapshotLogEntry {
  source: 'notify-core.log' | 'mock-vendor.log' | string
  lineNo: number
  timestamp: string
  level: string
  thread: string
  logger: string
  message: string
}

export interface SnapshotMsgRecord {
  messageId: string
  bizId: string
  templateCode: string
  channelType: string | null
  priority: number | null
  receiverMasked: string
  renderedContentSanitized: string
  vendorCode: string | null
  vendorMsgId: string | null
  status: number
  failReason: string | null
  errorCode: number | null
  expireTime: string | null
  requeueCount: number
  queryCount: number
  nextQueryTime: string | null
  nextRetryTime: string | null
  createTime: string | null
  updateTime: string | null
}

export interface SnapshotVendorRecord {
  vendorCode: string
  messageId: string
  receiverMasked: string
  contentHash: string
  status: number
  vendorMsgId: string | null
  deliveryStatus: number
  failReason: string | null
  createTime: string | null
  updateTime: string | null
}

export interface SnapshotBatchTask {
  taskId: string
  templateCode: string
  fileName: string | null
  status: string
  totalLines: number
  validCount: number
  invalidCount: number
  blacklistedCount: number
  dispatchedBatches: number
  dispatchedItems: number
  failReason: string | null
  cancelledAt: string | null
  createTime: string | null
  updateTime: string | null
}

export interface EvidenceRun {
  runId: string
  messageId: string | null
  bizId: string
  title: string
  category: 'normal' | 'intercepted' | 'failover' | 'anomaly' | 'divergence' | 'live'
  primaryLineId: BusinessLineId
  relatedQuestions: string[]
  summary: string
  dataOrigin: 'real_local_snapshot' | 'uploaded_snapshot' | 'live_admin_api'
  msgRecord: SnapshotMsgRecord | null
  vendorRecords: SnapshotVendorRecord[]
  batchTask: SnapshotBatchTask | null
  logs: SnapshotLogEntry[]
  missingSources?: string[]
}

export interface GlobalBreakdownRow {
  channelType: string
  priority: number
  vendorCode: string | null
  status: number
  errorCode: number | null
  count: number
}

export interface VendorBreakdownRow {
  vendorCode: string
  status: number
  deliveryStatus: number
  count: number
}

export interface CircuitBreakerEvent {
  timestamp: string
  source: string
  lineNo: number
  message: string
}

export interface SnapshotPayload {
  schemaVersion: string
  generatedAt: string
  gitCommit: string
  sourceDescription: string
  coverageNotes: {
    fullDbRecordCount: number
    curatedRunCount: number
    vendorIdempotencyCount: number
    coreLogLinesScanned: number
    vendorLogLinesScanned: number
    knownGaps: string[]
  }
  globalStats: {
    totalMsgRecords: number
    msgBreakdown: GlobalBreakdownRow[]
    vendorBreakdown: VendorBreakdownRow[]
    templates: Array<{
      templateCode: string
      channelType: string
      priority: number
      ttlSeconds: number | null
      content: string
      status: number
    }>
    batchTasks: SnapshotBatchTask[]
  }
  circuitBreakerEvents: CircuitBreakerEvent[]
  runs: EvidenceRun[]
}

export type NodeEvalState =
  | 'default'
  | 'evidenced'
  | 'diverged'
  | 'pending'
  | 'excluded'
  | 'unobserved'
  | 'simulated'

export interface NodeEvaluation {
  state: NodeEvalState
  nature: InfoNature
  badgeText: string
  detail: string
  evidenceRefs: string[]
}

export interface EdgeEvaluation {
  state: NodeEvalState
  reason?: string
}

export interface LineEvaluationResult {
  nodeStates: Record<string, NodeEvaluation>
  edgeStates: Record<string, EdgeEvaluation>
  unmatchedObservations: Array<{
    source: string
    summary: string
    reason: string
  }>
  verdictSummary: string
  verdictNature: InfoNature
  evidenceGaps: string[]
}

export interface TimelineEventItem {
  id: string
  timestamp: string
  source: string
  nature: InfoNature
  title: string
  detail: string
  lineId: BusinessLineId | null
  nodeId: string | null
  severity: 'ok' | 'info' | 'warn' | 'danger' | 'neutral'
  unmatched?: boolean
}

export interface StaticSimulationInput {
  channel: 'SMS' | 'EMAIL'
  priority: 1 | 2
  logBusMode: 'V5_LOG_BUS' | 'V4_SYNC_DB'
  scenario:
    | 'normal'
    | 'duplicate_biz_id'
    | 'blacklist_hit'
    | 'sensitive_or_billing'
    | 'vendor_a_500'
    | 'vendor_a_open'
    | 'vendor_a_timeout_5003'
    | 'callback_lost'
    | 'expired_4012'
    | 'batch_cancelled'
}

export interface NavigationOrigin {
  label: string
  lineId: BusinessLineId
  nodeId: string
  questionId?: string | null
  runId?: string | null
}
