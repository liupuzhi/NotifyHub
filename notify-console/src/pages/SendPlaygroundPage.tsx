import { useEffect, useMemo, useRef, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { useMutation, useQuery } from '@tanstack/react-query'
import { ExternalLink, Flame, Lock, RefreshCw, Send, Unlock } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError, adminApi } from '@/lib/api'
import { useAuth } from '@/lib/auth'
import { cn } from '@/lib/cn'
import {
  estimateSmsSegments,
  formatDateTime,
  generateBizId,
  isValidReceiver,
  renderTemplatePreview,
} from '@/lib/format'
import { Button } from '@/components/ui/button'
import { Input, NativeSelect } from '@/components/ui/input'
import { SendChainRail, type SendChainEvaluation } from '@/components/telemetry/SendChainRail'
import { StateMachineRail } from '@/components/telemetry/StateMachineRail'
import { ChannelTag, MsgStatusBadge, PriorityTag, VendorTag } from '@/components/telemetry/StatusBadge'
import { CopyButton } from '@/components/telemetry/CopyButton'

export function SendPlaygroundPage() {
  const navigate = useNavigate()
  const [searchParams] = useSearchParams()
  const { capabilities } = useAuth()

  const initialTemplateCode = searchParams.get('templateCode') ?? ''
  const initialReceiver = searchParams.get('receiver') ?? ''

  const { data: templatesPage } = useQuery({
    queryKey: ['admin-templates', 'playground-enabled'],
    queryFn: () => adminApi.listTemplates({ status: 1, page: 1, size: 100 }),
  })

  const enabledTemplates = templatesPage?.records ?? []

  const [selectedCode, setSelectedCode] = useState(initialTemplateCode)
  const [receiver, setReceiver] = useState(initialReceiver || '13800138000')
  const [bizId, setBizId] = useState(() => generateBizId('PLAY'))
  const [lockBizId, setLockBizId] = useState(false)
  const [ttlSeconds, setTtlSeconds] = useState('')
  const [params, setParams] = useState<Record<string, string>>({})

  const [evaluation, setEvaluation] = useState<SendChainEvaluation>({ status: 'idle' })
  const [trackedMessageId, setTrackedMessageId] = useState<string | null>(null)
  const [sentAtMs, setSentAtMs] = useState<number | null>(null)
  const [convergedMs, setConvergedMs] = useState<number | null>(null)
  const sendStartedAtRef = useRef<number>(0)

  // Auto-select initial template once loaded
  useEffect(() => {
    if (!selectedCode && enabledTemplates.length > 0) {
      setSelectedCode(enabledTemplates[0].templateCode)
    }
  }, [enabledTemplates, selectedCode])

  const selectedTemplate = useMemo(
    () => enabledTemplates.find((t) => t.templateCode === selectedCode) ?? null,
    [enabledTemplates, selectedCode]
  )

  // Sync placeholder inputs when template changes
  useEffect(() => {
    if (!selectedTemplate) return
    setParams((prev) => {
      const next: Record<string, string> = {}
      for (const key of selectedTemplate.placeholders) {
        if (prev[key] !== undefined) {
          next[key] = prev[key]
        } else if (key.toLowerCase().includes('code') || key.toLowerCase().includes('otp')) {
          next[key] = String(Math.floor(100000 + Math.random() * 900000))
        } else {
          next[key] = ''
        }
      }
      return next
    })
    if (!initialReceiver) {
      if (selectedTemplate.channelType === 'EMAIL' && !receiver.includes('@')) {
        setReceiver('ops-demo@example.com')
      } else if (selectedTemplate.channelType === 'SMS' && receiver.includes('@')) {
        setReceiver('13800138000')
      }
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedTemplate?.templateCode])

  const renderedPreview = useMemo(
    () => (selectedTemplate ? renderTemplatePreview(selectedTemplate.content, params) : ''),
    [selectedTemplate, params]
  )

  const receiverFormatValid = useMemo(() => {
    if (!selectedTemplate || !receiver.trim()) return true
    return isValidReceiver(selectedTemplate.channelType, receiver)
  }, [selectedTemplate, receiver])

  // Adaptive polling for tracked message (1.5s -> stops on 30/40, slows to 5s after 60s)
  const { data: trackedRecord, isFetching: isPollingRecord } = useQuery({
    queryKey: ['admin-message-track', trackedMessageId],
    queryFn: () => adminApi.getMessage(trackedMessageId!),
    enabled: Boolean(trackedMessageId),
    retry: (failureCount, err) => {
      // V5 async log-bus may take up to ~500ms before msg_record is flushed to MySQL
      if (err instanceof ApiError && err.code === 4008 && failureCount < 10) {
        return true
      }
      return false
    },
    retryDelay: 600,
    refetchInterval: (query) => {
      const rec = query.state.data
      if (rec && (rec.status === 30 || rec.status === 40)) {
        return false
      }
      if (sentAtMs && Date.now() - sentAtMs > 60000) {
        return 5000
      }
      return 1500
    },
    refetchIntervalInBackground: false,
  })

  useEffect(() => {
    if (trackedRecord && (trackedRecord.status === 30 || trackedRecord.status === 40) && sentAtMs && convergedMs === null) {
      setConvergedMs(Date.now() - sentAtMs)
    }
  }, [trackedRecord, sentAtMs, convergedMs])

  const sendMutation = useMutation({
    mutationFn: async () => {
      if (!selectedCode) throw new Error('请选择一个已启用的消息模板')
      const currentBizId = bizId.trim()
      if (!currentBizId) throw new Error('请填写 bizId 防重键')
      const ttlParsed =
        ttlSeconds.trim() !== '' ? Number.parseInt(ttlSeconds.trim(), 10) : undefined

      sendStartedAtRef.current = Date.now()
      setEvaluation({ status: 'submitting' })
      setTrackedMessageId(null)
      setConvergedMs(null)

      return adminApi.sendMessage({
        bizId: currentBizId,
        templateCode: selectedCode,
        receiver: receiver.trim(),
        params,
        ttlSeconds: ttlParsed,
      })
    },
    onSuccess: (resp) => {
      const now = Date.now()
      setSentAtMs(now)
      setTrackedMessageId(resp.messageId)
      setEvaluation({
        status: 'accepted',
        messageId: resp.messageId,
      })
      toast.success(`消息已受理：${resp.messageId}`)
      if (!lockBizId) {
        setBizId(generateBizId('PLAY'))
      }
    },
    onError: (err) => {
      if (err instanceof ApiError) {
        setEvaluation({
          status: 'rejected',
          errorCode: err.code,
          errorMessage: err.message,
        })
        toast.error(`[${err.code}] ${err.message}`)
      } else {
        toast.error(err instanceof Error ? err.message : '发送测试消息失败')
        setEvaluation({ status: 'idle' })
      }
    },
  })

  const maxSegments = capabilities?.maxSmsSegments ?? 3
  const previewSegments =
    selectedTemplate?.channelType === 'SMS' ? estimateSmsSegments(renderedPreview) : 0

  return (
    <div className="mx-auto max-w-[1440px] p-4 lg:p-5">
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
        {/* Left: Send Debug Form */}
        <section className="panel-surface lg:col-span-5">
          <div className="border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
            <h2 className="text-[14px] font-semibold text-[#0F172A]">单条发信参数配置</h2>
            <p className="mt-0.5 text-[12px] text-[#64748B]">
              直连入口 6 关责任链，可一键验证防重拦截、风控护栏与高低优异步投递
            </p>
          </div>

          <form
            onSubmit={(e) => {
              e.preventDefault()
              sendMutation.mutate()
            }}
            className="space-y-4 p-4"
          >
            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                选择已启用模板
              </label>
              <NativeSelect
                value={selectedCode}
                onChange={(e) => setSelectedCode(e.target.value)}
                className="w-full font-telemetry"
              >
                {enabledTemplates.length === 0 && <option value="">暂无可用模板</option>}
                {enabledTemplates.map((tpl) => (
                  <option key={tpl.templateCode} value={tpl.templateCode}>
                    {tpl.templateCode} ({tpl.channelType} · P{tpl.priority})
                  </option>
                ))}
              </NativeSelect>
              {selectedTemplate && (
                <div className="mt-1.5 flex flex-wrap items-center gap-1.5">
                  <ChannelTag channelType={selectedTemplate.channelType} />
                  <PriorityTag priority={selectedTemplate.priority} />
                  <span className="font-telemetry text-[11px] text-[#64748B]">
                    TTL {selectedTemplate.ttlSeconds ? `${selectedTemplate.ttlSeconds}s` : '默认'}
                  </span>
                </div>
              )}
            </div>

            {selectedTemplate && selectedTemplate.placeholders.length > 0 && (
              <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9] p-3">
                <div className="mb-2 text-[12px] font-semibold text-[#0F172A]">
                  模板占位符参数
                </div>
                <div className="space-y-2">
                  {selectedTemplate.placeholders.map((key) => (
                    <div key={key} className="flex items-center gap-2">
                      <label className="w-24 shrink-0 font-telemetry text-[12px] text-[#475569]">
                        ${'{' + key + '}'}
                      </label>
                      <Input
                        value={params[key] ?? ''}
                        onChange={(e) =>
                          setParams((prev) => ({ ...prev, [key]: e.target.value }))
                        }
                        placeholder={`输入 ${key} 参数值（留空可测试 4004 拦截）`}
                      />
                    </div>
                  ))}
                </div>
              </div>
            )}

            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                接收人 ({selectedTemplate?.channelType === 'EMAIL' ? '邮箱地址' : '中国大陆手机号'})
              </label>
              <Input
                value={receiver}
                onChange={(e) => setReceiver(e.target.value)}
                placeholder={
                  selectedTemplate?.channelType === 'EMAIL'
                    ? 'alice@example.com'
                    : '13800138000'
                }
                className="font-telemetry"
              />
              {!receiverFormatValid && (
                <p className="mt-1 text-[11px] text-[#D97706]">
                  格式不符合当前渠道规范，提交后将在第 3 关被责任链以 4001 拦截（允许继续测试）
                </p>
              )}
            </div>

            <div>
              <div className="mb-1 flex items-center justify-between">
                <label className="text-[12px] font-medium text-[#0F172A]">
                  上游防重键 bizId
                </label>
                <button
                  type="button"
                  onClick={() => setLockBizId((l) => !l)}
                  className={cn(
                    'inline-flex items-center gap-1 rounded-[2px] border px-1.5 py-0.5 text-[11px] font-medium cursor-pointer',
                    lockBizId
                      ? 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309]'
                      : 'border-[#E2E6EC] bg-[#F6F7F9] text-[#64748B] hover:text-[#0F172A]'
                  )}
                >
                  {lockBizId ? <Lock className="h-3 w-3" /> : <Unlock className="h-3 w-3" />}
                  <span>{lockBizId ? '已锁定（再次发送复现 4005）' : '锁定当前 bizId'}</span>
                </button>
              </div>
              <div className="flex gap-1.5">
                <Input
                  value={bizId}
                  onChange={(e) => setBizId(e.target.value)}
                  className="font-telemetry"
                />
                <Button
                  type="button"
                  variant="secondary"
                  onClick={() => setBizId(generateBizId('PLAY'))}
                  title="随机生成新 bizId"
                >
                  <RefreshCw className="h-3.5 w-3.5" />
                  <span>随机</span>
                </Button>
              </div>
            </div>

            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                覆盖有效时长 ttlSeconds（可选）
              </label>
              <Input
                type="number"
                min={1}
                value={ttlSeconds}
                onChange={(e) => setTtlSeconds(e.target.value)}
                placeholder="留空按模板与渠道默认 TTL"
                className="font-telemetry"
              />
            </div>

            {selectedTemplate && (
              <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9] px-3 py-2.5">
                <div className="flex items-center justify-between text-[11px] text-[#64748B]">
                  <span>渲染正文预览</span>
                  {selectedTemplate.channelType === 'SMS' && (
                    <span
                      className={cn(
                        'font-telemetry font-medium',
                        previewSegments > maxSegments ? 'text-[#DC2626]' : 'text-[#475569]'
                      )}
                    >
                      {renderedPreview.length} 字 · {previewSegments} / {maxSegments} 条
                    </span>
                  )}
                </div>
                <p className="mt-1 text-[13px] text-[#0F172A] break-all">{renderedPreview}</p>
              </div>
            )}

            <Button
              type="submit"
              variant="primary"
              size="lg"
              disabled={sendMutation.isPending || !selectedCode}
              className="w-full"
            >
              <Send className="h-3.5 w-3.5" />
              <span>{sendMutation.isPending ? '正在投递责任链...' : '发送测试消息'}</span>
            </Button>
          </form>
        </section>

        {/* Right: 6-Gate Chain Rail + Real-Time State Machine Convergence */}
        <div className="space-y-4 lg:col-span-7">
          <SendChainRail evaluation={evaluation} />

          <section className="panel-surface p-4">
            <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <h3 className="text-[14px] font-semibold text-[#0F172A]">单条消息状态机实时追踪</h3>
                {trackedMessageId &&
                  (!trackedRecord || (trackedRecord.status !== 30 && trackedRecord.status !== 40)) && (
                    <span className="inline-flex items-center gap-1 rounded-[2px] border border-[#BAE6FD] bg-[#F0F9FF] px-1.5 py-0.5 font-telemetry text-[11px] text-[#0369A1]">
                      <span className="h-1.5 w-1.5 rounded-full bg-[#0284C7] animate-signal-blink" />
                      1.5s 自动轮询中
                    </span>
                  )}
              </div>
              {convergedMs !== null && (
                <span className="font-telemetry text-[12px] font-medium text-[#059669]">
                  端到端收敛耗时 {convergedMs} ms
                </span>
              )}
            </div>

            {trackedMessageId ? (
              <div className="space-y-3.5">
                <StateMachineRail
                  status={trackedRecord?.status ?? 10}
                  vendorCode={trackedRecord?.vendorCode}
                />

                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                  <TelemetryField
                    label="messageId"
                    value={trackedMessageId}
                    copyable
                  />
                  <TelemetryField
                    label="当前状态"
                    custom={
                      trackedRecord ? (
                        <MsgStatusBadge status={trackedRecord.status} />
                      ) : (
                        <span className="font-telemetry text-[12px] text-[#0284C7]">
                          10 已受理（等待日志总线落库{isPollingRecord ? '...' : ''}）
                        </span>
                      )
                    }
                  />
                  <TelemetryField
                    label="路由供应商"
                    custom={<VendorTag vendorCode={trackedRecord?.vendorCode ?? null} />}
                  />
                  <TelemetryField
                    label="外部流水号 vendorMsgId"
                    value={trackedRecord?.vendorMsgId ?? '—'}
                    copyable={Boolean(trackedRecord?.vendorMsgId)}
                  />
                  <TelemetryField
                    label="bizId"
                    value={trackedRecord?.bizId ?? '—'}
                    copyable={Boolean(trackedRecord?.bizId)}
                  />
                  <TelemetryField
                    label="最后更新时间"
                    value={formatDateTime(trackedRecord?.updateTime)}
                  />
                </div>

                {trackedRecord?.failReason && (
                  <div className="rounded-[4px] border border-[#FECACA] bg-[#FEF2F2] px-3 py-2 text-[12px] text-[#B91C1C]">
                    <span className="font-telemetry font-semibold">
                      {trackedRecord.errorCode ? `[${trackedRecord.errorCode}] ` : ''}
                    </span>
                    {trackedRecord.failReason}
                  </div>
                )}

                <div className="flex flex-wrap items-center gap-2 pt-1">
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() =>
                      navigate(`/messages?messageId=${encodeURIComponent(trackedMessageId)}`)
                    }
                  >
                    <ExternalLink className="h-3.5 w-3.5" />
                    <span>在发送流水抽屉查看</span>
                  </Button>

                  {capabilities?.chaosLabEnabled !== false &&
                    selectedTemplate?.channelType === 'SMS' && (
                      <Button
                        variant="secondary"
                        size="sm"
                        onClick={() => {
                          const sp = new URLSearchParams({ messageId: trackedMessageId })
                          if (trackedRecord?.vendorMsgId) sp.set('vendorMsgId', trackedRecord.vendorMsgId)
                          if (trackedRecord?.vendorCode) sp.set('vendorCode', trackedRecord.vendorCode)
                          navigate(`/chaos?${sp.toString()}`)
                        }}
                      >
                        <Flame className="h-3.5 w-3.5 text-[#D97706]" />
                        <span>去演练台重放回执</span>
                      </Button>
                    )}
                </div>
              </div>
            ) : (
              <div className="rounded-[4px] border border-dashed border-[#E2E6EC] py-12 text-center text-[13px] text-[#64748B]">
                发送测试消息通过入口责任链后，此处将以 1.5s 周期自动追踪单向状态机流转至终态。
              </div>
            )}
          </section>
        </div>
      </div>
    </div>
  )
}

function TelemetryField({
  label,
  value,
  copyable = false,
  custom,
}: {
  label: string
  value?: string
  copyable?: boolean
  custom?: React.ReactNode
}) {
  return (
    <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9]/60 px-3 py-2">
      <div className="text-[11px] text-[#64748B]">{label}</div>
      <div className="mt-1 flex items-center justify-between gap-2">
        {custom ?? (
          <span className="truncate font-telemetry text-[12px] font-medium text-[#0F172A]">
            {value}
          </span>
        )}
        {copyable && value && <CopyButton value={value} />}
      </div>
    </div>
  )
}
