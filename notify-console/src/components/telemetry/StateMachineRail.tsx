import { Lock } from 'lucide-react'
import { cn } from '@/lib/cn'

interface StateMachineRailProps {
  status: number
  vendorCode?: string | null
  compact?: boolean
}

const FLOW_STEPS = [
  { code: 10, label: '已受理' },
  { code: 15, label: '发送中' },
  { code: 20, label: '通道受理' },
] as const

export function StateMachineRail({ status, vendorCode, compact = false }: StateMachineRailProps) {
  const isTerminalSuccess = status === 30
  const isTerminalFail = status === 40
  const isUnknown = status === 45
  const isTerminal = isTerminalSuccess || isTerminalFail

  // Determine which intermediate stages were reached
  const reachedStep = (code: number) => {
    if (status === code) return 'active'
    if (status === 30) return 'done'
    if (status === 20) return code < 20 ? 'done' : 'pending'
    if (status === 15) return code < 15 ? 'done' : 'pending'
    if (status === 45) return code <= 15 ? 'done' : 'pending'
    if (status === 40) {
      if (code === 10) return 'done'
      if (code === 15 && vendorCode) return 'done'
      return 'pending'
    }
    return 'pending'
  }

  return (
    <div className={cn('rounded-[6px] border border-[#E2E6EC] bg-[#F6F7F9]', compact ? 'p-3' : 'p-3.5')}>
      <div className="mb-2.5 flex items-center justify-between gap-2">
        <span className="text-[12px] font-semibold text-[#0F172A]">单向状态机轨道</span>
        {isTerminal ? (
          <span className="inline-flex items-center gap-1 rounded-[2px] border border-[#CBD2DC] bg-white px-1.5 py-0.5 text-[11px] font-medium text-[#475569]">
            <Lock className="h-3 w-3 text-[#059669]" />
            终态已锁定（免疫乱序回执）
          </span>
        ) : isUnknown ? (
          <span className="inline-flex items-center gap-1 rounded-[2px] border border-[#FDE68A] bg-[#FFFBEB] px-1.5 py-0.5 text-[11px] font-medium text-[#B45309]">
            禁止盲目重投 · 等待回执或主动对账
          </span>
        ) : (
          <span className="text-[11px] text-[#64748B]">状态仅允许单向推进</span>
        )}
      </div>

      <div className="grid grid-cols-4 gap-1.5">
        {FLOW_STEPS.map((step) => {
          const state = reachedStep(step.code)
          return (
            <div
              key={step.code}
              className={cn(
                'flex flex-col rounded-[4px] border px-2 py-1.5',
                state === 'active'
                  ? 'border-[#0284C7] bg-[#F0F9FF] text-[#0369A1]'
                  : state === 'done'
                    ? 'border-[#CBD2DC] bg-white text-[#0F172A]'
                    : 'border-[#E2E6EC] bg-[#F1F3F6] text-[#64748B]'
              )}
            >
              <div className="flex items-center justify-between">
                <span className="font-telemetry text-[11px] font-semibold">{step.code}</span>
                <span
                  className={cn(
                    'h-1.5 w-1.5 rounded-full',
                    state === 'active'
                      ? 'bg-[#0284C7] animate-signal-blink'
                      : state === 'done'
                        ? 'bg-[#059669]'
                        : 'bg-[#CBD2DC]'
                  )}
                />
              </div>
              <span className="mt-0.5 text-[11px] font-medium">{step.label}</span>
            </div>
          )
        })}

        {/* Terminal / Unknown outcome column */}
        <div
          className={cn(
            'flex flex-col rounded-[4px] border px-2 py-1.5',
            isTerminalSuccess
              ? 'border-[#059669] bg-[#ECFDF5] text-[#047857]'
              : isTerminalFail
                ? 'border-[#DC2626] bg-[#FEF2F2] text-[#B91C1C]'
                : isUnknown
                  ? 'border-[#D97706] bg-[#FFFBEB] text-[#B45309]'
                  : 'border-dashed border-[#CBD2DC] bg-white text-[#64748B]'
          )}
        >
          <div className="flex items-center justify-between">
            <span className="font-telemetry text-[11px] font-semibold">
              {isTerminalSuccess ? '30' : isTerminalFail ? '40' : isUnknown ? '45' : '30/40'}
            </span>
            <span
              className={cn(
                'h-1.5 w-1.5 rounded-full',
                isTerminalSuccess
                  ? 'bg-[#059669]'
                  : isTerminalFail
                    ? 'bg-[#DC2626]'
                    : isUnknown
                      ? 'bg-[#D97706] animate-signal-blink'
                      : 'bg-[#CBD2DC]'
              )}
            />
          </div>
          <span className="mt-0.5 text-[11px] font-medium">
            {isTerminalSuccess
              ? '已送达'
              : isTerminalFail
                ? '终态失败'
                : isUnknown
                  ? '结果未知'
                  : '待收敛'}
          </span>
        </div>
      </div>
    </div>
  )
}
