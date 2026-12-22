import { useEffect, useMemo, useRef, useState } from 'react'
import {
  AlertTriangle,
  ArrowRightLeft,
  ChevronDown,
  ChevronUp,
  GitBranch,
  Maximize2,
  Repeat,
  Sliders,
  ZoomIn,
  ZoomOut,
} from 'lucide-react'
import { cn } from '@/lib/cn'
import { NativeSelect } from '@/components/ui/input'
import { REVIEW_QUESTIONS } from '../spec/messageSendSpec'
import { EvalStateBadge, NatureBadge } from './NatureBadge'
import type {
  BusinessLineSpec,
  EvidenceRun,
  FlowEdgeSpec,
  FlowNodeSpec,
  LineEvaluationResult,
  NodeEvalState,
  StaticSimulationInput,
} from '../types'

interface FlowCanvasProps {
  line: BusinessLineSpec
  selectedNodeId: string
  onSelectNode: (nodeId: string) => void
  selectedRun: EvidenceRun | null
  evaluation: LineEvaluationResult | null
  pureSpecMode: boolean
  simulationEnabled: boolean
  onToggleSimulation: () => void
  simulationInput: StaticSimulationInput
  onChangeSimulationInput: (next: StaticSimulationInput) => void
  onSelectRunById: (runId: string) => void
  onSelectQuestionById: (questionId: string) => void
}

const NODE_HEIGHT = 114

function getNodeCenter(n: FlowNodeSpec) {
  const w = n.width ?? 200
  return {
    cx: n.x + w / 2,
    cy: n.y + NODE_HEIGHT / 2,
    left: n.x,
    right: n.x + w,
    top: n.y,
    bottom: n.y + NODE_HEIGHT,
    w,
    h: NODE_HEIGHT,
  }
}

function buildEdgePath(
  edge: FlowEdgeSpec,
  nodeMap: Map<string, FlowNodeSpec>
): { d: string; labelX: number; labelY: number } | null {
  const srcNode = nodeMap.get(edge.from)
  const dstNode = nodeMap.get(edge.to)
  if (!srcNode || !dstNode) return null

  const a = getNodeCenter(srcNode)
  const b = getNodeCenter(dstNode)

  // Self-loop arc
  if (edge.from === edge.to) {
    if (edge.pathHint === 'curve-top') {
      const x1 = a.cx - 34
      const x2 = a.cx + 34
      const y = a.top
      const peakY = y - 58
      return {
        d: `M ${x1} ${y} C ${x1 - 14} ${peakY}, ${x2 + 14} ${peakY}, ${x2} ${y}`,
        labelX: a.cx,
        labelY: peakY + 6,
      }
    }
    const x1 = a.cx + 34
    const x2 = a.cx - 34
    const y = a.bottom
    const peakY = y + 60
    return {
      d: `M ${x1} ${y} C ${x1 + 16} ${peakY}, ${x2 - 16} ${peakY}, ${x2} ${y}`,
      labelX: a.cx,
      labelY: peakY - 4,
    }
  }

  // Long return loop arc (top or bottom)
  if (edge.kind === 'loop' && edge.pathHint === 'curve-top') {
    const startX = a.cx
    const startY = a.top
    const endX = b.cx
    const endY = b.top
    const ctrlY = Math.min(startY, endY) - 64
    return {
      d: `M ${startX} ${startY} C ${startX} ${ctrlY}, ${endX} ${ctrlY}, ${endX} ${endY}`,
      labelX: (startX + endX) / 2,
      labelY: ctrlY + 12,
    }
  }

  if (edge.kind === 'loop' && edge.pathHint === 'curve-bottom') {
    const startX = a.cx
    const startY = a.bottom
    const endX = b.cx
    const endY = b.bottom
    const ctrlY = Math.max(startY, endY) + 64
    return {
      d: `M ${startX} ${startY} C ${startX} ${ctrlY}, ${endX} ${ctrlY}, ${endX} ${endY}`,
      labelX: (startX + endX) / 2,
      labelY: ctrlY - 12,
    }
  }

  // Left-to-right flow
  if (a.right + 12 <= b.left) {
    const x1 = a.right
    const y1 = a.cy
    const x2 = b.left
    const y2 = b.cy
    const midX = (x1 + x2) / 2
    const sameRow = Math.abs(y1 - y2) < 16
    return {
      d: `M ${x1} ${y1} C ${midX} ${y1}, ${midX} ${y2}, ${x2} ${y2}`,
      labelX: midX,
      // 同行短间距连线把标签放在连线正上方（节点上缘外），彻底消除与左右节点遮挡
      labelY: sameRow ? Math.min(a.top, b.top) - 14 : (y1 + y2) / 2 - 10,
    }
  }

  // Right-to-left flow (e.g. async consumer -> outcome)
  if (b.right + 12 <= a.left) {
    const x1 = a.left
    const y1 = a.cy
    const x2 = b.right
    const y2 = b.cy
    const midX = (x1 + x2) / 2
    return {
      d: `M ${x1} ${y1} C ${midX} ${y1}, ${midX} ${y2}, ${x2} ${y2}`,
      labelX: midX,
      labelY: (y1 + y2) / 2 - 8,
    }
  }

  // Top-to-bottom or Bottom-to-top
  if (a.bottom <= b.top + 8) {
    const x1 = a.cx
    const y1 = a.bottom
    const x2 = b.cx
    const y2 = b.top
    const midY = (y1 + y2) / 2
    return {
      d: `M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}`,
      labelX: (x1 + x2) / 2,
      labelY: midY,
    }
  }

  const x1 = a.cx
  const y1 = a.top
  const x2 = b.cx
  const y2 = b.bottom
  const midY = (y1 + y2) / 2
  return {
    d: `M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}`,
    labelX: (x1 + x2) / 2,
    labelY: midY,
  }
}

function edgeStroke(kind: FlowEdgeSpec['kind'], state?: NodeEvalState): {
  stroke: string
  width: number
  dash?: string
  opacity: number
} {
  if (state === 'evidenced') return { stroke: '#059669', width: 2.4, opacity: 1 }
  if (state === 'diverged') return { stroke: '#DC2626', width: 2.4, dash: '6 3', opacity: 1 }
  if (state === 'pending') return { stroke: '#D97706', width: 2.2, dash: '5 3', opacity: 1 }
  if (state === 'simulated') return { stroke: '#7C3AED', width: 2.4, dash: '6 3', opacity: 1 }
  if (state === 'excluded') return { stroke: '#CBD2DC', width: 1.3, dash: '3 3', opacity: 0.5 }

  switch (kind) {
    case 'reject':
      return { stroke: '#F87171', width: 1.5, dash: '4 3', opacity: 0.9 }
    case 'loop':
      return { stroke: '#D97706', width: 1.7, dash: '5 3', opacity: 0.95 }
    case 'async':
      return { stroke: '#0284C7', width: 1.8, dash: '6 3', opacity: 0.95 }
    case 'branch':
      return { stroke: '#64748B', width: 1.5, opacity: 0.9 }
    default:
      return { stroke: '#94A3B8', width: 1.7, opacity: 0.95 }
  }
}

export function FlowCanvas({
  line,
  selectedNodeId,
  onSelectNode,
  selectedRun,
  evaluation,
  pureSpecMode,
  simulationEnabled,
  onToggleSimulation,
  simulationInput,
  onChangeSimulationInput,
  onSelectRunById,
  onSelectQuestionById,
}: FlowCanvasProps) {
  const scrollHostRef = useRef<HTMLDivElement>(null)
  const [autoFit, setAutoFit] = useState(true)
  const [manualZoom, setManualZoom] = useState(0.85)
  const [fitZoom, setFitZoom] = useState(0.75)
  const [showLineMeta, setShowLineMeta] = useState(false)
  const [selectedLoopEdge, setSelectedLoopEdge] = useState<FlowEdgeSpec | null>(null)

  useEffect(() => {
    const el = scrollHostRef.current
    if (!el) return
    const recompute = () => {
      const availW = Math.max(320, el.clientWidth - 20)
      const availH = Math.max(220, el.clientHeight - 20)
      const byW = availW / line.canvasWidth
      const byH = availH / line.canvasHeight
      const computed = Math.min(1, Math.max(0.52, Math.min(byW, byH * 1.18)))
      setFitZoom(Number(computed.toFixed(2)))
    }
    recompute()
    const ro = new ResizeObserver(recompute)
    ro.observe(el)
    return () => ro.disconnect()
  }, [line.canvasWidth, line.canvasHeight])

  const zoom = autoFit ? fitZoom : manualZoom

  const nodeMap = useMemo(
    () => new Map(line.nodes.map((n) => [n.id, n])),
    [line.nodes]
  )

  const questionsByNode = useMemo(() => {
    const m = new Map<string, string[]>()
    for (const q of REVIEW_QUESTIONS) {
      if (q.lineId === line.id) {
        const list = m.get(q.nodeId) ?? []
        list.push(q.id)
        m.set(q.nodeId, list)
      }
    }
    return m
  }, [line.id])

  // Contrast pairs relevant to the selected run (for 1-click side-by-side switch)
  const contrastShortcut = useMemo(() => {
    if (!selectedRun) return null
    for (const q of REVIEW_QUESTIONS) {
      for (const pair of q.contrastPairs ?? []) {
        if (pair.leftRunId === selectedRun.runId) {
          return { targetRunId: pair.rightRunId, label: pair.rightLabel, reason: pair.whyCompare }
        }
        if (pair.rightRunId === selectedRun.runId) {
          return { targetRunId: pair.leftRunId, label: pair.leftLabel, reason: pair.whyCompare }
        }
      }
    }
    return null
  }, [selectedRun])

  return (
    <section className="flex min-w-0 flex-1 flex-col bg-[#F6F7F9] overflow-hidden">
      {/* Compact 1-Row Line Header + Optional Expandable Meta */}
      <div className="shrink-0 border-b border-[#E2E6EC] bg-white px-3 py-1.5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-2">
            <h2 className="truncate text-[13px] font-semibold text-[#0F172A]">
              L2 流程 · {line.name}
            </h2>
            <button
              type="button"
              onClick={() => setShowLineMeta((v) => !v)}
              title={line.summary}
              className="inline-flex shrink-0 items-center gap-0.5 rounded-[3px] border border-[#E2E6EC] bg-[#F8FAFC] px-1.5 py-0.5 text-[11px] font-medium text-[#1D4ED8] hover:border-[#BFDBFE] hover:bg-[#EFF6FF] cursor-pointer"
            >
              <span>入口与闭环</span>
              {showLineMeta ? (
                <ChevronUp className="h-3 w-3" />
              ) : (
                <ChevronDown className="h-3 w-3" />
              )}
            </button>
          </div>

          {/* Right Controls: Static What-If Toggle + Auto-Fit Zoom */}
          <div className="flex shrink-0 items-center gap-1.5">
            {!selectedRun && (
              <button
                type="button"
                onClick={onToggleSimulation}
                className={cn(
                  'inline-flex h-6 items-center gap-1 rounded-[4px] border px-2 text-[11px] font-medium transition-colors cursor-pointer',
                  simulationEnabled
                    ? 'border-[#7C3AED] bg-[#F5F3FF] text-[#6D28D9]'
                    : 'border-[#CBD2DC] bg-white text-[#475569] hover:bg-[#F1F3F6]'
                )}
              >
                <Sliders className="h-3 w-3" />
                <span>{simulationEnabled ? '关闭推演' : '分支推演'}</span>
              </button>
            )}

            <div className="inline-flex items-center rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9]">
              <button
                type="button"
                onClick={() => {
                  setAutoFit(false)
                  setManualZoom(Math.max(0.5, +(zoom - 0.1).toFixed(2)))
                }}
                title="缩小画布"
                className="flex h-6 w-6 items-center justify-center text-[#475569] hover:bg-[#E2E6EC]/70 cursor-pointer"
              >
                <ZoomOut className="h-3 w-3" />
              </button>
              <span className="px-1.5 font-telemetry text-[10.5px] text-[#475569]">
                {autoFit ? `适配 ${Math.round(zoom * 100)}%` : `${Math.round(zoom * 100)}%`}
              </span>
              <button
                type="button"
                onClick={() => {
                  setAutoFit(false)
                  setManualZoom(Math.min(1.2, +(zoom + 0.1).toFixed(2)))
                }}
                title="放大画布"
                className="flex h-6 w-6 items-center justify-center text-[#475569] hover:bg-[#E2E6EC]/70 cursor-pointer"
              >
                <ZoomIn className="h-3 w-3" />
              </button>
              <button
                type="button"
                onClick={() => setAutoFit(true)}
                title="自动适配全图到当前视口"
                className={cn(
                  'flex h-6 w-6 items-center justify-center border-l border-[#E2E6EC] cursor-pointer',
                  autoFit
                    ? 'bg-[#EFF6FF] text-[#1D4ED8]'
                    : 'text-[#475569] hover:bg-[#E2E6EC]/70'
                )}
              >
                <Maximize2 className="h-3 w-3" />
              </button>
            </div>
          </div>
        </div>

        {/* Collapsible Business Closure & Shared Objects Strip */}
        {showLineMeta && (
          <div className="mt-1.5 grid grid-cols-1 gap-1.5 rounded-[4px] border border-[#E2E6EC] bg-[#F8FAFC] p-2 text-[11px] md:grid-cols-2">
            <div className="md:col-span-2 text-[#334155]">{line.summary}</div>
            <div>
              <span className="font-semibold text-[#0F172A]">全部入口：</span>
              <span className="text-[#475569]">{line.entrypoints.join('；')}</span>
            </div>
            <div>
              <span className="font-semibold text-[#0F172A]">触发条件：</span>
              <span className="text-[#475569]">{line.triggers}</span>
            </div>
            <div>
              <span className="font-semibold text-[#0F172A]">持久影响点：</span>
              <span className="text-[#475569]">{line.persistencePoint}</span>
            </div>
            <div>
              <span className="font-semibold text-[#0F172A]">完成判定与反馈：</span>
              <span className="text-[#475569]">
                {line.completionCriteria} → {line.feedbackTarget}
              </span>
            </div>
            <div className="md:col-span-2 flex flex-wrap items-center gap-1 pt-0.5">
              <span className="font-semibold text-[#0F172A]">共享对象：</span>
              {line.sharedObjects.map((obj) => (
                <span
                  key={obj}
                  className="rounded-[3px] border border-[#E2E6EC] bg-white px-1.5 py-0.5 font-telemetry text-[10px] text-[#334155]"
                >
                  {obj}
                </span>
              ))}
            </div>
          </div>
        )}

        {/* Static What-If Branch Simulator Controls (pure read-only static rule evaluation) */}
        {!selectedRun && simulationEnabled && (
          <div className="mt-2 flex flex-wrap items-center gap-2 rounded-[4px] border border-[#DDD6FE] bg-[#F5F3FF] px-2.5 py-2">
            <span className="inline-flex items-center gap-1 rounded-[3px] bg-[#6D28D9] px-1.5 py-0.5 text-[10.5px] font-semibold text-white">
              <GitBranch className="h-3 w-3" />
              静态推演（非实测）
            </span>
            <NativeSelect
              aria-label="推演渠道"
              value={simulationInput.channel}
              onChange={(e) =>
                onChangeSimulationInput({
                  ...simulationInput,
                  channel: e.target.value as StaticSimulationInput['channel'],
                })
              }
              className="h-6 text-[11.5px]"
            >
              <option value="SMS">渠道：SMS 短信</option>
              <option value="EMAIL">渠道：EMAIL 邮件</option>
            </NativeSelect>
            <NativeSelect
              aria-label="推演优先级"
              value={String(simulationInput.priority)}
              onChange={(e) =>
                onChangeSimulationInput({
                  ...simulationInput,
                  priority: Number(e.target.value) as 1 | 2,
                })
              }
              className="h-6 text-[11.5px]"
            >
              <option value="1">优先级：P1 高优（验证码）</option>
              <option value="2">优先级：P2 低优（营销）</option>
            </NativeSelect>
            <NativeSelect
              aria-label="落库模式"
              value={simulationInput.logBusMode}
              onChange={(e) =>
                onChangeSimulationInput({
                  ...simulationInput,
                  logBusMode: e.target.value as StaticSimulationInput['logBusMode'],
                })
              }
              className="h-6 text-[11.5px]"
            >
              <option value="V5_LOG_BUS">V5 日志总线攒批（默认）</option>
              <option value="V4_SYNC_DB">V4 事务同步直写</option>
            </NativeSelect>
            <NativeSelect
              aria-label="条件假设"
              value={simulationInput.scenario}
              onChange={(e) =>
                onChangeSimulationInput({
                  ...simulationInput,
                  scenario: e.target.value as StaticSimulationInput['scenario'],
                })
              }
              className="h-6 text-[11.5px]"
            >
              <option value="normal">条件：正常触达</option>
              <option value="duplicate_biz_id">条件：同 bizId 并发重放 (4005)</option>
              <option value="sensitive_or_billing">条件：敏感词/超计费 (4007/4010)</option>
              <option value="blacklist_hit">条件：接收人在黑名单中</option>
              <option value="vendor_a_500">条件：VENDOR_A 返回 HTTP 500</option>
              <option value="vendor_a_open">条件：vendorA 熔断器 OPEN</option>
              <option value="vendor_a_timeout_5003">条件：VENDOR_A 读超时 (5003)</option>
              <option value="callback_lost">条件：供应商回执丢失</option>
              <option value="expired_4012">条件：积压超过 TTL (4012)</option>
            </NativeSelect>
            {evaluation && (
              <span className="text-[11.5px] font-medium text-[#5B21B6]">
                {evaluation.verdictSummary}
              </span>
            )}
          </div>
        )}

        {/* Active Run Verdict & Contrast Quick-Jump Strip (compact 1-row) */}
        {!pureSpecMode && selectedRun && evaluation && (
          <div
            title={evaluation.verdictSummary}
            className={cn(
              'mt-1.5 flex items-center justify-between gap-2 rounded-[4px] border px-2 py-1 text-[11.5px]',
              selectedRun.category === 'divergence'
                ? 'border-[#FCA5A5] bg-[#FEF2F2] text-[#991B1B]'
                : selectedRun.category === 'anomaly'
                  ? 'border-[#FDE68A] bg-[#FFFBEB] text-[#92400E]'
                  : 'border-[#BFDBFE] bg-[#EFF6FF] text-[#1E3A8A]'
            )}
          >
            <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-hidden">
              <NatureBadge nature={evaluation.verdictNature} compact />
              <span className="shrink-0 font-telemetry text-[11px] font-semibold">
                {selectedRun.messageId ? `${selectedRun.messageId.slice(0, 16)}…` : selectedRun.bizId}
              </span>
              <span className="truncate text-[11.5px]">{evaluation.verdictSummary}</span>
            </div>

            {contrastShortcut && (
              <button
                type="button"
                onClick={() => onSelectRunById(contrastShortcut.targetRunId)}
                title={contrastShortcut.reason}
                className="inline-flex shrink-0 items-center gap-1 rounded-[3px] border border-[#CBD2DC] bg-white px-2 py-0.5 text-[10.5px] font-medium text-[#0F172A] hover:border-[#1D4ED8] hover:text-[#1D4ED8] cursor-pointer"
              >
                <ArrowRightLeft className="h-3 w-3" />
                <span>切换对照：{contrastShortcut.label}</span>
              </button>
            )}
          </div>
        )}
      </div>

      {/* Main Scrollable Interactive Flow Graph */}
      <div ref={scrollHostRef} className="relative flex-1 overflow-auto p-2.5">
        <div
          className="relative mx-auto rounded-[6px] border border-[#E2E6EC] bg-white"
          style={{
            width: Math.round(line.canvasWidth * zoom),
            height: Math.round(line.canvasHeight * zoom),
            minWidth: Math.round(line.canvasWidth * zoom),
          }}
        >
          {/* Scaled Inner Coordinate Plane */}
          <div
            className="relative origin-top-left"
            style={{
              width: line.canvasWidth,
              height: line.canvasHeight,
              transform: `scale(${zoom})`,
            }}
          >
            {/* Subtle dot-grid background for engineering precision */}
            <div
              className="pointer-events-none absolute inset-0 opacity-40"
              style={{
                backgroundImage:
                  'radial-gradient(#CBD2DC 1px, transparent 1px)',
                backgroundSize: '20px 20px',
              }}
            />

            {/* SVG Edges Layer */}
            <svg
              width={line.canvasWidth}
              height={line.canvasHeight}
              className="absolute inset-0 overflow-visible"
            >
              <defs>
                {[
                  { id: 'arr-default', fill: '#94A3B8' },
                  { id: 'arr-evidenced', fill: '#059669' },
                  { id: 'arr-diverged', fill: '#DC2626' },
                  { id: 'arr-pending', fill: '#D97706' },
                  { id: 'arr-simulated', fill: '#7C3AED' },
                  { id: 'arr-async', fill: '#0284C7' },
                  { id: 'arr-reject', fill: '#F87171' },
                  { id: 'arr-excluded', fill: '#CBD2DC' },
                ].map((m) => (
                  <marker
                    key={m.id}
                    id={m.id}
                    markerWidth="8"
                    markerHeight="8"
                    refX="7"
                    refY="3.5"
                    orient="auto"
                  >
                    <path d="M 0 0.5 L 7 3.5 L 0 6.5 z" fill={m.fill} />
                  </marker>
                ))}
              </defs>

              {line.edges.map((edge) => {
                const geom = buildEdgePath(edge, nodeMap)
                if (!geom) return null
                const edgeEval = evaluation?.edgeStates[edge.id]
                const style = edgeStroke(edge.kind, edgeEval?.state)
                const markerId =
                  edgeEval?.state === 'evidenced'
                    ? 'arr-evidenced'
                    : edgeEval?.state === 'diverged'
                      ? 'arr-diverged'
                      : edgeEval?.state === 'pending'
                        ? 'arr-pending'
                        : edgeEval?.state === 'simulated'
                          ? 'arr-simulated'
                          : edgeEval?.state === 'excluded'
                            ? 'arr-excluded'
                            : edge.kind === 'reject'
                              ? 'arr-reject'
                              : edge.kind === 'async'
                                ? 'arr-async'
                                : edge.kind === 'loop'
                                  ? 'arr-pending'
                                  : 'arr-default'

                return (
                  <g key={edge.id} opacity={style.opacity}>
                    <path
                      d={geom.d}
                      fill="none"
                      stroke={style.stroke}
                      strokeWidth={style.width}
                      strokeDasharray={style.dash}
                      markerEnd={`url(#${markerId})`}
                      className={
                        edgeEval?.state === 'evidenced' || edgeEval?.state === 'simulated'
                          ? 'animate-route-flow'
                          : undefined
                      }
                    />
                  </g>
                )
              })}
            </svg>

            {/* Edge Labels Layer (HTML pills for sharp readability + clickable Loop badges) */}
            {line.edges.map((edge) => {
              const geom = buildEdgePath(edge, nodeMap)
              if (!geom) return null
              const edgeEval = evaluation?.edgeStates[edge.id]
              const isExcluded = edgeEval?.state === 'excluded'
              const isLoop = Boolean(edge.loopMeta)

              return (
                <div
                  key={`lbl-${edge.id}`}
                  style={{
                    left: geom.labelX,
                    top: geom.labelY,
                    transform: 'translate(-50%, -50%)',
                  }}
                  className={cn(
                    'absolute z-30 max-w-[230px]',
                    isLoop ? 'pointer-events-auto' : 'pointer-events-none',
                    isExcluded && 'opacity-45'
                  )}
                >
                  {isLoop ? (
                    <button
                      type="button"
                      onClick={() =>
                        setSelectedLoopEdge((prev) =>
                          prev?.id === edge.id ? null : edge
                        )
                      }
                      className={cn(
                        'inline-flex items-center gap-1 rounded-[3px] border px-1.5 py-0.5 text-[10.5px] font-medium shadow-2xs cursor-pointer transition-colors',
                        selectedLoopEdge?.id === edge.id
                          ? 'border-[#D97706] bg-[#FEF3C7] text-[#92400E]'
                          : 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309] hover:bg-[#FEF3C7]'
                      )}
                    >
                      <Repeat className="h-3 w-3 shrink-0" />
                      <span className="truncate">{edge.label}</span>
                    </button>
                  ) : (
                    <span
                      className={cn(
                        'inline-block rounded-[3px] border px-1.5 py-0.5 text-[10px] font-medium leading-3.5 whitespace-nowrap',
                        edgeEval?.state === 'evidenced'
                          ? 'border-[#A7F3D0] bg-[#ECFDF5] text-[#047857]'
                          : edgeEval?.state === 'diverged'
                            ? 'border-[#FCA5A5] bg-[#FEF2F2] text-[#B91C1C]'
                            : edgeEval?.state === 'simulated'
                              ? 'border-[#C4B5FD] bg-[#F5F3FF] text-[#6D28D9]'
                              : edge.kind === 'reject'
                                ? 'border-[#FECACA] bg-[#FEF2F2]/95 text-[#991B1B]'
                                : edge.kind === 'async'
                                  ? 'border-[#BAE6FD] bg-[#F0F9FF]/95 text-[#0369A1]'
                                  : 'border-[#E2E6EC] bg-white/95 text-[#475569]'
                      )}
                    >
                      {edge.label}
                    </span>
                  )}
                </div>
              )
            })}

            {/* Interactive Flow Nodes */}
            {line.nodes.map((node) => {
              const isSelected = node.id === selectedNodeId
              const nodeEval = evaluation?.nodeStates[node.id]
              const evalState: NodeEvalState = nodeEval?.state ?? 'default'
              const nodeQIds = pureSpecMode ? [] : questionsByNode.get(node.id) ?? []

              return (
                <button
                  key={node.id}
                  type="button"
                  onClick={() => onSelectNode(node.id)}
                  style={{
                    left: node.x,
                    top: node.y,
                    width: node.width ?? 200,
                    height: NODE_HEIGHT,
                  }}
                  className={cn(
                    'group absolute z-20 flex flex-col justify-between rounded-[6px] border p-2.5 text-left transition-all cursor-pointer focus:outline-none focus:ring-2 focus:ring-[#1D4ED8]/50',
                    isSelected
                      ? 'border-[#1D4ED8] ring-2 ring-[#1D4ED8]/25 bg-white shadow-sm'
                      : evalState === 'evidenced'
                        ? 'border-[#059669] bg-[#ECFDF5]/45 hover:bg-[#ECFDF5]/70'
                        : evalState === 'diverged'
                          ? 'border-[#DC2626] bg-[#FEF2F2]/75 hover:bg-[#FEF2F2]'
                          : evalState === 'pending'
                            ? 'border-[#D97706] bg-[#FFFBEB]/75 hover:bg-[#FFFBEB]'
                            : evalState === 'simulated'
                              ? 'border-[#7C3AED] bg-[#F5F3FF]/70 hover:bg-[#F5F3FF]'
                              : evalState === 'excluded'
                                ? 'border-[#E2E6EC] bg-[#F8FAFC] opacity-55 hover:opacity-90'
                                : evalState === 'unobserved'
                                  ? 'border-dashed border-[#CBD2DC] bg-[#F8FAFC] hover:border-[#94A3B8]'
                                  : 'border-[#CBD2DC] bg-white hover:border-[#1D4ED8]/60'
                  )}
                >
                  {/* Top row: step badge + review question chip */}
                  <div className="flex items-center justify-between gap-1">
                    <span
                      className={cn(
                        'rounded-[3px] px-1.5 py-0.5 font-telemetry text-[10px] font-semibold',
                        node.kind === 'entry'
                          ? 'bg-[#EFF6FF] text-[#1D4ED8]'
                          : node.kind === 'terminal'
                            ? 'bg-[#ECFDF5] text-[#047857]'
                            : node.kind === 'external'
                              ? 'bg-[#FFFBEB] text-[#B45309]'
                              : node.kind === 'async_boundary'
                                ? 'bg-[#F0F9FF] text-[#0369A1]'
                                : 'bg-[#F1F3F6] text-[#475569]'
                      )}
                    >
                      {node.stepBadge}
                    </span>

                    {nodeQIds.length > 0 && (
                      <span
                        role="button"
                        tabIndex={0}
                        onClick={(e) => {
                          e.stopPropagation()
                          onSelectQuestionById(nodeQIds[0])
                        }}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter' || e.key === ' ') {
                            e.preventDefault()
                            e.stopPropagation()
                            onSelectQuestionById(nodeQIds[0])
                          }
                        }}
                        title={`关联审阅问题：${nodeQIds.join(', ')}`}
                        className="inline-flex items-center gap-0.5 rounded-[3px] border border-[#FDE68A] bg-[#FFFBEB] px-1 py-0.5 font-telemetry text-[10px] font-semibold text-[#B45309] hover:bg-[#FEF3C7]"
                      >
                        <AlertTriangle className="h-2.5 w-2.5" />
                        <span>{nodeQIds.join('/')}</span>
                      </span>
                    )}
                  </div>

                  {/* Middle: Title + subtitle */}
                  <div className="min-w-0">
                    <div className="truncate text-[12.5px] font-semibold leading-4 text-[#0F172A]">
                      {node.label}
                    </div>
                    <div className="mt-0.5 truncate font-telemetry text-[10.5px] leading-3.5 text-[#64748B]">
                      {node.subtitle}
                    </div>
                  </div>

                  {/* Bottom: Eval badge (when run/sim active) OR Side-effect tags (static mode) */}
                  <div className="flex items-center justify-between gap-1 overflow-hidden">
                    {nodeEval && evalState !== 'default' ? (
                      <EvalStateBadge
                        state={evalState}
                        text={nodeEval.badgeText}
                        className="max-w-full"
                      />
                    ) : (
                      <div className="flex flex-wrap items-center gap-1 overflow-hidden">
                        {node.sideEffects.slice(0, 2).map((se) => (
                          <span
                            key={se}
                            className="rounded-[2px] border border-[#E2E6EC] bg-[#F8FAFC] px-1 py-0 text-[9.5px] leading-4 text-[#475569]"
                          >
                            {se}
                          </span>
                        ))}
                      </div>
                    )}
                  </div>
                </button>
              )
            })}
          </div>
        </div>

        {/* Clickable Loop Details Popover Card (when a loop badge is clicked) */}
        {selectedLoopEdge?.loopMeta && (
          <div className="mx-auto mt-3 max-w-[780px] rounded-[6px] border border-[#FDE68A] bg-[#FFFBEB] p-3 text-[12px]">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-1.5 font-semibold text-[#92400E]">
                <Repeat className="h-4 w-4 text-[#D97706]" />
                <span>循环机制详情：{selectedLoopEdge.label}</span>
                <span className="rounded-[2px] bg-white px-1.5 py-0.5 font-telemetry text-[10px] text-[#B45309]">
                  {selectedLoopEdge.loopMeta.loopType === 'iteration'
                    ? '正常迭代'
                    : selectedLoopEdge.loopMeta.loopType === 'retry'
                      ? '失败重投循环'
                      : '后台定时扫尾循环'}
                </span>
              </div>
              <button
                type="button"
                onClick={() => setSelectedLoopEdge(null)}
                className="text-[11px] font-medium text-[#B45309] hover:underline cursor-pointer"
              >
                收起
              </button>
            </div>
            <div className="mt-2 grid grid-cols-1 gap-1.5 text-[#78350F] sm:grid-cols-2">
              <div>
                <span className="font-semibold">每轮对象：</span>
                {selectedLoopEdge.loopMeta.unit}
              </div>
              <div>
                <span className="font-semibold">变化状态：</span>
                {selectedLoopEdge.loopMeta.stateDelta}
              </div>
              <div>
                <span className="font-semibold">继续条件：</span>
                {selectedLoopEdge.loopMeta.continueCondition}
              </div>
              <div>
                <span className="font-semibold">返回点：</span>
                {selectedLoopEdge.loopMeta.returnTarget}
              </div>
              <div className="sm:col-span-2">
                <span className="font-semibold">退出条件：</span>
                {selectedLoopEdge.loopMeta.exitCondition}
              </div>
            </div>
          </div>
        )}
      </div>

      {/* Compact 1-Line Legend Footer Bar */}
      <div className="flex shrink-0 items-center justify-between gap-2 border-t border-[#E2E6EC] bg-white px-3 py-1 text-[10.5px] text-[#64748B] overflow-x-auto whitespace-nowrap">
        <div className="flex items-center gap-2.5">
          <span className="inline-flex items-center gap-1">
            <span className="h-2 w-2 rounded-[2px] border border-[#059669] bg-[#ECFDF5]" />
            <span>✓ 实测证实</span>
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="h-2 w-2 rounded-[2px] border border-[#DC2626] bg-[#FEF2F2]" />
            <span>! 跨源分歧</span>
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="h-2 w-2 rounded-[2px] border border-[#D97706] bg-[#FFFBEB]" />
            <span>◷ 待收敛/循环</span>
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="h-2 w-2 rounded-[2px] border border-dashed border-[#94A3B8] bg-[#F8FAFC]" />
            <span>? 未观测</span>
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="h-2 w-2 rounded-[2px] border border-[#CBD2DC] bg-[#F1F3F6] opacity-55" />
            <span>✕ 排除</span>
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="h-2 w-2 rounded-[2px] border border-[#7C3AED] bg-[#F5F3FF]" />
            <span>▷ 推演</span>
          </span>
        </div>
        <span className="hidden text-[#94A3B8] xl:inline">点击节点看 L3/L4 · 点击橙色循环标看退出条件</span>
      </div>
    </section>
  )
}
