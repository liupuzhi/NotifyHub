import { useState } from 'react'
import {
  AlertTriangle,
  ChevronRight,
  Info,
  Layers,
  PanelLeftClose,
  PanelLeftOpen,
  ShieldAlert,
} from 'lucide-react'
import { cn } from '@/lib/cn'
import { BUSINESS_LINES, REVIEW_QUESTIONS } from '../spec/messageSendSpec'
import { getLineSampleCount } from '../lib/pathMatcher'
import type { BusinessLineId, EvidenceRun, ReviewQuestionSpec } from '../types'

interface PanoramaSidebarProps {
  collapsed: boolean
  onToggleCollapse: () => void
  activeLineId: BusinessLineId
  onSelectLine: (lineId: BusinessLineId) => void
  runs: EvidenceRun[]
  pureSpecMode: boolean
  activeQuestionId: string | null
  onSelectQuestion: (q: ReviewQuestionSpec) => void
}

export function PanoramaSidebar({
  collapsed,
  onToggleCollapse,
  activeLineId,
  onSelectLine,
  runs,
  pureSpecMode,
  activeQuestionId,
  onSelectQuestion,
}: PanoramaSidebarProps) {
  const [questionFilter, setQuestionFilter] = useState<'all' | 'line'>('all')

  const visibleQuestions =
    questionFilter === 'line'
      ? REVIEW_QUESTIONS.filter((q) => q.lineId === activeLineId)
      : REVIEW_QUESTIONS

  if (collapsed) {
    return (
      <aside className="flex w-10 shrink-0 flex-col items-center border-r border-[#E2E6EC] bg-[#F8FAFC] py-2">
        <button
          type="button"
          onClick={onToggleCollapse}
          title="展开 L1 功能全景与审阅问题"
          className="flex h-7 w-7 items-center justify-center rounded-[4px] text-[#475569] hover:bg-[#E2E6EC]/70 hover:text-[#0F172A] cursor-pointer"
        >
          <PanelLeftOpen className="h-4 w-4" />
        </button>
        <div className="mt-3 flex flex-col gap-1.5">
          {BUSINESS_LINES.map((line, i) => (
            <button
              key={line.id}
              type="button"
              onClick={() => onSelectLine(line.id)}
              title={`${line.name}：${line.summary}`}
              className={cn(
                'flex h-7 w-7 items-center justify-center rounded-[4px] font-telemetry text-[11px] font-semibold cursor-pointer',
                activeLineId === line.id
                  ? 'bg-[#1D4ED8] text-white'
                  : 'border border-[#E2E6EC] bg-white text-[#475569] hover:border-[#CBD2DC]'
              )}
            >
              L{i + 1}
            </button>
          ))}
        </div>
      </aside>
    )
  }

  return (
    <aside className="flex w-[224px] shrink-0 flex-col border-r border-[#E2E6EC] bg-[#F8FAFC] overflow-hidden">
      {/* L1 Panorama Header */}
      <div className="flex h-9 shrink-0 items-center justify-between border-b border-[#E2E6EC] px-3">
        <div className="flex items-center gap-1.5 text-[12px] font-semibold text-[#0F172A]">
          <Layers className="h-3.5 w-3.5 text-[#1D4ED8]" />
          <span>L1 功能全景（5 条业务线）</span>
        </div>
        <button
          type="button"
          onClick={onToggleCollapse}
          title="收起全景栏"
          className="flex h-6 w-6 items-center justify-center rounded-[3px] text-[#64748B] hover:bg-[#E2E6EC]/70 hover:text-[#0F172A] cursor-pointer"
        >
          <PanelLeftClose className="h-3.5 w-3.5" />
        </button>
      </div>

      {/* Business Lines List */}
      <div className="shrink-0 space-y-1 border-b border-[#E2E6EC] p-2">
        {BUSINESS_LINES.map((line, index) => {
          const isActive = line.id === activeLineId
          const sampleCount = getLineSampleCount(line.id, runs)
          const qCount = REVIEW_QUESTIONS.filter((q) => q.lineId === line.id).length
          return (
            <button
              key={line.id}
              type="button"
              onClick={() => onSelectLine(line.id)}
              className={cn(
                'group relative flex w-full flex-col rounded-[4px] border px-2.5 py-2 text-left transition-colors cursor-pointer',
                isActive
                  ? 'border-[#1D4ED8] bg-white shadow-2xs'
                  : 'border-transparent bg-transparent hover:border-[#E2E6EC] hover:bg-white/80'
              )}
            >
              <div className="flex items-center justify-between gap-1.5">
                <div className="flex min-w-0 items-center gap-1.5">
                  <span
                    className={cn(
                      'inline-flex h-4 w-4 shrink-0 items-center justify-center rounded-[3px] font-telemetry text-[10px] font-semibold',
                      isActive ? 'bg-[#1D4ED8] text-white' : 'bg-[#E2E6EC] text-[#475569]'
                    )}
                  >
                    {index + 1}
                  </span>
                  <span
                    className={cn(
                      'truncate text-[12px] font-semibold',
                      isActive ? 'text-[#0F172A]' : 'text-[#334155]'
                    )}
                  >
                    {line.name}
                  </span>
                </div>
                <ChevronRight
                  className={cn(
                    'h-3.5 w-3.5 shrink-0 transition-transform',
                    isActive ? 'text-[#1D4ED8] translate-x-0.5' : 'text-[#94A3B8]'
                  )}
                />
              </div>

              <div className="mt-1 flex flex-wrap items-center gap-1.5 pl-5 text-[10px] text-[#64748B]">
                <span className="font-telemetry">{line.entrypoints.length} 入口</span>
                <span>·</span>
                <span className="font-telemetry">{line.nodes.length} 阶段</span>
                {!pureSpecMode && (
                  <>
                    <span>·</span>
                    <span className="font-telemetry">
                      {sampleCount > 0 ? `${sampleCount} 样本` : '0 样本'}
                    </span>
                    {qCount > 0 && (
                      <span className="rounded-[2px] border border-[#FDE68A] bg-[#FFFBEB] px-1 font-telemetry text-[#B45309]">
                        {qCount} 审阅点
                      </span>
                    )}
                  </>
                )}
              </div>
            </button>
          )
        })}
      </div>

      {/* Review Questions Queue */}
      {!pureSpecMode ? (
        <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <div className="flex shrink-0 items-center justify-between border-b border-[#E2E6EC] bg-[#F1F3F6] px-3 py-1.5">
            <span className="text-[11px] font-semibold text-[#0F172A]">
              审阅问题点 ({visibleQuestions.length})
            </span>
            <div className="inline-flex rounded-[3px] border border-[#CBD2DC] bg-white p-0.5 text-[10px]">
              <button
                type="button"
                onClick={() => setQuestionFilter('all')}
                className={cn(
                  'rounded-[2px] px-1.5 py-0.5 font-medium cursor-pointer',
                  questionFilter === 'all' ? 'bg-[#1D4ED8] text-white' : 'text-[#64748B]'
                )}
              >
                全部
              </button>
              <button
                type="button"
                onClick={() => setQuestionFilter('line')}
                className={cn(
                  'rounded-[2px] px-1.5 py-0.5 font-medium cursor-pointer',
                  questionFilter === 'line' ? 'bg-[#1D4ED8] text-white' : 'text-[#64748B]'
                )}
              >
                当前线
              </button>
            </div>
          </div>

          <div className="flex-1 space-y-1.5 overflow-y-auto p-2">
            {visibleQuestions.map((q) => {
              const isSelected = activeQuestionId === q.id
              return (
                <button
                  key={q.id}
                  type="button"
                  onClick={() => onSelectQuestion(q)}
                  className={cn(
                    'flex w-full flex-col rounded-[4px] border p-2 text-left transition-colors cursor-pointer',
                    isSelected
                      ? 'border-[#D97706] bg-[#FFFBEB]'
                      : 'border-[#E2E6EC] bg-white hover:border-[#CBD2DC]'
                  )}
                >
                  <div className="flex items-center justify-between gap-1">
                    <span className="inline-flex items-center gap-1 font-telemetry text-[11px] font-semibold">
                      {q.severity === 'high' ? (
                        <ShieldAlert className="h-3.5 w-3.5 text-[#DC2626]" />
                      ) : q.severity === 'medium' ? (
                        <AlertTriangle className="h-3.5 w-3.5 text-[#D97706]" />
                      ) : (
                        <Info className="h-3.5 w-3.5 text-[#0284C7]" />
                      )}
                      <span
                        className={cn(
                          q.severity === 'high'
                            ? 'text-[#B91C1C]'
                            : q.severity === 'medium'
                              ? 'text-[#B45309]'
                              : 'text-[#0369A1]'
                        )}
                      >
                        {q.id}
                      </span>
                    </span>
                    <span className="rounded-[2px] bg-[#F1F3F6] px-1 py-0.5 font-telemetry text-[10px] text-[#64748B]">
                      {q.sampleRunIds.length} 样本
                    </span>
                  </div>
                  <p className="mt-1 line-clamp-2 text-[11px] font-medium leading-4 text-[#0F172A]">
                    {q.title}
                  </p>
                </button>
              )
            })}
          </div>
        </div>
      ) : (
        <div className="flex-1 p-3 text-[12px] text-[#64748B]">
          <p className="font-medium text-[#0F172A]">当前处于「纯净说明态」</p>
          <p className="mt-1 leading-5">
            已隐藏运行记录与审阅问题提示，便于陌生开发者不受干扰地从 L1 全景 → L2 流程 → L3 机制 → L4 代码独立理解发送消息功能。
          </p>
        </div>
      )}
    </aside>
  )
}
