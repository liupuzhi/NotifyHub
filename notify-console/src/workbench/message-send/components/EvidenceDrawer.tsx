import { useState } from 'react'
import {
  AlertTriangle,
  ChevronDown,
  ChevronUp,
  Clock,
  Crosshair,
  Database,
  HelpCircle,
  Maximize2,
  Minimize2,
  Table2,
} from 'lucide-react'
import { cn } from '@/lib/cn'
import { NatureBadge } from './NatureBadge'
import type {
  BusinessLineId,
  EvidenceRun,
  LineEvaluationResult,
  SnapshotPayload,
  TimelineEventItem,
} from '../types'

interface EvidenceDrawerProps {
  open: boolean
  onToggleOpen: () => void
  snapshot: SnapshotPayload
  selectedRun: EvidenceRun | null
  evaluation: LineEvaluationResult | null
  timeline: TimelineEventItem[]
  onSelectRunById: (runId: string) => void
  onJumpToNode: (lineId: BusinessLineId, nodeId: string, originLabel: string) => void
}

function formatStatusLabel(status: number): string {
  switch (status) {
    case 10:
      return '10 已受理'
    case 15:
      return '15 发送中'
    case 20:
      return '20 通道受理'
    case 30:
      return '30 已送达'
    case 40:
      return '40 终态失败'
    case 45:
      return '45 结果未知'
    default:
      return String(status)
  }
}

export function EvidenceDrawer({
  open,
  onToggleOpen,
  snapshot,
  selectedRun,
  evaluation,
  timeline,
  onSelectRunById,
  onJumpToNode,
}: EvidenceDrawerProps) {
  const [activeTab, setActiveTab] = useState<'run' | 'matrix'>('run')
  const [tall, setTall] = useState(false)

  // If no run selected and user opens drawer, default display to matrix unless they chose run
  const effectiveTab = !selectedRun && activeTab === 'run' ? 'matrix' : activeTab

  return (
    <section
      className={cn(
        'flex shrink-0 flex-col border-t border-[#CBD2DC] bg-white transition-[height] duration-150',
        !open ? 'h-9' : tall ? 'h-[410px]' : 'h-[224px]'
      )}
    >
      {/* Slim Drawer Header Bar */}
      <div className="flex h-9 shrink-0 items-center justify-between border-b border-[#E2E6EC] bg-[#F8FAFC] px-3.5">
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={onToggleOpen}
            className="inline-flex items-center gap-1.5 text-[12px] font-semibold text-[#0F172A] hover:text-[#1D4ED8] cursor-pointer"
          >
            {open ? <ChevronDown className="h-4 w-4" /> : <ChevronUp className="h-4 w-4" />}
            <span>L4 实测证据与全库分布对照</span>
          </button>

          <div className="inline-flex rounded-[4px] border border-[#CBD2DC] bg-white p-0.5 text-[11px]">
            <button
              type="button"
              onClick={() => {
                setActiveTab('run')
                if (!open) onToggleOpen()
              }}
              className={cn(
                'inline-flex items-center gap-1 rounded-[3px] px-2 py-0.5 font-medium cursor-pointer',
                effectiveTab === 'run'
                  ? 'bg-[#1D4ED8] text-white'
                  : 'text-[#475569] hover:text-[#0F172A]'
              )}
            >
              <Clock className="h-3 w-3" />
              <span>
                本次多源对照与时间轴 ({selectedRun ? timeline.length : 0})
              </span>
            </button>
            <button
              type="button"
              onClick={() => {
                setActiveTab('matrix')
                if (!open) onToggleOpen()
              }}
              className={cn(
                'inline-flex items-center gap-1 rounded-[3px] px-2 py-0.5 font-medium cursor-pointer',
                effectiveTab === 'matrix'
                  ? 'bg-[#1D4ED8] text-white'
                  : 'text-[#475569] hover:text-[#0F172A]'
              )}
            >
              <Table2 className="h-3 w-3" />
              <span>
                全库分布矩阵 ({snapshot.globalStats.totalMsgRecords.toLocaleString()} 条) & 实测样本库 ({snapshot.runs.length})
              </span>
            </button>
          </div>
        </div>

        <div className="flex items-center gap-2 text-[11px] text-[#64748B]">
          {selectedRun && (
            <span className="hidden font-telemetry md:inline">
              当前：{selectedRun.messageId ?? selectedRun.bizId}
            </span>
          )}
          {open && (
            <button
              type="button"
              onClick={() => setTall((t) => !t)}
              title={tall ? '恢复默认高度' : '放大证据区'}
              className="flex h-6 w-6 items-center justify-center rounded-[3px] text-[#64748B] hover:bg-[#E2E6EC] hover:text-[#0F172A] cursor-pointer"
            >
              {tall ? <Minimize2 className="h-3.5 w-3.5" /> : <Maximize2 className="h-3.5 w-3.5" />}
            </button>
          )}
        </div>
      </div>

      {/* Drawer Content */}
      {open && (
        <div className="min-h-0 flex-1 overflow-auto p-3 text-[12px]">
          {effectiveTab === 'run' ? (
            selectedRun ? (
              <div className="grid grid-cols-1 gap-3 lg:grid-cols-12">
                {/* Left: 3-Source Side-by-Side Alignment (C04) */}
                <div className="space-y-2 lg:col-span-5">
                  <div className="flex items-center justify-between">
                    <span className="text-[11.5px] font-semibold text-[#0F172A]">
                      三源实测字段对齐（C04 同屏核对）
                    </span>
                    <span className="font-telemetry text-[10.5px] text-[#64748B]">
                      来源：{selectedRun.dataOrigin}
                    </span>
                  </div>

                  {/* Source 1: notify_hub.msg_record */}
                  <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F8FAFC] p-2">
                    <div className="flex items-center justify-between">
                      <span className="inline-flex items-center gap-1 font-telemetry text-[11px] font-semibold text-[#0F172A]">
                        <Database className="h-3 w-3 text-[#1D4ED8]" />
                        notify_hub.msg_record
                      </span>
                      <NatureBadge nature="outcome" compact />
                    </div>
                    {selectedRun.msgRecord ? (
                      <div className="mt-1.5 grid grid-cols-2 gap-x-3 gap-y-1 font-telemetry text-[11px]">
                        <div>
                          <span className="text-[#64748B]">status: </span>
                          <span className="font-semibold text-[#0F172A]">
                            {formatStatusLabel(selectedRun.msgRecord.status)}
                          </span>
                        </div>
                        <div>
                          <span className="text-[#64748B]">vendor: </span>
                          <span className="font-semibold text-[#0F172A]">
                            {selectedRun.msgRecord.vendorCode ?? 'NULL'}
                          </span>
                        </div>
                        <div>
                          <span className="text-[#64748B]">channel/P: </span>
                          <span>
                            {selectedRun.msgRecord.channelType ?? '—'} / P
                            {selectedRun.msgRecord.priority ?? '—'}
                          </span>
                        </div>
                        <div>
                          <span className="text-[#64748B]">errorCode: </span>
                          <span
                            className={cn(
                              selectedRun.msgRecord.errorCode && 'font-semibold text-[#DC2626]'
                            )}
                          >
                            {selectedRun.msgRecord.errorCode ?? 'NULL'}
                          </span>
                        </div>
                        <div className="col-span-2 truncate">
                          <span className="text-[#64748B]">vendorMsgId: </span>
                          <span>{selectedRun.msgRecord.vendorMsgId ?? 'NULL'}</span>
                        </div>
                        <div>
                          <span className="text-[#64748B]">requeue/query: </span>
                          <span>
                            {selectedRun.msgRecord.requeueCount} / {selectedRun.msgRecord.queryCount}
                          </span>
                        </div>
                        <div>
                          <span className="text-[#64748B]">receiver: </span>
                          <span>{selectedRun.msgRecord.receiverMasked}</span>
                        </div>
                        {selectedRun.msgRecord.failReason && (
                          <div className="col-span-2 text-[#B91C1C]">
                            <span className="text-[#64748B]">failReason: </span>
                            {selectedRun.msgRecord.failReason}
                          </div>
                        )}
                      </div>
                    ) : (
                      <p className="mt-1 text-[11px] text-[#64748B]">
                        查无记录（0 行）：前置责任链拦截零落库。
                      </p>
                    )}
                  </div>

                  {/* Source 2: mock_vendor.vendor_idempotency */}
                  <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F8FAFC] p-2">
                    <div className="flex items-center justify-between">
                      <span className="inline-flex items-center gap-1 font-telemetry text-[11px] font-semibold text-[#0F172A]">
                        <Database className="h-3 w-3 text-[#059669]" />
                        mock_vendor.vendor_idempotency
                      </span>
                      <NatureBadge
                        nature={
                          selectedRun.missingSources?.some((s) => s.includes('vendor_idempotency'))
                            ? 'unknown'
                            : 'outcome'
                        }
                        compact
                      />
                    </div>
                    {selectedRun.missingSources?.some((s) => s.includes('vendor_idempotency')) ? (
                      <p className="mt-1 text-[11px] text-[#B45309]">
                        未采集：当前为在线管理端只读接口，无法直接访问供应商独立库；需切换「本地实测快照」查看跨库真相。
                      </p>
                    ) : selectedRun.vendorRecords.length > 0 ? (
                      <div className="mt-1.5 space-y-1">
                        {selectedRun.vendorRecords.map((v) => (
                          <div
                            key={`${v.vendorCode}-${v.messageId}`}
                            className="grid grid-cols-2 gap-x-3 gap-y-0.5 rounded-[3px] border border-[#E2E6EC] bg-white px-2 py-1 font-telemetry text-[11px]"
                          >
                            <div>
                              <span className="text-[#64748B]">vendor: </span>
                              <span className="font-semibold text-[#0F172A]">{v.vendorCode}</span>
                            </div>
                            <div>
                              <span className="text-[#64748B]">delivery: </span>
                              <span
                                className={cn(
                                  'font-semibold',
                                  v.deliveryStatus === 1
                                    ? 'text-[#059669]'
                                    : v.deliveryStatus === 2
                                      ? 'text-[#DC2626]'
                                      : 'text-[#D97706]'
                                )}
                              >
                                {v.deliveryStatus === 1
                                  ? '1 DELIVERED'
                                  : v.deliveryStatus === 2
                                    ? '2 FAILED'
                                    : '0 PENDING'}
                              </span>
                            </div>
                            <div className="col-span-2 truncate">
                              <span className="text-[#64748B]">vendorMsgId: </span>
                              <span>{v.vendorMsgId ?? 'NULL'}</span>
                            </div>
                          </div>
                        ))}
                      </div>
                    ) : (
                      <p className="mt-1 text-[11px] text-[#475569]">
                        明确为空（0 行）：在已采集的供应商幂等表中确无受理记录（零外部短信调用）。
                      </p>
                    )}
                  </div>

                  {/* Evidence Gaps Warning */}
                  {evaluation && evaluation.evidenceGaps.length > 0 && (
                    <div className="rounded-[4px] border border-dashed border-[#F59E0B] bg-[#FFFBEB] p-2 text-[11px] text-[#92400E]">
                      <div className="flex items-center gap-1 font-semibold">
                        <HelpCircle className="h-3.5 w-3.5" />
                        <span>本次运行的证据缺口（保留未知，不作补齐）</span>
                      </div>
                      <ul className="mt-1 list-disc space-y-0.5 pl-4">
                        {evaluation.evidenceGaps.map((g, i) => (
                          <li key={i}>{g}</li>
                        ))}
                      </ul>
                    </div>
                  )}
                </div>

                {/* Right: A06 Chronological Timeline */}
                <div className="space-y-2 lg:col-span-7">
                  <div className="flex items-center justify-between">
                    <span className="text-[11.5px] font-semibold text-[#0F172A]">
                      执行事件时间轴（A06 · 点击任意事件反向定位到流程节点）
                    </span>
                    <span className="font-telemetry text-[10.5px] text-[#64748B]">
                      共 {timeline.length} 条可核对事件
                    </span>
                  </div>

                  <div className="divide-y divide-[#E2E6EC] rounded-[4px] border border-[#E2E6EC]">
                    {timeline.map((ev) => (
                      <div
                        key={ev.id}
                        className="flex items-start justify-between gap-2.5 px-2.5 py-2 hover:bg-[#F8FAFC]"
                      >
                        <div className="min-w-0 flex-1">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span className="font-telemetry text-[10.5px] text-[#64748B]">
                              {ev.timestamp}
                            </span>
                            <NatureBadge nature={ev.nature} compact />
                            <span className="rounded-[2px] bg-[#F1F3F6] px-1 py-0 font-telemetry text-[10px] text-[#475569]">
                              {ev.source}
                            </span>
                            {ev.unmatched && (
                              <span className="rounded-[2px] border border-[#FDE68A] bg-[#FFFBEB] px-1 text-[10px] text-[#B45309]">
                                未映射到单节点（原样保留）
                              </span>
                            )}
                          </div>
                          <div
                            className={cn(
                              'mt-0.5 text-[11.5px] font-semibold',
                              ev.severity === 'danger'
                                ? 'text-[#B91C1C]'
                                : ev.severity === 'warn'
                                  ? 'text-[#B45309]'
                                  : ev.severity === 'ok'
                                    ? 'text-[#047857]'
                                    : 'text-[#0F172A]'
                            )}
                          >
                            {ev.title}
                          </div>
                          <p className="mt-0.5 font-telemetry text-[11px] leading-4 text-[#475569] break-all">
                            {ev.detail}
                          </p>
                        </div>

                        {ev.lineId && ev.nodeId && (
                          <button
                            type="button"
                            onClick={() =>
                              onJumpToNode(ev.lineId!, ev.nodeId!, `时间轴：${ev.title}`)
                            }
                            className="inline-flex shrink-0 items-center gap-1 rounded-[3px] border border-[#CBD2DC] bg-white px-2 py-1 text-[10.5px] font-medium text-[#1D4ED8] hover:border-[#1D4ED8] hover:bg-[#EFF6FF] cursor-pointer"
                          >
                            <Crosshair className="h-3 w-3" />
                            <span>定位节点</span>
                          </button>
                        )}
                      </div>
                    ))}
                  </div>
                </div>
              </div>
            ) : (
              <div className="py-8 text-center text-[#64748B]">
                尚未选择实测运行记录。请在顶部下拉框选择一条运行，或切换到「全库分布矩阵与实测样本库」一键载入。
              </div>
            )
          ) : (
            /* Tab 2: Global DB Distribution Matrix (B10) + Curated Runs Picker */
            <div className="grid grid-cols-1 gap-3 lg:grid-cols-12">
              {/* Left: Full DB Breakdown (exact denominator) */}
              <div className="space-y-2 lg:col-span-6">
                <div className="flex flex-wrap items-center justify-between gap-1">
                  <span className="text-[11.5px] font-semibold text-[#0F172A]">
                    全库 msg_record 状态 × 通道分布（全局分母：{snapshot.globalStats.totalMsgRecords.toLocaleString()} 条）
                  </span>
                  <NatureBadge nature="outcome" compact />
                </div>

                <div className="overflow-x-auto rounded-[4px] border border-[#E2E6EC]">
                  <table className="w-full border-collapse text-left font-telemetry text-[11px]">
                    <thead>
                      <tr className="border-b border-[#E2E6EC] bg-[#F1F3F6] text-[#64748B]">
                        <th className="px-2 py-1">状态</th>
                        <th className="px-2 py-1">渠道/P</th>
                        <th className="px-2 py-1">通道</th>
                        <th className="px-2 py-1">错误码</th>
                        <th className="px-2 py-1 text-right">全库条数</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#E2E6EC]">
                      {snapshot.globalStats.msgBreakdown.map((row, idx) => (
                        <tr key={idx} className="hover:bg-[#F8FAFC]">
                          <td className="px-2 py-1 font-medium text-[#0F172A]">
                            {formatStatusLabel(row.status)}
                          </td>
                          <td className="px-2 py-1 text-[#475569]">
                            {row.channelType} / P{row.priority}
                          </td>
                          <td className="px-2 py-1 text-[#475569]">{row.vendorCode ?? 'NULL'}</td>
                          <td className="px-2 py-1 text-[#B91C1C]">{row.errorCode ?? '—'}</td>
                          <td className="px-2 py-1 text-right font-semibold text-[#0F172A]">
                            {row.count.toLocaleString()}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>

                {/* Known snapshot coverage gaps */}
                <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F8FAFC] p-2 text-[11px] text-[#475569]">
                  <div className="flex items-center gap-1 font-semibold text-[#0F172A]">
                    <AlertTriangle className="h-3.5 w-3.5 text-[#D97706]" />
                    <span>采集范围与已知缺口声明</span>
                  </div>
                  <ul className="mt-1 list-disc space-y-0.5 pl-4">
                    {snapshot.coverageNotes.knownGaps.map((g, i) => (
                      <li key={i}>{g}</li>
                    ))}
                  </ul>
                </div>
              </div>

              {/* Right: Curated Real Runs Quick Loader */}
              <div className="space-y-2 lg:col-span-6">
                <div className="flex items-center justify-between">
                  <span className="text-[11.5px] font-semibold text-[#0F172A]">
                    精选实测运行样本（{snapshot.runs.length} 条 · 点击立即映射到流程画布）
                  </span>
                  <span className="font-telemetry text-[10.5px] text-[#64748B]">
                    含同形分歧对照对
                  </span>
                </div>

                <div className="divide-y divide-[#E2E6EC] rounded-[4px] border border-[#E2E6EC]">
                  {snapshot.runs.map((run) => {
                    const isActive = selectedRun?.runId === run.runId
                    return (
                      <button
                        key={run.runId}
                        type="button"
                        onClick={() => {
                          onSelectRunById(run.runId)
                          setActiveTab('run')
                        }}
                        className={cn(
                          'flex w-full items-start justify-between gap-2 px-2.5 py-1.5 text-left transition-colors cursor-pointer',
                          isActive ? 'bg-[#EFF6FF]' : 'hover:bg-[#F8FAFC]'
                        )}
                      >
                        <div className="min-w-0">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span
                              className={cn(
                                'rounded-[2px] px-1 py-0 font-telemetry text-[10px] font-semibold',
                                run.category === 'divergence'
                                  ? 'bg-[#FEF2F2] text-[#B91C1C]'
                                  : run.category === 'anomaly'
                                    ? 'bg-[#FFFBEB] text-[#B45309]'
                                    : run.category === 'failover'
                                      ? 'bg-[#F0F9FF] text-[#0369A1]'
                                      : run.category === 'intercepted'
                                        ? 'bg-[#F5F3FF] text-[#6D28D9]'
                                        : 'bg-[#ECFDF5] text-[#047857]'
                              )}
                            >
                              {run.category.toUpperCase()}
                            </span>
                            <span className="truncate text-[11.5px] font-semibold text-[#0F172A]">
                              {run.title}
                            </span>
                          </div>
                          <div className="mt-0.5 flex flex-wrap items-center gap-2 font-telemetry text-[10px] text-[#64748B]">
                            <span>{run.messageId ?? run.bizId}</span>
                            <span>
                              DB:{run.msgRecord ? formatStatusLabel(run.msgRecord.status) : '0行'}
                            </span>
                            <span>
                              Vendor:
                              {run.vendorRecords.length > 0
                                ? run.vendorRecords
                                    .map((v) => `${v.vendorCode}(d=${v.deliveryStatus})`)
                                    .join(',')
                                : '0行'}
                            </span>
                            <span>Logs:{run.logs.length}</span>
                          </div>
                        </div>
                        <span className="shrink-0 text-[10.5px] font-medium text-[#1D4ED8]">
                          {isActive ? '当前选中' : '载入审阅'}
                        </span>
                      </button>
                    )
                  })}
                </div>
              </div>
            </div>
          )}
        </div>
      )}
    </section>
  )
}
