export interface ApiResult<T> {
  code: number
  message: string
  data: T
}

export interface PageResp<T> {
  records: T[]
  total: number
  page: number
  size: number
  pages: number
}

export interface AdminCapabilities {
  authEnabled: boolean
  chaosLabEnabled: boolean
  maxSmsSegments: number
  blacklistSkipHighPriority: boolean
  highPriorityDefaultTtlSeconds: number
  lowPriorityDefaultTtlSeconds: number
  emailDefaultTtlSeconds: number
}

export interface AdminLoginResp {
  token: string
  username: string
  expiresAtEpochSeconds: number
  expiresInSeconds: number
}

export interface AdminMeResp {
  username: string
  authEnabled: boolean
}

export type ChannelType = 'SMS' | 'EMAIL'

export interface AdminTemplate {
  id: number
  templateCode: string
  channelType: ChannelType
  priority: 1 | 2
  ttlSeconds: number | null
  content: string
  status: 0 | 1
  placeholders: string[]
  createTime: string
  updateTime: string
}

export interface TemplateCreateReq {
  templateCode: string
  channelType: ChannelType
  priority: 1 | 2
  ttlSeconds?: number | null
  content: string
  status?: 0 | 1
}

export interface TemplateUpdateReq {
  channelType?: ChannelType
  priority?: 1 | 2
  ttlSeconds?: number | null
  content?: string
  status?: 0 | 1
}

export type MsgStatusCode = 10 | 15 | 20 | 30 | 40 | 45

export interface MsgRecord {
  id: number
  messageId: string
  bizId: string
  templateCode: string
  channelType: ChannelType | null
  priority: number | null
  receiver: string
  renderedContent: string
  vendorCode: string | null
  vendorMsgId: string | null
  status: MsgStatusCode
  failReason: string | null
  errorCode: number | null
  expireTime: string | null
  requeueCount: number | null
  queryCount: number | null
  nextQueryTime: string | null
  nextRetryTime: string | null
  createTime: string
  updateTime: string
}

export interface MessageSendReq {
  bizId: string
  templateCode: string
  receiver: string
  params?: Record<string, string>
  ttlSeconds?: number | null
}

export interface MessageSendResp {
  messageId: string
  status: MsgStatusCode
}

export interface AdminReconcileResp {
  messageId: string
  previousStatus: number
  currentStatus: number
  vendorQueryStatus: string
  updated: boolean
  record: MsgRecord | null
}

export type BatchTaskStatus = 'RUNNING' | 'COMPLETED' | 'CANCELLED' | 'FAILED'

export interface AdminBatchTask {
  taskId: string
  templateCode: string
  fileName: string | null
  status: BatchTaskStatus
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
  totalTracked: number
  deliveredCount: number
  cancelledFailedCount: number
  otherFailedCount: number
  inFlightCount: number
  unknownCount: number
  canCancel: boolean
}

export interface BatchTaskSubmitResp {
  taskId: string
  templateCode: string
  status: BatchTaskStatus
}

export interface BatchTaskCancelResp {
  taskId: string
  status: BatchTaskStatus
  cancelledAt: string
  alreadyCancelled: boolean
  broadcastSent: boolean
}

export type CallOutcome = 'SUCCESS' | 'SLOW_SUCCESS' | 'FAILURE' | 'SLOW_FAILURE'

export interface CircuitBreakerStatus {
  name: string
  state: 'CLOSED' | 'OPEN' | 'HALF_OPEN' | 'DISABLED' | 'FORCED_OPEN' | 'METRICS_ONLY'
  failureRate: number
  slowCallRate: number
  bufferedCalls: number
  successfulCalls: number
  failedCalls: number
  slowCalls: number
  slowSuccessfulCalls: number
  slowFailedCalls: number
  notPermittedCalls: number
  slidingWindowType: string
  slidingWindowSize: number
  minimumNumberOfCalls: number
  failureRateThreshold: number
  slowCallRateThreshold: number
  slowCallDurationThresholdMs: number
  permittedNumberOfCallsInHalfOpenState: number
  waitDurationInOpenStateMs?: number
  openedAtEpochMs?: number | null
  recentCallOutcomes?: CallOutcome[]
}

export interface DashboardTrendPoint {
  bucket: string
  total: number
  delivered: number
  failed: number
  unknown: number
  inFlight: number
}

export interface DashboardSummary {
  range: '1h' | '24h' | '7d'
  windowStart: string
  generatedAt: string
  totalCount: number
  smsCount: number
  emailCount: number
  deliveredCount: number
  failedCount: number
  cancelledFailedCount: number
  unknownCount: number
  inFlightCount: number
  acceptedCount: number
  sendingCount: number
  vendorAcceptedCount: number
  deliveryRate: number | null
  vendorACount: number
  vendorBCount: number
  emailMockCount: number
  trend: DashboardTrendPoint[]
  recentAnomalies: MsgRecord[]
  activeBatchTasks: AdminBatchTask[]
}

export interface AdminBlacklistListResp {
  channelType: ChannelType
  skipHighPriority: boolean
  totalInChannel: number
  records: string[]
  total: number
  page: number
  size: number
  pages: number
}

export interface BlacklistResp {
  channelType: ChannelType
  receiver: string
  blacklisted: boolean
  changed: boolean
}

export interface AdminBlacklistBatchResp {
  channelType: ChannelType
  requestedCount: number
  addedCount: number
  existedCount: number
  invalidCount: number
  invalidReceivers: string[]
}

export interface AdminRiskRulesResp {
  sensitiveWords: string[]
  singleSegmentMaxLength: number
  multiSegmentUnitLength: number
  maxSmsSegments: number
  maxSmsLength: number
  blacklistSkipHighPriority: boolean
}

export interface AdminRiskCheckResp {
  channelType: ChannelType
  charCount: number
  smsSegments: number
  maxSmsSegments: number
  exceedsBillingLimit: boolean
  firstSensitiveWord: string | null
  sensitiveHits: Array<{ word: string; start: number; end: number }>
  passed: boolean
}

export interface MockVendorConfigSnapshot {
  delayMs: number
  failRate: number
  callbackDelayMs: number
  callbackFailRate: number
}

export interface MockVendorStatsSnapshot {
  totalRequests: number
  acceptedCount: number
  failedCount: number
  duplicateSuppressedCount: number
  callbackDeliveredCount: number
  callbackUndeliveredCount: number
  callbackErrorCount: number
}

export interface MockVendorStatus {
  vendorCode: string
  config: MockVendorConfigSnapshot
  stats: MockVendorStatsSnapshot
}

export interface MockConfigResp {
  updatedVendor: string | null
  vendors: Record<string, MockVendorStatus>
}

export interface MockCallbackReplayReq {
  vendorCode?: string
  messageId?: string
  vendorMsgId?: string
  count?: number
  delivered?: boolean
  statuses?: number[]
  failReason?: string
  intervalMs?: number
  concurrent?: boolean
}

export interface MockCallbackReplayAttempt {
  sequence: number
  status: number
  delivered: boolean
  failReason: string | null
  httpSuccess: boolean
  httpStatus: number | null
  responseBody: string | null
  errorMessage: string | null
}

export interface MockCallbackReplayResp {
  vendorCode: string
  messageId: string | null
  vendorMsgId: string | null
  callbackUrl: string
  concurrent: boolean
  requestedCount: number
  successCount: number
  failedCount: number
  attempts: MockCallbackReplayAttempt[]
}
