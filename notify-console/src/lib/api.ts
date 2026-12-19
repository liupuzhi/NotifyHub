import type {
  AdminBatchTask,
  AdminBlacklistBatchResp,
  AdminBlacklistListResp,
  AdminCapabilities,
  AdminLoginResp,
  AdminMeResp,
  AdminReconcileResp,
  AdminRiskCheckResp,
  AdminRiskRulesResp,
  AdminTemplate,
  ApiResult,
  BatchTaskCancelResp,
  BatchTaskSubmitResp,
  BlacklistResp,
  ChannelType,
  CircuitBreakerStatus,
  DashboardSummary,
  MessageSendReq,
  MessageSendResp,
  MockCallbackReplayReq,
  MockCallbackReplayResp,
  MockConfigResp,
  MsgRecord,
  PageResp,
  TemplateCreateReq,
  TemplateUpdateReq,
} from './types'

const TOKEN_STORAGE_KEY = 'notifyhub_admin_token'

export class ApiError extends Error {
  code: number
  httpStatus: number

  constructor(code: number, message: string, httpStatus = 200) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.httpStatus = httpStatus
  }
}

type UnauthorizedListener = () => void
let unauthorizedListener: UnauthorizedListener | null = null

export function setUnauthorizedListener(listener: UnauthorizedListener | null) {
  unauthorizedListener = listener
}

export function getStoredToken(): string | null {
  return localStorage.getItem(TOKEN_STORAGE_KEY)
}

export function setStoredToken(token: string | null) {
  if (token) {
    localStorage.setItem(TOKEN_STORAGE_KEY, token)
  } else {
    localStorage.removeItem(TOKEN_STORAGE_KEY)
  }
}

function buildQuery(params: Record<string, string | number | boolean | undefined | null>): string {
  const sp = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') {
      sp.set(k, String(v))
    }
  }
  const qs = sp.toString()
  return qs ? `?${qs}` : ''
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  const token = getStoredToken()
  if (token) {
    headers.set('Authorization', `Bearer ${token}`)
  }
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }

  let response: Response
  try {
    response = await fetch(path, { ...init, headers })
  } catch {
    throw new ApiError(5002, '无法连接 NotifyHub 后端服务，请检查服务是否启动', 0)
  }

  let payload: ApiResult<T> | null = null
  try {
    payload = (await response.json()) as ApiResult<T>
  } catch {
    // non-json response
  }

  if (response.status === 401 || payload?.code === 401) {
    if (!path.endsWith('/auth/login')) {
      setStoredToken(null)
      unauthorizedListener?.()
    }
    throw new ApiError(
      payload?.code ?? 401,
      payload?.message ?? '登录状态已失效，请重新登录',
      response.status
    )
  }

  if (!response.ok) {
    throw new ApiError(
      payload?.code ?? response.status,
      payload?.message ?? `请求失败（HTTP ${response.status}）`,
      response.status
    )
  }

  if (!payload) {
    throw new ApiError(5000, '服务端返回了空响应', response.status)
  }

  if (payload.code !== 0) {
    throw new ApiError(payload.code, payload.message || '操作失败', response.status)
  }

  return payload.data
}

export const adminApi = {
  // Auth & Capabilities
  getCapabilities: () => request<AdminCapabilities>('/api/v1/admin/capabilities'),
  login: (username: string, password: string) =>
    request<AdminLoginResp>('/api/v1/admin/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    }),
  getMe: () => request<AdminMeResp>('/api/v1/admin/auth/me'),

  // Dashboard & Circuit Breakers
  getDashboardSummary: (range: '1h' | '24h' | '7d') =>
    request<DashboardSummary>(`/api/v1/admin/dashboard/summary${buildQuery({ range })}`),
  getCircuitBreakers: () => request<CircuitBreakerStatus[]>('/api/v1/admin/monitor/circuit-breakers'),

  // Templates
  listTemplates: (params: {
    channelType?: string
    priority?: number | string
    status?: number | string
    keyword?: string
    page?: number
    size?: number
  }) => request<PageResp<AdminTemplate>>(`/api/v1/admin/templates${buildQuery(params)}`),
  getTemplate: (templateCode: string) =>
    request<AdminTemplate>(`/api/v1/admin/templates/${encodeURIComponent(templateCode)}`),
  createTemplate: (body: TemplateCreateReq) =>
    request<AdminTemplate>('/api/v1/admin/templates', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  updateTemplate: (templateCode: string, body: TemplateUpdateReq) =>
    request<AdminTemplate>(`/api/v1/admin/templates/${encodeURIComponent(templateCode)}`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),

  // Messages
  sendMessage: (body: MessageSendReq) =>
    request<MessageSendResp>('/api/v1/admin/messages/send', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  listMessages: (params: {
    messageId?: string
    bizId?: string
    taskIdPrefix?: string
    receiver?: string
    templateCode?: string
    channelType?: string
    priority?: number | string
    status?: number | string
    vendorCode?: string
    startTime?: string
    endTime?: string
    page?: number
    size?: number
  }) => request<PageResp<MsgRecord>>(`/api/v1/admin/messages${buildQuery(params)}`),
  getMessage: (messageId: string) =>
    request<MsgRecord>(`/api/v1/admin/messages/${encodeURIComponent(messageId)}`),
  reconcileMessage: (messageId: string) =>
    request<AdminReconcileResp>(
      `/api/v1/admin/messages/${encodeURIComponent(messageId)}/reconcile`,
      { method: 'POST' }
    ),

  // Batch Tasks
  listTasks: (params: {
    status?: string
    templateCode?: string
    keyword?: string
    page?: number
    size?: number
  }) => request<PageResp<AdminBatchTask>>(`/api/v1/admin/tasks${buildQuery(params)}`),
  getTask: (taskId: string) =>
    request<AdminBatchTask>(`/api/v1/admin/tasks/${encodeURIComponent(taskId)}`),
  submitBatchSend: (file: File, templateCode: string) => {
    const fd = new FormData()
    fd.append('file', file)
    fd.append('templateCode', templateCode)
    return request<BatchTaskSubmitResp>('/api/v1/admin/tasks/batch-send', {
      method: 'POST',
      body: fd,
    })
  },
  cancelTask: (taskId: string) =>
    request<BatchTaskCancelResp>(`/api/v1/admin/tasks/${encodeURIComponent(taskId)}/cancel`, {
      method: 'POST',
    }),

  // Risk & Blacklist
  listBlacklist: (params: {
    channelType: ChannelType
    keyword?: string
    page?: number
    size?: number
  }) => request<AdminBlacklistListResp>(`/api/v1/admin/blacklist${buildQuery(params)}`),
  addBlacklist: (channelType: ChannelType, receiver: string) =>
    request<BlacklistResp>('/api/v1/admin/blacklist', {
      method: 'POST',
      body: JSON.stringify({ channelType, receiver }),
    }),
  batchAddBlacklist: (channelType: ChannelType, receivers: string[]) =>
    request<AdminBlacklistBatchResp>('/api/v1/admin/blacklist/batch', {
      method: 'POST',
      body: JSON.stringify({ channelType, receivers }),
    }),
  removeBlacklist: (channelType: ChannelType, receiver: string) =>
    request<BlacklistResp>(`/api/v1/admin/blacklist${buildQuery({ channelType, receiver })}`, {
      method: 'DELETE',
    }),
  getRiskRules: () => request<AdminRiskRulesResp>('/api/v1/admin/risk/rules'),
  checkRisk: (content: string, channelType: ChannelType = 'SMS') =>
    request<AdminRiskCheckResp>('/api/v1/admin/risk/check', {
      method: 'POST',
      body: JSON.stringify({ content, channelType }),
    }),

  // Chaos Lab Proxy
  getChaosVendors: () => request<MockConfigResp>('/api/v1/admin/chaos/vendors'),
  updateChaosVendorConfig: (body: {
    vendorCode: 'VENDOR_A' | 'VENDOR_B'
    delayMs?: number
    failRate?: number
    callbackDelayMs?: number
    callbackFailRate?: number
  }) =>
    request<MockConfigResp>('/api/v1/admin/chaos/vendors/config', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  replayChaosCallbacks: (body: MockCallbackReplayReq) =>
    request<MockCallbackReplayResp>('/api/v1/admin/chaos/callback/replay', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  resetChaosIdempotency: () =>
    request<{ cleared: number }>('/api/v1/admin/chaos/idempotency/reset', {
      method: 'POST',
    }),
}
