import {
  AlertTriangle,
  ArrowRight,
  ArrowRightLeft,
  Code2,
  FileCode2,
  GitFork,
  PanelRightClose,
  PanelRightOpen,
  Settings2,
  TestTube2,
} from 'lucide-react'
import { cn } from '@/lib/cn'
import { BUSINESS_LINES, REVIEW_QUESTIONS } from '../spec/messageSendSpec'
import { EvalStateBadge, NatureBadge } from './NatureBadge'
import type {
  BusinessLineId,
  EvidenceRun,
  FlowNodeSpec,
  NodeEvaluation,
  ReviewQuestionSpec,
} from '../types'

interface NodeInspectorProps {
  collapsed: boolean
  onToggleCollapse: () => void
  node: FlowNodeSpec
  nodeEval: NodeEvaluation | null
  selectedRun: EvidenceRun | null
  pureSpecMode: boolean
  activeQuestion: ReviewQuestionSpec | null
  onJumpToLine: (lineId: BusinessLineId) => void
  onSelectRunById: (runId: string) => void
  onSelectQuestion: (q: ReviewQuestionSpec) => void
  onOpenEvidenceDrawer: () => void
}

export function NodeInspector({
  collapsed,
  onToggleCollapse,
  node,
  nodeEval,
  selectedRun,
  pureSpecMode,
  activeQuestion,
  onJumpToLine,
  onSelectRunById,
  onSelectQuestion,
  onOpenEvidenceDrawer,
}: NodeInspectorProps) {
  const linkedQuestions = pureSpecMode
    ? []
    : REVIEW_QUESTIONS.filter((q) => q.nodeId === node.id)

  if (collapsed) {
    return (
      <aside className="flex w-10 shrink-0 flex-col items-center border-l border-[#E2E6EC] bg-white py-2">
        <button
          type="button"
          onClick={onToggleCollapse}
          title="展开 L3 节点机制与 L4 依据检查器"
          className="flex h-7 w-7 items-center justify-center rounded-[4px] text-[#475569] hover:bg-[#F1F3F6] hover:text-[#0F172A] cursor-pointer"
        >
          <PanelRightOpen className="h-4 w-4" />
        </button>
      </aside>
    )
  }

  return (
    <aside className="flex w-full shrink-0 flex-col border-t border-[#E2E6EC] bg-white lg:w-[348px] xl:w-[384px] lg:border-l lg:border-t-0 overflow-hidden">
      {/* Header */}
      <div className="flex h-9 shrink-0 items-center justify-between border-b border-[#E2E6EC] bg-[#F8FAFC] px-3">
        <div className="flex min-w-0 items-center gap-1.5">
          <span className="rounded-[3px] bg-[#1D4ED8] px-1.5 py-0.5 font-telemetry text-[10px] font-semibold text-white">
            {node.stepBadge}
          </span>
          <h3 className="truncate text-[12.5px] font-semibold text-[#0F172A]">
            L3/L4 · {node.label}
          </h3>
        </div>
        <button
          type="button"
          onClick={onToggleCollapse}
          title="收起右侧检查器（保留当前选中节点）"
          className="flex h-6 w-6 items-center justify-center rounded-[3px] text-[#64748B] hover:bg-[#E2E6EC]/70 hover:text-[#0F172A] cursor-pointer"
        >
          <PanelRightClose className="h-3.5 w-3.5" />
        </button>
      </div>

      {/* Scrollable Body */}
      <div className="flex-1 space-y-3.5 overflow-y-auto p-3 text-[12px]">
        {/* 1. Selected Run Evidence Card at Top (zero-click immediate visibility) */}
        {!pureSpecMode && selectedRun && nodeEval && nodeEval.state !== 'default' && (
          <div
            className={cn(
              'rounded-[6px] border p-2.5',
              nodeEval.state === 'diverged'
                ? 'border-[#FCA5A5] bg-[#FEF2F2]'
                : nodeEval.state === 'evidenced'
                  ? 'border-[#A7F3D0] bg-[#ECFDF5]/60'
                  : nodeEval.state === 'pending'
                    ? 'border-[#FDE68A] bg-[#FFFBEB]'
                    : 'border-[#E2E6EC] bg-[#F8FAFC]'
            )}
          >
            <div className="flex flex-wrap items-center justify-between gap-1.5">
              <div className="flex items-center gap-1.5">
                <EvalStateBadge state={nodeEval.state} text={nodeEval.badgeText} />
                <NatureBadge nature={nodeEval.nature} compact />
              </div>
              <button
                type="button"
                onClick={onOpenEvidenceDrawer}
                className="text-[11px] font-medium text-[#1D4ED8] hover:underline cursor-pointer"
              >
                展开多源时间轴 →
              </button>
            </div>
            <p className="mt-1.5 leading-5 text-[#0F172A]">{nodeEval.detail}</p>
            {nodeEval.evidenceRefs.length > 0 && (
              <div className="mt-1.5 flex flex-wrap gap-1">
                {nodeEval.evidenceRefs.map((ref) => (
                  <span
                    key={ref}
                    className="rounded-[2px] border border-[#CBD2DC] bg-white px-1.5 py-0.5 font-telemetry text-[10px] text-[#334155]"
                  >
                    {ref}
                  </span>
                ))}
              </div>
            )}
          </div>
        )}

        {/* 2. Linked Review Question(s) */}
        {!pureSpecMode && linkedQuestions.length > 0 && (
          <div className="space-y-2">
            {linkedQuestions.map((q) => {
              const isFocused = activeQuestion?.id === q.id
              return (
                <div
                  key={q.id}
                  className={cn(
                    'rounded-[6px] border p-2.5',
                    isFocused
                      ? 'border-[#D97706] bg-[#FFFBEB]'
                      : 'border-[#FDE68A] bg-[#FFFBEB]/55'
                  )}
                >
                  <div className="flex items-center justify-between gap-1.5">
                    <button
                      type="button"
                      onClick={() => onSelectQuestion(q)}
                      className="inline-flex items-center gap-1 font-telemetry text-[11px] font-semibold text-[#B45309] hover:underline cursor-pointer"
                    >
                      <AlertTriangle className="h-3.5 w-3.5" />
                      <span>审阅问题 {q.id}</span>
                    </button>
                    <NatureBadge nature="spec" compact />
                  </div>
                  <p className="mt-1 font-semibold leading-4.5 text-[#0F172A]">{q.title}</p>

                  <div className="mt-2 space-y-1.5 text-[11.5px] leading-4.5">
                    <div>
                      <span className="font-semibold text-[#92400E]">同形表象：</span>
                      <span className="text-[#334155]">{q.surfaceSymptom}</span>
                    </div>
                    <div>
                      <span className="font-semibold text-[#92400E]">首个分歧点：</span>
                      <span className="text-[#334155]">{q.divergencePoint}</span>
                    </div>
                    <div>
                      <span className="font-semibold text-[#047857]">可区分证据：</span>
                      <ul className="mt-0.5 list-disc space-y-0.5 pl-4 text-[#334155]">
                        {q.distinguishingEvidence.map((item, i) => (
                          <li key={i}>{item}</li>
                        ))}
                      </ul>
                    </div>
                    <div className="rounded-[4px] border border-dashed border-[#F59E0B] bg-white/80 px-2 py-1.5">
                      <span className="font-semibold text-[#B45309]">证据缺口 / 未知：</span>
                      <span className="text-[#475569]">{q.evidenceGap}</span>
                    </div>
                  </div>

                  {/* Quick-load curated sample runs */}
                  {q.sampleRunIds.length > 0 && (
                    <div className="mt-2 flex flex-wrap items-center gap-1.5 border-t border-[#FDE68A] pt-2">
                      <span className="text-[10.5px] font-medium text-[#92400E]">加载对照样本：</span>
                      {q.sampleRunIds.slice(0, 3).map((rid) => (
                        <button
                          key={rid}
                          type="button"
                          onClick={() => onSelectRunById(rid)}
                          className={cn(
                            'inline-flex items-center gap-1 rounded-[3px] border px-1.5 py-0.5 font-telemetry text-[10px] font-medium cursor-pointer transition-colors',
                            selectedRun?.runId === rid
                              ? 'border-[#1D4ED8] bg-[#1D4ED8] text-white'
                              : 'border-[#CBD2DC] bg-white text-[#0F172A] hover:border-[#1D4ED8] hover:text-[#1D4ED8]'
                          )}
                        >
                          <ArrowRightLeft className="h-2.5 w-2.5" />
                          <span>{rid.length > 20 ? `${rid.slice(0, 14)}…` : rid}</span>
                        </button>
                      ))}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}

        {/* 3. L3 Mechanism: Responsibility, IO, State Change */}
        <div className="rounded-[6px] border border-[#E2E6EC] bg-white">
          <div className="flex items-center justify-between border-b border-[#E2E6EC] bg-[#F8FAFC] px-2.5 py-1.5">
            <span className="text-[11.5px] font-semibold text-[#0F172A]">L3 节点职责与边界</span>
            <NatureBadge nature="implementation" compact />
          </div>
          <div className="space-y-2 p-2.5 text-[11.5px] leading-5">
            <p className="text-[#0F172A]">{node.mechanism.responsibility}</p>
            <div className="grid grid-cols-1 gap-1.5 rounded-[4px] bg-[#F8FAFC] p-2">
              <div>
                <span className="font-semibold text-[#475569]">责任模块：</span>
                <span className="font-telemetry text-[#0F172A]">{node.owner}</span>
              </div>
              <div>
                <span className="font-semibold text-[#475569]">关键输入：</span>
                <span className="text-[#334155]">{node.mechanism.inputs.join(' · ')}</span>
              </div>
              <div>
                <span className="font-semibold text-[#475569]">关键输出：</span>
                <span className="text-[#334155]">{node.mechanism.outputs.join(' · ')}</span>
              </div>
              <div>
                <span className="font-semibold text-[#475569]">状态与副作用：</span>
                <span className="text-[#334155]">{node.mechanism.stateChange}</span>
              </div>
              <div>
                <span className="font-semibold text-[#475569]">失败与恢复：</span>
                <span className="text-[#334155]">{node.mechanism.failureBehavior}</span>
              </div>
            </div>

            {node.mechanism.specVsImplNote && (
              <div className="space-y-1 rounded-[4px] border border-[#C7D2FE] bg-[#EEF2FF]/60 p-2">
                <div className="flex items-center gap-1.5">
                  <NatureBadge nature="spec" compact />
                  <span className="text-[#312E81]">{node.mechanism.specVsImplNote.spec}</span>
                </div>
                <div className="flex items-center gap-1.5">
                  <NatureBadge nature="implementation" compact />
                  <span className="text-[#334155]">{node.mechanism.specVsImplNote.impl}</span>
                </div>
                {node.mechanism.specVsImplNote.divergenceWarning && (
                  <p className="mt-1 border-t border-[#C7D2FE] pt-1 font-medium text-[#B91C1C]">
                    差异提示：{node.mechanism.specVsImplNote.divergenceWarning}
                  </p>
                )}
              </div>
            )}

            {/* Shared across other business lines */}
            {node.sharedWithLines && node.sharedWithLines.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5 pt-1">
                <span className="inline-flex items-center gap-1 text-[11px] font-medium text-[#64748B]">
                  <GitFork className="h-3 w-3" />
                  跨线复用：
                </span>
                {node.sharedWithLines.map((lid) => {
                  const target = BUSINESS_LINES.find((l) => l.id === lid)
                  if (!target) return null
                  return (
                    <button
                      key={lid}
                      type="button"
                      onClick={() => onJumpToLine(lid)}
                      className="inline-flex items-center gap-0.5 rounded-[3px] border border-[#BFDBFE] bg-[#EFF6FF] px-1.5 py-0.5 text-[10.5px] font-medium text-[#1D4ED8] hover:bg-[#DBEAFE] cursor-pointer"
                    >
                      <span>{target.shortName}</span>
                      <ArrowRight className="h-2.5 w-2.5" />
                    </button>
                  )
                })}
              </div>
            )}
          </div>
        </div>

        {/* 4. C08 Decision Rules Table */}
        <div className="rounded-[6px] border border-[#E2E6EC] bg-white overflow-hidden">
          <div className="border-b border-[#E2E6EC] bg-[#F8FAFC] px-2.5 py-1.5 text-[11.5px] font-semibold text-[#0F172A]">
            判定规则表（C08 决策表）
          </div>
          <div className="divide-y divide-[#E2E6EC]">
            {node.mechanism.rules.map((r, i) => (
              <div key={i} className="p-2 text-[11.5px] leading-4.5">
                <div className="flex items-start justify-between gap-2">
                  <span className="font-semibold text-[#0F172A]">{r.condition}</span>
                  <span className="shrink-0 rounded-[2px] border border-[#E2E6EC] bg-[#F1F3F6] px-1.5 py-0.5 font-telemetry text-[10px] font-medium text-[#334155]">
                    {r.codeOrStatus}
                  </span>
                </div>
                <p className="mt-0.5 text-[#475569]">{r.action}</p>
                <p className="mt-0.5 text-[11px] text-[#0369A1]">→ {r.nextOutcome}</p>
              </div>
            ))}
          </div>
        </div>

        {/* 5. L4 Static Implementation Anchors */}
        <div className="rounded-[6px] border border-[#E2E6EC] bg-white overflow-hidden">
          <div className="flex items-center justify-between border-b border-[#E2E6EC] bg-[#F8FAFC] px-2.5 py-1.5">
            <span className="inline-flex items-center gap-1 text-[11.5px] font-semibold text-[#0F172A]">
              <Code2 className="h-3.5 w-3.5 text-[#1D4ED8]" />
              <span>L4 实现与配置依据</span>
            </span>
            <span className="font-telemetry text-[10px] text-[#64748B]">
              {node.codeAnchors.length} 处源码定位
            </span>
          </div>
          <div className="divide-y divide-[#E2E6EC]">
            {node.codeAnchors.map((anchor, idx) => (
              <div key={idx} className="space-y-1 p-2.5 text-[11.5px]">
                <div className="flex items-start gap-1.5">
                  <FileCode2 className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[#1D4ED8]" />
                  <div className="min-w-0">
                    <div className="font-telemetry text-[11px] font-semibold text-[#0F172A] break-all">
                      {anchor.symbol}
                    </div>
                    <div className="font-telemetry text-[10.5px] text-[#475569] break-all">
                      {anchor.filePath}:{anchor.lines}
                    </div>
                  </div>
                </div>
                <p className="pl-5 text-[#475569]">{anchor.note}</p>
                {anchor.configKeys && anchor.configKeys.length > 0 && (
                  <div className="flex flex-wrap items-center gap-1 pl-5 pt-0.5">
                    <Settings2 className="h-3 w-3 text-[#64748B]" />
                    {anchor.configKeys.map((ck) => (
                      <span
                        key={ck}
                        className="rounded-[2px] border border-[#E2E6EC] bg-[#F8FAFC] px-1 py-0.5 font-telemetry text-[10px] text-[#334155]"
                      >
                        {ck}
                      </span>
                    ))}
                  </div>
                )}
                {anchor.testFile && (
                  <div className="flex items-start gap-1 pl-5 pt-0.5 font-telemetry text-[10px] text-[#047857] break-all">
                    <TestTube2 className="mt-0.5 h-3 w-3 shrink-0" />
                    <span>验证用例：{anchor.testFile}</span>
                  </div>
                )}
              </div>
            ))}
          </div>
        </div>
      </div>
    </aside>
  )
}
