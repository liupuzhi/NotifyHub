import { useEffect, useMemo, useState } from 'react'
import { cn } from '@/lib/cn'
import type { CallOutcome, CircuitBreakerStatus } from '@/lib/types'

interface CircuitTopologyStripProps {
  breaker: CircuitBreakerStatus | undefined
  vendorACount?: number
  vendorBCount?: number
  vendorARightNote?: string
  vendorBRightNote?: string
  title?: string
  headerExtra?: React.ReactNode
}

function slotColorClass(outcome: CallOutcome | undefined): string {
  if (!outcome) return 'border-[#CBD2DC] bg-[#F6F7F9]'
  switch (outcome) {
    case 'SUCCESS':
      return 'border-[#059669] bg-[#059669]'
    case 'SLOW_SUCCESS':
      return 'border-[#D97706] bg-[#D97706]'
    case 'FAILURE':
    case 'SLOW_FAILURE':
      return 'border-[#DC2626] bg-[#DC2626]'
  }
}

function slotTooltip(outcome: CallOutcome | undefined, idx: number): string {
  if (!outcome) return `槽位 #${idx + 1}：空`
  const map: Record<CallOutcome, string> = {
    SUCCESS: '快速成功',
    SLOW_SUCCESS: '慢调用成功 (>1000ms)',
    FAILURE: '调用失败',
    SLOW_FAILURE: '慢调用失败 (>1000ms)',
  }
  return `槽位 #${idx + 1}：${map[outcome]}`
}

export function CircuitTopologyStrip({
  breaker,
  vendorACount,
  vendorBCount,
  vendorARightNote,
  vendorBRightNote,
  title = '主备通道电路拓扑与 vendorA 熔断窗口',
  headerExtra,
}: CircuitTopologyStripProps) {
  const state = breaker?.state ?? 'CLOSED'
  const isOpen = state === 'OPEN' || state === 'FORCED_OPEN'
  const isHalfOpen = state === 'HALF_OPEN'
  const isClosed = !isOpen && !isHalfOpen

  // Live 1s countdown while OPEN using server openedAtEpochMs + waitDurationInOpenStateMs
  const [nowMs, setNowMs] = useState(() => Date.now())
  useEffect(() => {
    if (!isOpen) return
    const timer = window.setInterval(() => setNowMs(Date.now()), 250)
    return () => window.clearInterval(timer)
  }, [isOpen])

  const openRemainingSec = useMemo(() => {
    if (!isOpen || !breaker?.openedAtEpochMs) return null
    const waitMs = breaker.waitDurationInOpenStateMs ?? 15000
    const remain = Math.ceil((breaker.openedAtEpochMs + waitMs - nowMs) / 1000)
    return Math.max(0, remain)
  }, [isOpen, breaker?.openedAtEpochMs, breaker?.waitDurationInOpenStateMs, nowMs])

  const windowSize = breaker?.slidingWindowSize ?? 20
  const bufferedCalls = breaker?.bufferedCalls ?? 0
  const outcomes = breaker?.recentCallOutcomes ?? []

  // Build exact N-slot matrix
  const slots: Array<CallOutcome | undefined> = useMemo(() => {
    const arr: Array<CallOutcome | undefined> = new Array(windowSize).fill(undefined)
    const slice = outcomes.slice(-windowSize)
    for (let i = 0; i < slice.length; i++) {
      arr[i] = slice[i]
    }
    return arr
  }, [outcomes, windowSize])

  const totalVendor = (vendorACount ?? 0) + (vendorBCount ?? 0)
  const shareA = totalVendor > 0 ? (((vendorACount ?? 0) / totalVendor) * 100).toFixed(1) : null
  const shareB = totalVendor > 0 ? (((vendorBCount ?? 0) / totalVendor) * 100).toFixed(1) : null

  const failureRateVal = breaker && breaker.failureRate >= 0 ? breaker.failureRate : null
  const slowRateVal = breaker && breaker.slowCallRate >= 0 ? breaker.slowCallRate : null
  const failureThreshold = breaker?.failureRateThreshold ?? 50
  const slowThreshold = breaker?.slowCallRateThreshold ?? 50
  const slowDurationMs = breaker?.slowCallDurationThresholdMs ?? 1000
  const halfOpenLimit = breaker?.permittedNumberOfCallsInHalfOpenState ?? 5

  const gateStroke = isOpen ? '#DC2626' : isHalfOpen ? '#D97706' : '#059669'
  const gateBg = isOpen ? '#FEF2F2' : isHalfOpen ? '#FFFBEB' : '#ECFDF5'
  const gateText = isOpen ? '#B91C1C' : isHalfOpen ? '#B45309' : '#047857'

  return (
    <section className="panel-surface overflow-hidden">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
        <div className="flex items-center gap-2.5">
          <h2 className="text-[14px] font-semibold text-[#0F172A]">{title}</h2>
          <span
            className="inline-flex items-center gap-1.5 rounded-[2px] border px-2 py-0.5 font-telemetry text-[11px] font-semibold"
            style={{ borderColor: gateStroke, backgroundColor: gateBg, color: gateText }}
          >
            <span
              className={cn(
                'h-1.5 w-1.5 rounded-full',
                isOpen ? 'bg-[#DC2626] animate-signal-blink' : isHalfOpen ? 'bg-[#D97706] animate-signal-blink' : 'bg-[#059669]'
              )}
            />
            <span>{state}</span>
            {isOpen && openRemainingSec !== null && (
              <span className="ml-0.5 font-normal">冷却 {openRemainingSec}s</span>
            )}
            {isHalfOpen && (
              <span className="ml-0.5 font-normal">
                探测 {Math.min(bufferedCalls, halfOpenLimit)}/{halfOpenLimit}
              </span>
            )}
          </span>
        </div>
        {headerExtra}
      </div>

      {/* Engineered SVG Circuit Topology */}
      <div className="px-4 pt-4 pb-3">
        <div className="overflow-x-auto">
          <svg
            viewBox="0 0 920 150"
            className="h-auto w-full min-w-[660px]"
            role="img"
            aria-label="主备短信通道电路拓扑"
          >
            {/* Left source node: notify-core */}
            <rect
              x="8"
              y="32"
              width="148"
              height="52"
              rx="4"
              fill="#F1F3F6"
              stroke="#CBD2DC"
              strokeWidth="1.25"
            />
            <text x="82" y="53" textAnchor="middle" fill="#0F172A" fontSize="13" fontWeight="600" fontFamily="JetBrains Mono, monospace">
              notify-core
            </text>
            <text x="82" y="71" textAnchor="middle" fill="#64748B" fontSize="11">
              SmsVendorGateway
            </text>

            {/* Primary trunk line from notify-core to gate */}
            <line
              x1="156"
              y1="58"
              x2="244"
              y2="58"
              stroke="#1D4ED8"
              strokeWidth="2.2"
            />
            <polygon points="246,58 238,53.5 238,62.5" fill="#1D4ED8" />

            {/* Circuit Breaker Gate Node */}
            <rect
              x="250"
              y="22"
              width="256"
              height="72"
              rx="4"
              fill={gateBg}
              stroke={gateStroke}
              strokeWidth="1.5"
            />
            <text x="378" y="44" textAnchor="middle" fill="#475569" fontSize="11" fontWeight="500">
              Resilience4j 熔断闸门 (vendorA)
            </text>
            <text x="378" y="65" textAnchor="middle" fill={gateText} fontSize="14" fontWeight="700" fontFamily="JetBrains Mono, monospace">
              {isOpen
                ? openRemainingSec !== null
                  ? `OPEN · 冷却 ${openRemainingSec}s`
                  : 'OPEN · 主通道熔断'
                : isHalfOpen
                  ? `HALF_OPEN · 探测 ${Math.min(bufferedCalls, halfOpenLimit)}/${halfOpenLimit}`
                  : 'CLOSED · 正常放行'}
            </text>
            <text x="378" y="83" textAnchor="middle" fill="#64748B" fontSize="10.5" fontFamily="JetBrains Mono, monospace">
              {`窗口 ${bufferedCalls}/${windowSize}  最小样本 ${breaker?.minimumNumberOfCalls ?? 10}  拒放 ${breaker?.notPermittedCalls ?? 0}`}
            </text>

            {/* Line to VENDOR_A (Primary) */}
            {isOpen ? (
              <>
                <line
                  x1="506"
                  y1="44"
                  x2="566"
                  y2="44"
                  stroke="#DC2626"
                  strokeWidth="1.75"
                  strokeDasharray="4 4"
                />
                {/* Breaker open symbol X */}
                <line x1="572" y1="37" x2="586" y2="51" stroke="#DC2626" strokeWidth="2" />
                <line x1="586" y1="37" x2="572" y2="51" stroke="#DC2626" strokeWidth="2" />
                <line
                  x1="592"
                  y1="44"
                  x2="634"
                  y2="44"
                  stroke="#CBD2DC"
                  strokeWidth="1.5"
                  strokeDasharray="4 4"
                />
              </>
            ) : (
              <>
                <line
                  x1="506"
                  y1="44"
                  x2="632"
                  y2="44"
                  stroke={isHalfOpen ? '#D97706' : '#059669'}
                  strokeWidth="2.2"
                  strokeDasharray={isHalfOpen ? '6 4' : undefined}
                  className={isHalfOpen ? 'animate-route-flow' : undefined}
                />
                <polygon
                  points="636,44 628,39.5 628,48.5"
                  fill={isHalfOpen ? '#D97706' : '#059669'}
                />
              </>
            )}

            {/* Failover Line to VENDOR_B (Backup) */}
            <path
              d="M 378 94 L 378 120 L 632 120"
              fill="none"
              stroke={isOpen ? '#1D4ED8' : '#CBD2DC'}
              strokeWidth={isOpen ? '2.4' : '1.4'}
              strokeDasharray={isOpen ? '8 4' : '4 4'}
              className={isOpen ? 'animate-route-flow' : undefined}
            />
            <polygon
              points="636,120 628,115.5 628,124.5"
              fill={isOpen ? '#1D4ED8' : '#CBD2DC'}
            />
            <text
              x="506"
              y="113"
              textAnchor="middle"
              fill={isOpen ? '#1D4ED8' : '#64748B'}
              fontSize="11"
              fontWeight={isOpen ? '600' : '400'}
            >
              {isOpen ? '主通道已跳闸 · 无感切流备通道 VENDOR_B' : '主通道故障或跳闸 OPEN 时自动切流'}
            </text>

            {/* Right Top Node: VENDOR_A */}
            <rect
              x="640"
              y="16"
              width="272"
              height="54"
              rx="4"
              fill={isClosed ? '#FFFFFF' : '#F6F7F9'}
              stroke={isClosed ? '#059669' : isHalfOpen ? '#D97706' : '#CBD2DC'}
              strokeWidth={isClosed ? '1.5' : '1.25'}
            />
            <text x="654" y="38" fill="#0F172A" fontSize="13" fontWeight="600" fontFamily="JetBrains Mono, monospace">
              VENDOR_A
            </text>
            <text x="728" y="38" fill="#64748B" fontSize="11">
              主通道
            </text>
            <text x="898" y="38" textAnchor="end" fill={isClosed ? '#059669' : '#64748B'} fontSize="11.5" fontWeight="600" fontFamily="JetBrains Mono, monospace">
              {shareA !== null ? `${shareA}%` : isClosed ? 'ACTIVE' : 'BYPASS'}
            </text>
            <text x="654" y="57" fill="#64748B" fontSize="11" fontFamily="JetBrains Mono, monospace">
              {vendorACount !== undefined ? `总请求 ${vendorACount.toLocaleString()}` : '独立 HttpClient5 连接池'}
            </text>
            {vendorARightNote && (
              <text x="898" y="57" textAnchor="end" fill="#475569" fontSize="11" fontFamily="JetBrains Mono, monospace">
                {vendorARightNote}
              </text>
            )}

            {/* Right Bottom Node: VENDOR_B */}
            <rect
              x="640"
              y="90"
              width="272"
              height="52"
              rx="4"
              fill={isOpen ? '#EFF6FF' : '#FFFFFF'}
              stroke={isOpen ? '#1D4ED8' : '#E2E6EC'}
              strokeWidth={isOpen ? '1.75' : '1.25'}
            />
            <text x="654" y="112" fill="#0F172A" fontSize="13" fontWeight="600" fontFamily="JetBrains Mono, monospace">
              VENDOR_B
            </text>
            <text x="728" y="112" fill="#64748B" fontSize="11">
              备通道
            </text>
            <text x="898" y="112" textAnchor="end" fill={isOpen ? '#1D4ED8' : '#64748B'} fontSize="11.5" fontWeight="600" fontFamily="JetBrains Mono, monospace">
              {shareB !== null ? `${shareB}%` : isOpen ? 'FAILOVER' : 'STANDBY'}
            </text>
            <text x="654" y="130" fill="#64748B" fontSize="11" fontFamily="JetBrains Mono, monospace">
              {vendorBCount !== undefined ? `总请求 ${vendorBCount.toLocaleString()}` : '隔离故障域 · 随时接管'}
            </text>
            {vendorBRightNote && (
              <text x="898" y="130" textAnchor="end" fill="#475569" fontSize="11" fontFamily="JetBrains Mono, monospace">
                {vendorBRightNote}
              </text>
            )}
          </svg>
        </div>
      </div>

      {/* 20-Slot Sliding Window Matrix & Dual Threshold Telemetry */}
      <div className="border-t border-[#E2E6EC] bg-[#F6F7F9]/60 px-4 py-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <span className="text-[12px] font-medium text-[#475569]">
              最近 {windowSize} 次滑动窗口点阵
            </span>
            <span className="font-telemetry text-[12px] font-semibold text-[#0F172A]">
              {bufferedCalls} / {windowSize}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-3 text-[11px] text-[#64748B]">
            <span className="inline-flex items-center gap-1">
              <span className="h-2.5 w-2.5 rounded-[2px] bg-[#059669]" />
              快速成功
            </span>
            <span className="inline-flex items-center gap-1">
              <span className="h-2.5 w-2.5 rounded-[2px] bg-[#D97706]" />
              慢调用成功
            </span>
            <span className="inline-flex items-center gap-1">
              <span className="h-2.5 w-2.5 rounded-[2px] bg-[#DC2626]" />
              失败
            </span>
            <span className="inline-flex items-center gap-1">
              <span className="h-2.5 w-2.5 rounded-[2px] border border-[#CBD2DC] bg-[#F6F7F9]" />
              未填充
            </span>
          </div>
        </div>

        {/* Dot matrix cells */}
        <div
          className="mt-2 grid gap-1.5"
          style={{ gridTemplateColumns: `repeat(${windowSize}, minmax(0, 1fr))` }}
        >
          {slots.map((outcome, idx) => (
            <div
              key={idx}
              title={slotTooltip(outcome, idx)}
              className={cn(
                'h-4 rounded-[2px] border transition-colors',
                slotColorClass(outcome)
              )}
            />
          ))}
        </div>

        {/* Failure rate & slow call rate progress bars with threshold hairline */}
        <div className="mt-3 grid grid-cols-1 gap-3 md:grid-cols-3">
          <RateGauge
            label="失败率"
            value={failureRateVal}
            threshold={failureThreshold}
            color="#DC2626"
            subtext={`失败 ${breaker?.failedCalls ?? 0} 次 / 阈值 ${failureThreshold}%`}
          />
          <RateGauge
            label={`慢调用率 (>${slowDurationMs}ms)`}
            value={slowRateVal}
            threshold={slowThreshold}
            color="#D97706"
            subtext={`慢调用 ${breaker?.slowCalls ?? 0} 次 / 阈值 ${slowThreshold}%`}
          />
          <div className="flex flex-col justify-between rounded-[4px] border border-[#E2E6EC] bg-white px-3 py-2">
            <div className="flex items-center justify-between text-[12px]">
              <span className="text-[#475569]">熔断期间拒放调用</span>
              <span className="font-telemetry text-[13px] font-semibold text-[#0F172A]">
                {(breaker?.notPermittedCalls ?? 0).toLocaleString()} 次
              </span>
            </div>
            <div className="mt-1 flex items-center justify-between text-[11px] text-[#64748B] font-telemetry">
              <span>成功 {breaker?.successfulCalls ?? 0}</span>
              <span>最小统计样本 {breaker?.minimumNumberOfCalls ?? 10}</span>
            </div>
          </div>
        </div>
      </div>
    </section>
  )
}

function RateGauge({
  label,
  value,
  threshold,
  color,
  subtext,
}: {
  label: string
  value: number | null
  threshold: number
  color: string
  subtext: string
}) {
  const pct = value !== null ? Math.min(100, Math.max(0, value)) : 0
  const exceeded = value !== null && value >= threshold

  return (
    <div className="rounded-[4px] border border-[#E2E6EC] bg-white px-3 py-2">
      <div className="flex items-center justify-between text-[12px]">
        <span className="text-[#475569]">{label}</span>
        <span
          className={cn(
            'font-telemetry text-[13px] font-semibold',
            exceeded ? 'text-[#DC2626]' : 'text-[#0F172A]'
          )}
        >
          {value !== null ? `${value.toFixed(1)}%` : '样本不足'}
        </span>
      </div>
      <div className="relative mt-1.5 h-1.5 w-full overflow-hidden rounded-[2px] bg-[#F1F3F6]">
        <div
          className="h-full transition-all"
          style={{ width: `${pct}%`, backgroundColor: exceeded ? color : '#1D4ED8' }}
        />
        <div
          className="absolute top-0 bottom-0 w-[1.5px] bg-[#0F172A]/60"
          style={{ left: `${Math.min(100, threshold)}%` }}
          title={`阈值 ${threshold}%`}
        />
      </div>
      <div className="mt-1 font-telemetry text-[11px] text-[#64748B]">{subtext}</div>
    </div>
  )
}
