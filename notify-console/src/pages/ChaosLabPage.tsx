import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { useMutation, useQuery } from '@tanstack/react-query'
import {
  AlertTriangle,
  Flame,
  Play,
  RotateCcw,
  ShieldCheck,
  Sliders,
  Square,
  Zap,
} from 'lucide-react'
import { toast } from 'sonner'
import { adminApi } from '@/lib/api'
import { cn } from '@/lib/cn'
import { formatNumber, generateBizId } from '@/lib/format'
import type {
  MockCallbackReplayResp,
  MockVendorConfigSnapshot,
  MsgRecord,
} from '@/lib/types'
import { Button } from '@/components/ui/button'
import { Input, NativeSelect } from '@/components/ui/input'
import { ConfirmDialog } from '@/components/ui/confirm-dialog'
import { CircuitTopologyStrip } from '@/components/telemetry/CircuitTopologyStrip'
import { MsgStatusBadge, VendorTag } from '@/components/telemetry/StatusBadge'

const HARD_PULSE_CAP = 200

interface PulseItem {
  seq: number
  messageId: string | null
  bizId: string
  sentAtMs: number
  acceptLatencyMs: number
  error?: string
  record?: MsgRecord
}

export function ChaosLabPage() {
  const [searchParams] = useSearchParams()

  // 1s adaptive polling for circuit breaker & mock-vendor status
  const { data: breakers } = useQuery({
    queryKey: ['circuit-breakers', 'chaos'],
    queryFn: () => adminApi.getCircuitBreakers(),
    refetchInterval: 1000,
    refetchIntervalInBackground: false,
  })

  const {
    data: mockVendors,
    error: mockError,
    refetch: refetchVendors,
  } = useQuery({
    queryKey: ['chaos-vendors'],
    queryFn: () => adminApi.getChaosVendors(),
    refetchInterval: 1000,
    refetchIntervalInBackground: false,
    retry: false,
  })

  const { data: templatesPage } = useQuery({
    queryKey: ['admin-templates', 'chaos-sms'],
    queryFn: () => adminApi.listTemplates({ channelType: 'SMS', status: 1, page: 1, size: 50 }),
  })

  const smsTemplates = templatesPage?.records ?? []
  const vendorABreaker = breakers?.find((b) => b.name === 'vendorA') ?? breakers?.[0]
  const vendorAStats = mockVendors?.vendors?.VENDOR_A
  const vendorBStats = mockVendors?.vendors?.VENDOR_B

  // Fault Injection State
  const [editingVendor, setEditingVendor] = useState<'VENDOR_A' | 'VENDOR_B'>('VENDOR_A')
  const [draftConfig, setDraftConfig] = useState<MockVendorConfigSnapshot>({
    delayMs: 0,
    failRate: 0,
    callbackDelayMs: 200,
    callbackFailRate: 0,
  })
  const [configSyncedFor, setConfigSyncedFor] = useState<string | null>(null)
  const [resetConfirmOpen, setResetConfirmOpen] = useState(false)

  useEffect(() => {
    const live = mockVendors?.vendors?.[editingVendor]?.config
    if (live && configSyncedFor !== editingVendor) {
      setDraftConfig({ ...live })
      setConfigSyncedFor(editingVendor)
    }
  }, [mockVendors, editingVendor, configSyncedFor])

  const applyConfigMutation = useMutation({
    mutationFn: (payload: {
      vendorCode: 'VENDOR_A' | 'VENDOR_B'
      delayMs: number
      failRate: number
      callbackDelayMs: number
      callbackFailRate: number
    }) => adminApi.updateChaosVendorConfig(payload),
    onSuccess: (resp, vars) => {
      toast.success(
        `已注入 ${vars.vendorCode} 故障配置：延迟 ${vars.delayMs}ms，失败率 ${(vars.failRate * 100).toFixed(0)}%`
      )
      const updated = resp.vendors?.[editingVendor]?.config
      if (updated) setDraftConfig({ ...updated })
      void refetchVendors()
    },
    onError: (err) => toast.error(err instanceof Error ? err.message : '注入故障配置失败'),
  })

  const resetIdempotencyMutation = useMutation({
    mutationFn: () => adminApi.resetChaosIdempotency(),
    onSuccess: (res) => {
      setResetConfirmOpen(false)
      toast.success(`已清空供应商侧幂等表，共清理 ${res.cleared} 条记录`)
      void refetchVendors()
    },
    onError: (err) => toast.error(err instanceof Error ? err.message : '重置幂等表失败'),
  })

  const applyPreset = (
    label: string,
    vendorCode: 'VENDOR_A' | 'VENDOR_B',
    patch: MockVendorConfigSnapshot
  ) => {
    setEditingVendor(vendorCode)
    setDraftConfig(patch)
    setConfigSyncedFor(vendorCode)
    applyConfigMutation.mutate({ vendorCode, ...patch })
    toast.info(`已切换场景预设：${label}`)
  }

  // Pulse Generator State (1~5 QPS, Hard Cap 200)
  const [pulseTemplateCode, setPulseTemplateCode] = useState('')
  const [pulseReceiver, setPulseReceiver] = useState('13800138000')
  const [pulseQps, setPulseQps] = useState(2)
  const [pulseLimit, setPulseLimit] = useState(40)
  const [pulseRunning, setPulseRunning] = useState(false)
  const [pulseItems, setPulseItems] = useState<PulseItem[]>([])

  const pulseTimerRef = useRef<number | null>(null)
  const pulseSentCountRef = useRef(0)
  const pulseLimitRef = useRef(40)
  const pulseRunningRef = useRef(false)

  useEffect(() => {
    if (!pulseTemplateCode && smsTemplates.length > 0) {
      const otp = smsTemplates.find((t) => t.templateCode === 'SMS_LOGIN_OTP')
      setPulseTemplateCode((otp ?? smsTemplates[0]).templateCode)
    }
  }, [smsTemplates, pulseTemplateCode])

  const selectedPulseTemplate = useMemo(
    () => smsTemplates.find((t) => t.templateCode === pulseTemplateCode) ?? null,
    [smsTemplates, pulseTemplateCode]
  )

  const stopPulse = useCallback(() => {
    pulseRunningRef.current = false
    setPulseRunning(false)
    if (pulseTimerRef.current !== null) {
      window.clearInterval(pulseTimerRef.current)
      pulseTimerRef.current = null
    }
  }, [])

  useEffect(() => () => stopPulse(), [stopPulse])

  const fireSinglePulse = useCallback(async () => {
    if (!pulseRunningRef.current || !selectedPulseTemplate) return
    if (pulseSentCountRef.current >= pulseLimitRef.current) {
      stopPulse()
      toast.info(`脉冲发信已达上限（${pulseLimitRef.current} 条），自动停止`)
      return
    }
    const seq = ++pulseSentCountRef.current
    const bizId = generateBizId('CHAOS')
    const params: Record<string, string> = {}
    for (const key of selectedPulseTemplate.placeholders) {
      params[key] =
        key.toLowerCase().includes('code') || key.toLowerCase().includes('otp')
          ? String(100000 + ((seq * 7919) % 899999))
          : `演练${seq}`
    }

    const start = performance.now()
    try {
      const resp = await adminApi.sendMessage({
        bizId,
        templateCode: selectedPulseTemplate.templateCode,
        receiver: pulseReceiver.trim() || '13800138000',
        params,
      })
      const latency = Math.round(performance.now() - start)
      setPulseItems((prev) =>
        [
          {
            seq,
            messageId: resp.messageId,
            bizId,
            sentAtMs: Date.now(),
            acceptLatencyMs: latency,
          },
          ...prev,
        ].slice(0, 60)
      )
    } catch (err) {
      const latency = Math.round(performance.now() - start)
      setPulseItems((prev) =>
        [
          {
            seq,
            messageId: null,
            bizId,
            sentAtMs: Date.now(),
            acceptLatencyMs: latency,
            error: err instanceof Error ? err.message : '发送失败',
          },
          ...prev,
        ].slice(0, 60)
      )
    }

    if (pulseSentCountRef.current >= pulseLimitRef.current) {
      stopPulse()
    }
  }, [selectedPulseTemplate, pulseReceiver, stopPulse])

  const startPulse = () => {
    if (!selectedPulseTemplate) {
      toast.error('请先选择可用的 SMS 模板')
      return
    }
    const clampedQps = Math.min(5, Math.max(1, pulseQps))
    const clampedCap = Math.min(HARD_PULSE_CAP, Math.max(1, pulseLimit))
    setPulseQps(clampedQps)
    setPulseLimit(clampedCap)
    pulseSentCountRef.current = 0
    pulseLimitRef.current = clampedCap
    pulseRunningRef.current = true
    setPulseRunning(true)
    setPulseItems([])

    void fireSinglePulse()
    pulseTimerRef.current = window.setInterval(() => {
      void fireSinglePulse()
    }, Math.round(1000 / clampedQps))
  }

  // Refresh delivery states of recent unconverged pulse messages every 1.2s
  const pendingPulseIds = useMemo(
    () =>
      pulseItems
        .filter((item) => item.messageId && (!item.record || (item.record.status !== 30 && item.record.status !== 40)))
        .slice(0, 12)
        .map((item) => item.messageId!),
    [pulseItems]
  )

  useEffect(() => {
    if (pendingPulseIds.length === 0) return
    const timer = window.setInterval(async () => {
      const results = await Promise.allSettled(
        pendingPulseIds.map((id) => adminApi.getMessage(id))
      )
      const map = new Map<string, MsgRecord>()
      for (const r of results) {
        if (r.status === 'fulfilled') {
          map.set(r.value.messageId, r.value)
        }
      }
      if (map.size > 0) {
        setPulseItems((prev) =>
          prev.map((item) =>
            item.messageId && map.has(item.messageId)
              ? { ...item, record: map.get(item.messageId) }
              : item
          )
        )
      }
    }, 1200)
    return () => window.clearInterval(timer)
  }, [pendingPulseIds])

  // Callback Replay Verifier State
  const [replayMessageId, setReplayMessageId] = useState(() => searchParams.get('messageId') ?? '')
  const [replayVendorMsgId, setReplayVendorMsgId] = useState(
    () => searchParams.get('vendorMsgId') ?? ''
  )
  const [replayVendorCode, setReplayVendorCode] = useState<'VENDOR_A' | 'VENDOR_B'>(() =>
    searchParams.get('vendorCode') === 'VENDOR_B' ? 'VENDOR_B' : 'VENDOR_A'
  )
  const [replayStatusesText, setReplayStatusesText] = useState('20, 40, 30, 40')
  const [replayConcurrent, setReplayConcurrent] = useState(true)
  const [replayIntervalMs, setReplayIntervalMs] = useState(100)
  const [replayComparison, setReplayComparison] = useState<{
    before: MsgRecord | null
    after: MsgRecord | null
    replay: MockCallbackReplayResp
  } | null>(null)

  const replayMutation = useMutation({
    mutationFn: async () => {
      const msgId = replayMessageId.trim() || undefined
      const vMsgId = replayVendorMsgId.trim() || undefined
      if (!msgId && !vMsgId) {
        throw new Error('请填写目标 messageId 或 vendorMsgId')
      }
      const statuses = replayStatusesText
        .split(/[\s,，]+/)
        .map((s) => Number.parseInt(s.trim(), 10))
        .filter((n) => n === 20 || n === 30 || n === 40)
      if (statuses.length === 0) {
        throw new Error('回执状态序列必须包含至少一个合法状态码（20 / 30 / 40）')
      }

      let before: MsgRecord | null = null
      if (msgId) {
        try {
          before = await adminApi.getMessage(msgId)
        } catch {
          before = null
        }
      }

      const replay = await adminApi.replayChaosCallbacks({
        vendorCode: replayVendorCode,
        messageId: msgId,
        vendorMsgId: vMsgId,
        statuses,
        concurrent: replayConcurrent,
        intervalMs: replayConcurrent ? 0 : Math.max(0, replayIntervalMs),
        failReason: '混沌演练 · 乱序干扰回执',
      })

      let after: MsgRecord | null = null
      if (msgId) {
        await new Promise((resolve) => window.setTimeout(resolve, 450))
        try {
          after = await adminApi.getMessage(msgId)
        } catch {
          after = null
        }
      }

      return { before, after, replay }
    },
    onSuccess: (res) => {
      setReplayComparison(res)
      toast.success(
        `已完成 ${res.replay.requestedCount} 次回执重放（受理成功 ${res.replay.successCount} 次）`
      )
    },
    onError: (err) => toast.error(err instanceof Error ? err.message : '发起回执重放失败'),
  })

  return (
    <div className="min-h-full">
      {/* 3px Amber Diagonal Hazard Stripe (ADR-0002 visual boundary) */}
      <div className="chaos-hazard-stripe w-full" />

      {/* Lab Banner */}
      <div className="border-b border-[#FDE68A] bg-[#FFFBEB] px-4 py-2 lg:px-5">
        <div className="mx-auto flex max-w-[1440px] flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2.5">
            <span className="inline-flex items-center gap-1.5 rounded-[2px] border border-[#D97706] bg-white px-2 py-0.5 text-[11px] font-semibold text-[#B45309]">
              <Flame className="h-3.5 w-3.5 text-[#D97706]" />
              演练模式 · 对接内网 mock-vendor
            </span>
            <span className="text-[12px] text-[#92400E]">
              1.0s 高频遥测轮询已开启，所有操作经 /api/v1/admin/chaos/** 安全代理转发
            </span>
          </div>

          <Button
            variant="dangerOutline"
            size="sm"
            onClick={() => setResetConfirmOpen(true)}
          >
            <RotateCcw className="h-3.5 w-3.5" />
            <span>重置供应商幂等表</span>
          </Button>
        </div>
      </div>

      <div className="mx-auto max-w-[1440px] space-y-4 p-4 lg:p-5">
        {/* Offline mock-vendor alert */}
        {mockError && (
          <div className="flex items-start gap-2.5 rounded-[6px] border border-[#FCA5A5] bg-[#FEF2F2] px-4 py-3 text-[13px] text-[#991B1B]">
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-[#DC2626]" />
            <div>
              <div className="font-semibold">内网 mock-vendor 演练服务暂未就绪</div>
              <div className="mt-0.5 text-[12px]">
                {mockError instanceof Error ? mockError.message : '连接 mock-vendor 失败'}。请确认{' '}
                <span className="font-telemetry">mock-vendor:8081</span> 已启动；熔断器遥测仍可正常观测。
              </div>
            </div>
          </div>
        )}

        {/* Top: Real-Time Resilience4j Circuit Breaker Topology & 20-Slot Matrix */}
        <CircuitTopologyStrip
          breaker={vendorABreaker}
          vendorACount={vendorAStats?.stats.totalRequests}
          vendorBCount={vendorBStats?.stats.totalRequests}
          vendorARightNote={
            vendorAStats
              ? `受理 ${vendorAStats.stats.acceptedCount} / 败 ${vendorAStats.stats.failedCount}`
              : undefined
          }
          vendorBRightNote={
            vendorBStats
              ? `受理 ${vendorBStats.stats.acceptedCount} / 败 ${vendorBStats.stats.failedCount}`
              : undefined
          }
          title="Resilience4j vendorA 实时熔断拓扑与 20 格滑动窗口（1s 刷新）"
          headerExtra={
            vendorAStats && vendorBStats ? (
              <div className="flex flex-wrap items-center gap-3 font-telemetry text-[11px] text-[#475569]">
                <span>
                  A 回执达 {formatNumber(vendorAStats.stats.callbackDeliveredCount)} / 幂等去重{' '}
                  {formatNumber(vendorAStats.stats.duplicateSuppressedCount)}
                </span>
                <span className="border-l border-[#CBD2DC] pl-3">
                  B 回执达 {formatNumber(vendorBStats.stats.callbackDeliveredCount)}
                </span>
              </div>
            ) : undefined
          }
        />

        {/* Middle Split: Fault Injection (Left) + Controlled Pulse Generator (Right) */}
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
          {/* Left: Vendor Fault Injection Panel */}
          <section className="panel-surface lg:col-span-5">
            <div className="flex items-center justify-between border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
              <div className="flex items-center gap-2">
                <Sliders className="h-4 w-4 text-[#D97706]" />
                <h2 className="text-[14px] font-semibold text-[#0F172A]">通道故障注入台</h2>
              </div>
              <div className="inline-flex rounded-[4px] border border-[#CBD2DC] bg-white p-0.5">
                {(['VENDOR_A', 'VENDOR_B'] as const).map((v) => (
                  <button
                    key={v}
                    type="button"
                    onClick={() => {
                      setEditingVendor(v)
                      setConfigSyncedFor(null)
                    }}
                    className={cn(
                      'h-6 rounded-[3px] px-2.5 font-telemetry text-[11px] font-semibold cursor-pointer',
                      editingVendor === v
                        ? 'bg-[#0F172A] text-white'
                        : 'text-[#475569] hover:bg-[#F1F3F6]'
                    )}
                  >
                    {v}
                  </button>
                ))}
              </div>
            </div>

            <div className="space-y-4 p-4">
              {/* Scenario Presets */}
              <div>
                <div className="mb-1.5 text-[12px] font-medium text-[#475569]">一键场景预设（作用于 VENDOR_A）</div>
                <div className="grid grid-cols-2 gap-1.5">
                  <Button
                    variant="secondary"
                    size="sm"
                    disabled={applyConfigMutation.isPending}
                    onClick={() =>
                      applyPreset('恢复正常', 'VENDOR_A', {
                        delayMs: 0,
                        failRate: 0,
                        callbackDelayMs: 200,
                        callbackFailRate: 0,
                      })
                    }
                  >
                    恢复正常 (0ms / 0%)
                  </Button>
                  <Button
                    variant="dangerOutline"
                    size="sm"
                    disabled={applyConfigMutation.isPending}
                    onClick={() =>
                      applyPreset('A 80% 报错跳闸', 'VENDOR_A', {
                        delayMs: 80,
                        failRate: 0.8,
                        callbackDelayMs: 200,
                        callbackFailRate: 0,
                      })
                    }
                  >
                    A 80% 报错（触发 OPEN）
                  </Button>
                  <Button
                    variant="secondary"
                    size="sm"
                    disabled={applyConfigMutation.isPending}
                    onClick={() =>
                      applyPreset('A 2200ms 慢调用', 'VENDOR_A', {
                        delayMs: 2200,
                        failRate: 0,
                        callbackDelayMs: 200,
                        callbackFailRate: 0,
                      })
                    }
                  >
                    A 2200ms 慢调用熔断
                  </Button>
                  <Button
                    variant="secondary"
                    size="sm"
                    disabled={applyConfigMutation.isPending}
                    onClick={() =>
                      applyPreset('A 6000ms 读超时', 'VENDOR_A', {
                        delayMs: 6000,
                        failRate: 0,
                        callbackDelayMs: 200,
                        callbackFailRate: 0,
                      })
                    }
                  >
                    A 6000ms 读超时 (45)
                  </Button>
                </div>
              </div>

              {/* Fine-grained sliders */}
              <div className="space-y-3 border-t border-[#E2E6EC] pt-3">
                <SliderField
                  label="收单响应延迟 (delayMs)"
                  value={draftConfig.delayMs}
                  min={0}
                  max={8000}
                  step={100}
                  unit="ms"
                  onChange={(v) => setDraftConfig((prev) => ({ ...prev, delayMs: v }))}
                />
                <SliderField
                  label="收单报错率 (failRate)"
                  value={draftConfig.failRate}
                  min={0}
                  max={1}
                  step={0.05}
                  isPercent
                  onChange={(v) => setDraftConfig((prev) => ({ ...prev, failRate: v }))}
                />
                <SliderField
                  label="异步回执延迟 (callbackDelayMs)"
                  value={draftConfig.callbackDelayMs}
                  min={0}
                  max={5000}
                  step={100}
                  unit="ms"
                  onChange={(v) => setDraftConfig((prev) => ({ ...prev, callbackDelayMs: v }))}
                />
                <SliderField
                  label="回执送达失败率 (callbackFailRate)"
                  value={draftConfig.callbackFailRate}
                  min={0}
                  max={1}
                  step={0.05}
                  isPercent
                  onChange={(v) => setDraftConfig((prev) => ({ ...prev, callbackFailRate: v }))}
                />
              </div>

              <Button
                variant="primary"
                className="w-full"
                disabled={applyConfigMutation.isPending}
                onClick={() =>
                  applyConfigMutation.mutate({
                    vendorCode: editingVendor,
                    ...draftConfig,
                  })
                }
              >
                {applyConfigMutation.isPending
                  ? '正在下发配置...'
                  : `应用配置至 ${editingVendor}`}
              </Button>
            </div>
          </section>

          {/* Right: Controlled Pulse Generator (1~5 QPS, Hard Cap 200) */}
          <section className="panel-surface flex flex-col lg:col-span-7">
            <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
              <div className="flex items-center gap-2">
                <Zap className="h-4 w-4 text-[#1D4ED8]" />
                <h2 className="text-[14px] font-semibold text-[#0F172A]">
                  演练脉冲发信器（1~5 QPS · 硬上限 200 条）
                </h2>
              </div>
              <span className="font-telemetry text-[12px] text-[#475569]">
                本轮已发 {pulseSentCountRef.current} / {pulseLimit}
              </span>
            </div>

            <div className="border-b border-[#E2E6EC] p-4">
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-12">
                <div className="sm:col-span-4">
                  <label className="mb-1 block text-[11px] font-medium text-[#64748B]">
                    演练 SMS 模板
                  </label>
                  <NativeSelect
                    value={pulseTemplateCode}
                    disabled={pulseRunning}
                    onChange={(e) => setPulseTemplateCode(e.target.value)}
                    className="w-full font-telemetry text-[12px]"
                  >
                    {smsTemplates.map((t) => (
                      <option key={t.templateCode} value={t.templateCode}>
                        {t.templateCode}
                      </option>
                    ))}
                  </NativeSelect>
                </div>

                <div className="sm:col-span-3">
                  <label className="mb-1 block text-[11px] font-medium text-[#64748B]">
                    目标手机号
                  </label>
                  <Input
                    value={pulseReceiver}
                    disabled={pulseRunning}
                    onChange={(e) => setPulseReceiver(e.target.value)}
                    className="font-telemetry text-[12px]"
                  />
                </div>

                <div className="sm:col-span-2">
                  <label className="mb-1 block text-[11px] font-medium text-[#64748B]">
                    速率 (1~5 QPS)
                  </label>
                  <NativeSelect
                    value={String(pulseQps)}
                    disabled={pulseRunning}
                    onChange={(e) => setPulseQps(Number(e.target.value))}
                    className="w-full font-telemetry text-[12px]"
                  >
                    {[1, 2, 3, 4, 5].map((q) => (
                      <option key={q} value={q}>
                        {q} QPS
                      </option>
                    ))}
                  </NativeSelect>
                </div>

                <div className="sm:col-span-3">
                  <label className="mb-1 block text-[11px] font-medium text-[#64748B]">
                    单次上限 (≤200)
                  </label>
                  <Input
                    type="number"
                    min={1}
                    max={HARD_PULSE_CAP}
                    disabled={pulseRunning}
                    value={pulseLimit}
                    onChange={(e) =>
                      setPulseLimit(
                        Math.min(HARD_PULSE_CAP, Math.max(1, Number(e.target.value) || 1))
                      )
                    }
                    className="font-telemetry text-[12px]"
                  />
                </div>
              </div>

              <div className="mt-3 flex flex-wrap items-center gap-2">
                {!pulseRunning ? (
                  <Button variant="primary" onClick={startPulse}>
                    <Play className="h-3.5 w-3.5" />
                    <span>启动脉冲发信</span>
                  </Button>
                ) : (
                  <Button variant="danger" onClick={stopPulse}>
                    <Square className="h-3.5 w-3.5" />
                    <span>急停脉冲</span>
                  </Button>
                )}
                <span className="text-[12px] text-[#64748B]">
                  连续发信可快速灌满 20 格熔断窗口并直观演示主通道跳闸切流 VENDOR_B 与 15s 后 HALF_OPEN 自愈
                </span>
              </div>
            </div>

            {/* Real-time Pulse Hit Stream */}
            <div className="flex-1 overflow-y-auto max-h-[296px]">
              {pulseItems.length > 0 ? (
                <table className="w-full border-collapse text-left text-[12px]">
                  <thead className="sticky top-0 bg-[#F1F3F6] text-[11px] text-[#64748B]">
                    <tr className="h-8 border-b border-[#E2E6EC]">
                      <th className="px-3">#</th>
                      <th className="px-3">messageId</th>
                      <th className="px-3">命中通道</th>
                      <th className="px-3">受理耗时</th>
                      <th className="px-3">收敛状态</th>
                      <th className="px-3 text-right">联动</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#E2E6EC]">
                    {pulseItems.map((item) => (
                      <tr key={item.bizId} className="h-[34px] hover:bg-[#F6F7F9]">
                        <td className="px-3 font-telemetry text-[#64748B]">#{item.seq}</td>
                        <td className="px-3 font-telemetry text-[#0F172A]">
                          {item.messageId ? (
                            <span className="inline-block max-w-[165px] truncate align-bottom">
                              {item.messageId}
                            </span>
                          ) : (
                            <span className="text-[#DC2626]">{item.error}</span>
                          )}
                        </td>
                        <td className="px-3">
                          <VendorTag vendorCode={item.record?.vendorCode ?? null} />
                        </td>
                        <td className="px-3 font-telemetry text-[#475569]">
                          {item.acceptLatencyMs}ms
                        </td>
                        <td className="px-3">
                          {item.record ? (
                            <MsgStatusBadge status={item.record.status} compact />
                          ) : item.messageId ? (
                            <MsgStatusBadge status={10} compact />
                          ) : (
                            <span className="text-[#DC2626]">入口拦截</span>
                          )}
                        </td>
                        <td className="px-3 text-right">
                          {item.messageId && (
                            <button
                              type="button"
                              onClick={() => {
                                setReplayMessageId(item.messageId!)
                                setReplayVendorMsgId(item.record?.vendorMsgId ?? '')
                                setReplayVendorCode(
                                  item.record?.vendorCode === 'VENDOR_B' ? 'VENDOR_B' : 'VENDOR_A'
                                )
                                toast.info(`已选中 ${item.messageId} 作为回执重放目标`)
                              }}
                              className="text-[11px] font-medium text-[#1D4ED8] hover:underline cursor-pointer"
                            >
                              选为重放目标
                            </button>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              ) : (
                <div className="flex h-[220px] items-center justify-center text-[12px] text-[#64748B]">
                  点击「启动脉冲发信」后，此处实时滚动展示每条演练消息的通道切流与收敛结果。
                </div>
              )}
            </div>
          </section>
        </div>

        {/* Bottom: Unidirectional State Machine Out-of-Order Callback Replay Verifier */}
        <section className="panel-surface">
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
            <div className="flex items-center gap-2">
              <ShieldCheck className="h-4 w-4 text-[#059669]" />
              <h2 className="text-[14px] font-semibold text-[#0F172A]">
                单向状态机防乱序 · 回执重放验证器
              </h2>
            </div>
            <div className="flex flex-wrap gap-1.5">
              <Button
                variant="subtle"
                size="sm"
                onClick={() => {
                  setReplayStatusesText('20, 40, 20, 40')
                  setReplayConcurrent(false)
                  setReplayIntervalMs(100)
                }}
              >
                预设：30 后重放 20/40 干扰
              </Button>
              <Button
                variant="subtle"
                size="sm"
                onClick={() => {
                  setReplayStatusesText('40, 20, 30, 40, 20')
                  setReplayConcurrent(true)
                }}
              >
                预设：5 次并发混合乱序
              </Button>
            </div>
          </div>

          <div className="space-y-4 p-4">
            <div className="grid grid-cols-1 gap-3 md:grid-cols-12">
              <div className="md:col-span-4">
                <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                  目标 messageId（支持流水页带入或脉冲流点选）
                </label>
                <Input
                  value={replayMessageId}
                  onChange={(e) => setReplayMessageId(e.target.value)}
                  placeholder="MSG_..."
                  className="font-telemetry text-[12px]"
                />
              </div>

              <div className="md:col-span-3">
                <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                  vendorMsgId（可选）
                </label>
                <Input
                  value={replayVendorMsgId}
                  onChange={(e) => setReplayVendorMsgId(e.target.value)}
                  placeholder="VA_... / VB_..."
                  className="font-telemetry text-[12px]"
                />
              </div>

              <div className="md:col-span-2">
                <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">模拟来源通道</label>
                <NativeSelect
                  value={replayVendorCode}
                  onChange={(e) => setReplayVendorCode(e.target.value as 'VENDOR_A' | 'VENDOR_B')}
                  className="w-full font-telemetry text-[12px]"
                >
                  <option value="VENDOR_A">VENDOR_A</option>
                  <option value="VENDOR_B">VENDOR_B</option>
                </NativeSelect>
              </div>

              <div className="md:col-span-3">
                <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                  重放状态序列（20 / 30 / 40）
                </label>
                <Input
                  value={replayStatusesText}
                  onChange={(e) => setReplayStatusesText(e.target.value)}
                  placeholder="20, 40, 30, 40"
                  className="font-telemetry text-[12px]"
                />
              </div>
            </div>

            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="flex flex-wrap items-center gap-4 text-[13px]">
                <label className="inline-flex items-center gap-1.5 cursor-pointer">
                  <input
                    type="radio"
                    checked={!replayConcurrent}
                    onChange={() => setReplayConcurrent(false)}
                    className="accent-[#1D4ED8]"
                  />
                  <span>顺序间隔</span>
                  <Input
                    type="number"
                    min={0}
                    max={5000}
                    disabled={replayConcurrent}
                    value={replayIntervalMs}
                    onChange={(e) => setReplayIntervalMs(Number(e.target.value) || 0)}
                    className="h-7 w-20 font-telemetry text-[12px]"
                  />
                  <span className="text-[12px] text-[#64748B]">ms</span>
                </label>

                <label className="inline-flex items-center gap-1.5 cursor-pointer">
                  <input
                    type="radio"
                    checked={replayConcurrent}
                    onChange={() => setReplayConcurrent(true)}
                    className="accent-[#1D4ED8]"
                  />
                  <span>并发齐发（压力验证 CAS 状态锁）</span>
                </label>
              </div>

              <Button
                variant="primary"
                disabled={replayMutation.isPending}
                onClick={() => replayMutation.mutate()}
              >
                {replayMutation.isPending ? '正在执行回执重放...' : '发起回执重放'}
              </Button>
            </div>

            {/* Before / After Diff Output */}
            {replayComparison && (
              <div className="rounded-[6px] border border-[#E2E6EC] bg-[#F6F7F9] p-3.5 space-y-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex flex-wrap items-center gap-2.5 text-[13px]">
                    <span className="text-[#475569]">重放前：</span>
                    {replayComparison.before ? (
                      <MsgStatusBadge status={replayComparison.before.status} />
                    ) : (
                      <span className="font-telemetry text-[12px] text-[#64748B]">未读取前态</span>
                    )}
                    <span className="font-telemetry text-[12px] text-[#64748B]">
                      ({replayComparison.replay.requestedCount} 次{replayComparison.replay.concurrent ? '并发' : '顺序'}回调 · 受理 {replayComparison.replay.successCount})
                    </span>
                    <span className="text-[#475569]">重放后：</span>
                    {replayComparison.after ? (
                      <MsgStatusBadge status={replayComparison.after.status} />
                    ) : (
                      <span className="font-telemetry text-[12px] text-[#64748B]">未读取后态</span>
                    )}
                  </div>

                  {replayComparison.before?.status === 30 &&
                    replayComparison.after?.status === 30 && (
                      <span className="rounded-[2px] border border-[#A7F3D0] bg-[#ECFDF5] px-2 py-0.5 text-[12px] font-semibold text-[#047857]">
                        防回退验证通过：终态 30 免疫乱序干扰
                      </span>
                    )}
                </div>

                <div className="overflow-x-auto rounded-[4px] border border-[#E2E6EC] bg-white">
                  <table className="w-full border-collapse text-left text-[12px]">
                    <thead>
                      <tr className="h-8 border-b border-[#E2E6EC] bg-[#F1F3F6] text-[11px] text-[#64748B]">
                        <th className="px-3">序号</th>
                        <th className="px-3">重放状态</th>
                        <th className="px-3">HTTP 结果</th>
                        <th className="px-3">回调响应</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#E2E6EC]">
                      {replayComparison.replay.attempts.map((a) => (
                        <tr key={a.sequence} className="h-8">
                          <td className="px-3 font-telemetry text-[#64748B]">#{a.sequence}</td>
                          <td className="px-3">
                            <MsgStatusBadge status={a.status} compact />
                          </td>
                          <td className="px-3 font-telemetry">
                            <span className={a.httpSuccess ? 'text-[#059669]' : 'text-[#DC2626]'}>
                              HTTP {a.httpStatus ?? 'ERR'}
                            </span>
                          </td>
                          <td className="px-3 font-telemetry text-[11px] text-[#475569]">
                            {a.errorMessage || a.responseBody || '—'}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            )}
          </div>
        </section>
      </div>

      <ConfirmDialog
        open={resetConfirmOpen}
        onOpenChange={setResetConfirmOpen}
        title="确认重置供应商侧幂等表？"
        description="将清空 mock_vendor 数据库中的 vendor_idempotency 表全部记录，仅用于重新演示供应商幂等去重与故障演练，不影响中台 msg_record 历史流水。"
        confirmLabel="确认清空幂等表"
        loading={resetIdempotencyMutation.isPending}
        onConfirm={() => resetIdempotencyMutation.mutate()}
      />
    </div>
  )
}

function SliderField({
  label,
  value,
  min,
  max,
  step,
  unit,
  isPercent = false,
  onChange,
}: {
  label: string
  value: number
  min: number
  max: number
  step: number
  unit?: string
  isPercent?: boolean
  onChange: (value: number) => void
}) {
  return (
    <div>
      <div className="mb-1 flex items-center justify-between text-[12px]">
        <span className="text-[#475569]">{label}</span>
        <span className="font-telemetry font-semibold text-[#0F172A]">
          {isPercent ? `${(value * 100).toFixed(0)}% (${value.toFixed(2)})` : `${value} ${unit ?? ''}`}
        </span>
      </div>
      <input
        type="range"
        min={min}
        max={max}
        step={step}
        value={value}
        onChange={(e) => onChange(Number(e.target.value))}
        className="h-1.5 w-full cursor-pointer accent-[#1D4ED8]"
      />
    </div>
  )
}
