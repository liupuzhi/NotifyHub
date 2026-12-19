import { cn } from '@/lib/cn'
import type { BatchTaskStatus, ChannelType, MsgStatusCode } from '@/lib/types'

interface StatusMeta {
  code: number
  label: string
  shortLabel: string
  toneClass: string
  dotClass: string
}

export const MSG_STATUS_META: Record<MsgStatusCode, StatusMeta> = {
  10: {
    code: 10,
    label: '已受理',
    shortLabel: '已受理',
    toneClass: 'border-[#BAE6FD] bg-[#F0F9FF] text-[#0369A1]',
    dotClass: 'bg-[#0284C7]',
  },
  15: {
    code: 15,
    label: '发送中',
    shortLabel: '发送中',
    toneClass: 'border-[#BAE6FD] bg-[#F0F9FF] text-[#0369A1]',
    dotClass: 'bg-[#0284C7]',
  },
  20: {
    code: 20,
    label: '通道已受理',
    shortLabel: '通道受理',
    toneClass: 'border-[#BAE6FD] bg-[#F0F9FF] text-[#0369A1]',
    dotClass: 'bg-[#0284C7]',
  },
  30: {
    code: 30,
    label: '已送达',
    shortLabel: '已送达',
    toneClass: 'border-[#A7F3D0] bg-[#ECFDF5] text-[#047857]',
    dotClass: 'bg-[#059669]',
  },
  40: {
    code: 40,
    label: '终态失败',
    shortLabel: '发送失败',
    toneClass: 'border-[#FECACA] bg-[#FEF2F2] text-[#B91C1C]',
    dotClass: 'bg-[#DC2626]',
  },
  45: {
    code: 45,
    label: '结果未知',
    shortLabel: '待对账',
    toneClass: 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309]',
    dotClass: 'bg-[#D97706]',
  },
}

export function MsgStatusBadge({
  status,
  compact = false,
  className,
}: {
  status: number
  compact?: boolean
  className?: string
}) {
  const meta = MSG_STATUS_META[status as MsgStatusCode] ?? {
    code: status,
    label: '未知状态',
    shortLabel: '未知',
    toneClass: 'border-[#E2E6EC] bg-[#F1F3F6] text-[#475569]',
    dotClass: 'bg-[#64748B]',
  }

  return (
    <span
      className={cn(
        'inline-flex items-center gap-1.5 rounded-[2px] border px-1.5 py-0.5 text-[12px] font-medium leading-4 whitespace-nowrap',
        meta.toneClass,
        className
      )}
    >
      <span className={cn('h-1.5 w-1.5 rounded-full shrink-0', meta.dotClass)} />
      <span className="font-telemetry font-semibold">{meta.code}</span>
      <span>{compact ? meta.shortLabel : meta.label}</span>
    </span>
  )
}

const BATCH_STATUS_META: Record<BatchTaskStatus, { label: string; toneClass: string; dotClass: string }> = {
  RUNNING: {
    label: '投递中',
    toneClass: 'border-[#BAE6FD] bg-[#F0F9FF] text-[#0369A1]',
    dotClass: 'bg-[#0284C7] animate-signal-blink',
  },
  COMPLETED: {
    label: '入队完成',
    toneClass: 'border-[#A7F3D0] bg-[#ECFDF5] text-[#047857]',
    dotClass: 'bg-[#059669]',
  },
  CANCELLED: {
    label: '已撤回',
    toneClass: 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309]',
    dotClass: 'bg-[#D97706]',
  },
  FAILED: {
    label: '任务异常',
    toneClass: 'border-[#FECACA] bg-[#FEF2F2] text-[#B91C1C]',
    dotClass: 'bg-[#DC2626]',
  },
}

export function BatchStatusBadge({
  status,
  className,
}: {
  status: string
  className?: string
}) {
  const meta = BATCH_STATUS_META[status as BatchTaskStatus] ?? {
    label: status,
    toneClass: 'border-[#E2E6EC] bg-[#F1F3F6] text-[#475569]',
    dotClass: 'bg-[#64748B]',
  }
  return (
    <span
      className={cn(
        'inline-flex items-center gap-1.5 rounded-[2px] border px-1.5 py-0.5 text-[12px] font-medium leading-4 whitespace-nowrap',
        meta.toneClass,
        className
      )}
    >
      <span className={cn('h-1.5 w-1.5 rounded-full shrink-0', meta.dotClass)} />
      <span>{meta.label}</span>
    </span>
  )
}

export function ChannelTag({ channelType }: { channelType: ChannelType | string | null }) {
  if (!channelType) return <span className="text-[#64748B]">—</span>
  const isSms = channelType === 'SMS'
  return (
    <span
      className={cn(
        'inline-flex items-center rounded-[2px] border px-1.5 py-0.5 font-telemetry text-[11px] font-medium leading-4',
        isSms
          ? 'border-[#CBD2DC] bg-white text-[#0F172A]'
          : 'border-[#E2E6EC] bg-[#F1F3F6] text-[#475569]'
      )}
    >
      {channelType}
    </span>
  )
}

export function PriorityTag({ priority }: { priority: number | null }) {
  if (!priority) return <span className="text-[#64748B]">—</span>
  const high = priority === 1
  return (
    <span
      className={cn(
        'inline-flex items-center gap-1 rounded-[2px] border px-1.5 py-0.5 text-[11px] font-medium leading-4',
        high
          ? 'border-[#BFDBFE] bg-[#EFF6FF] text-[#1D4ED8]'
          : 'border-[#E2E6EC] bg-[#F1F3F6] text-[#475569]'
      )}
    >
      <span className="font-telemetry font-semibold">{high ? 'P1' : 'P2'}</span>
      <span>{high ? '高优' : '低优'}</span>
    </span>
  )
}

export function VendorTag({ vendorCode }: { vendorCode: string | null }) {
  if (!vendorCode) return <span className="font-telemetry text-[12px] text-[#64748B]">—</span>
  const isBackup = vendorCode === 'VENDOR_B'
  return (
    <span
      className={cn(
        'inline-flex items-center rounded-[2px] border px-1.5 py-0.5 font-telemetry text-[11px] font-medium leading-4',
        isBackup
          ? 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309]'
          : 'border-[#E2E6EC] bg-[#F1F3F6] text-[#0F172A]'
      )}
    >
      {vendorCode}
    </span>
  )
}
