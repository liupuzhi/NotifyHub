import {
  AlertTriangle,
  BookOpen,
  CheckCircle2,
  Clock,
  Code2,
  GitBranch,
  HelpCircle,
  Sparkles,
  XCircle,
} from 'lucide-react'
import { cn } from '@/lib/cn'
import type { InfoNature, NodeEvalState } from '../types'

const NATURE_META: Record<
  InfoNature,
  { label: string; className: string; icon: React.ComponentType<{ className?: string }> }
> = {
  spec: {
    label: '规定',
    className: 'border-[#C7D2FE] bg-[#EEF2FF] text-[#3730A3]',
    icon: BookOpen,
  },
  implementation: {
    label: '静态实现',
    className: 'border-[#CBD2DC] bg-[#F1F3F6] text-[#334155]',
    icon: Code2,
  },
  observed: {
    label: '实测行为',
    className: 'border-[#BAE6FD] bg-[#F0F9FF] text-[#0369A1]',
    icon: CheckCircle2,
  },
  outcome: {
    label: '最终结果',
    className: 'border-[#A7F3D0] bg-[#ECFDF5] text-[#047857]',
    icon: CheckCircle2,
  },
  derived: {
    label: '推断',
    className: 'border-[#DDD6FE] bg-[#F5F3FF] text-[#6D28D9]',
    icon: Sparkles,
  },
  unknown: {
    label: '未知',
    className: 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309]',
    icon: HelpCircle,
  },
}

export function NatureBadge({
  nature,
  compact = false,
  className,
}: {
  nature: InfoNature
  compact?: boolean
  className?: string
}) {
  const meta = NATURE_META[nature]
  const Icon = meta.icon
  return (
    <span
      className={cn(
        'inline-flex items-center gap-1 rounded-[3px] border font-medium whitespace-nowrap',
        compact ? 'px-1.5 py-0 text-[10px] leading-4' : 'px-1.5 py-0.5 text-[11px] leading-4',
        meta.className,
        className
      )}
    >
      <Icon className="h-3 w-3 shrink-0" />
      <span>{meta.label}</span>
    </span>
  )
}

const EVAL_META: Record<
  NodeEvalState,
  { symbol: string; label: string; badgeClass: string; icon: React.ComponentType<{ className?: string }> }
> = {
  default: {
    symbol: '○',
    label: '静态机制',
    badgeClass: 'border-[#E2E6EC] bg-[#F6F7F9] text-[#475569]',
    icon: Code2,
  },
  evidenced: {
    symbol: '✓',
    label: '实测证实',
    badgeClass: 'border-[#A7F3D0] bg-[#ECFDF5] text-[#047857]',
    icon: CheckCircle2,
  },
  diverged: {
    symbol: '!',
    label: '跨源分歧',
    badgeClass: 'border-[#FCA5A5] bg-[#FEF2F2] text-[#B91C1C]',
    icon: AlertTriangle,
  },
  pending: {
    symbol: '◷',
    label: '待收敛',
    badgeClass: 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309]',
    icon: Clock,
  },
  excluded: {
    symbol: '✕',
    label: '证据排除',
    badgeClass: 'border-[#CBD2DC] bg-[#F1F3F6] text-[#64748B]',
    icon: XCircle,
  },
  unobserved: {
    symbol: '?',
    label: '未观测',
    badgeClass: 'border-dashed border-[#CBD2DC] bg-[#F8FAFC] text-[#64748B]',
    icon: HelpCircle,
  },
  simulated: {
    symbol: '▷',
    label: '静态推演',
    badgeClass: 'border-[#C4B5FD] bg-[#F5F3FF] text-[#6D28D9]',
    icon: GitBranch,
  },
}

export function EvalStateBadge({
  state,
  text,
  className,
}: {
  state: NodeEvalState
  text?: string
  className?: string
}) {
  const meta = EVAL_META[state]
  const Icon = meta.icon
  return (
    <span
      className={cn(
        'inline-flex items-center gap-1 rounded-[3px] border px-1.5 py-0.5 text-[11px] font-medium leading-4',
        meta.badgeClass,
        className
      )}
    >
      <Icon className="h-3 w-3 shrink-0" />
      <span className="truncate">{text || meta.label}</span>
    </span>
  )
}
