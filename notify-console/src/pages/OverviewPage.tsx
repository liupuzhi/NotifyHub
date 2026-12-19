import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import * as echarts from 'echarts/core'
import { BarChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([BarChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])
import { AlertCircle, RefreshCw } from 'lucide-react'
import { adminApi } from '@/lib/api'
import { cn } from '@/lib/cn'
import { formatCompactNumber, formatNumber, formatTimeOnly, maskReceiver } from '@/lib/format'
import { Button } from '@/components/ui/button'
import { CircuitTopologyStrip } from '@/components/telemetry/CircuitTopologyStrip'
import { BatchStatusBadge, MsgStatusBadge } from '@/components/telemetry/StatusBadge'
import type { DashboardTrendPoint } from '@/lib/types'

type TimeRange = '1h' | '24h' | '7d'

const RANGE_OPTIONS: Array<{ value: TimeRange; label: string }> = [
  { value: '1h', label: '近 1 小时' },
  { value: '24h', label: '近 24 小时' },
  { value: '7d', label: '近 7 天' },
]

export function OverviewPage() {
  const navigate = useNavigate()
  const [range, setRange] = useState<TimeRange>('24h')

  const {
    data: summary,
    isLoading,
    isFetching,
    dataUpdatedAt,
    refetch: refetchSummary,
  } = useQuery({
    queryKey: ['dashboard-summary', range],
    queryFn: () => adminApi.getDashboardSummary(range),
    refetchInterval: 10000,
    refetchIntervalInBackground: false,
  })

  const { data: breakers, refetch: refetchBreakers } = useQuery({
    queryKey: ['circuit-breakers', 'overview'],
    queryFn: () => adminApi.getCircuitBreakers(),
    refetchInterval: 10000,
    refetchIntervalInBackground: false,
  })

  const vendorA = breakers?.find((b) => b.name === 'vendorA') ?? breakers?.[0]

  const handleRefresh = () => {
    void Promise.all([refetchSummary(), refetchBreakers()])
  }

  return (
    <div className="mx-auto max-w-[1440px] space-y-4 p-4 lg:p-5">
      {/* Top toolbar: range segmented control + refresh status */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="inline-flex rounded-[4px] border border-[#CBD2DC] bg-white p-0.5">
          {RANGE_OPTIONS.map((opt) => (
            <button
              key={opt.value}
              type="button"
              onClick={() => setRange(opt.value)}
              className={cn(
                'h-7 rounded-[3px] px-3 text-[12px] font-medium transition-colors cursor-pointer',
                range === opt.value
                  ? 'bg-[#1D4ED8] text-white'
                  : 'text-[#475569] hover:bg-[#F1F3F6] hover:text-[#0F172A]'
              )}
            >
              {opt.label}
            </button>
          ))}
        </div>

        <div className="flex items-center gap-2.5 text-[12px] text-[#64748B]">
          <span className="font-telemetry">
            上次更新 {dataUpdatedAt ? formatTimeOnly(new Date(dataUpdatedAt)) : '—'}
          </span>
          <Button variant="secondary" size="sm" onClick={handleRefresh} disabled={isFetching}>
            <RefreshCw className={cn('h-3.5 w-3.5', isFetching && 'animate-spin')} />
            <span>刷新</span>
          </Button>
        </div>
      </div>

      {/* Unified 1px-divided Telemetry Strip (Zero floating SaaS cards) */}
      <section className="panel-surface grid grid-cols-1 divide-y divide-[#E2E6EC] sm:grid-cols-2 sm:divide-y-0 lg:grid-cols-4 lg:divide-x">
        <div className="px-4 py-3.5">
          <div className="text-[12px] font-medium text-[#475569]">总发送量</div>
          <div className="mt-1 font-telemetry text-[24px] font-semibold tracking-tight text-[#0F172A] leading-8">
            {isLoading ? '—' : formatNumber(summary?.totalCount ?? 0)}
          </div>
          <div className="mt-1 font-telemetry text-[12px] text-[#64748B]">
            SMS {formatCompactNumber(summary?.smsCount ?? 0)} / EMAIL{' '}
            {formatCompactNumber(summary?.emailCount ?? 0)}
          </div>
        </div>

        <div className="px-4 py-3.5 sm:border-l sm:border-[#E2E6EC] lg:border-l-0">
          <div className="text-[12px] font-medium text-[#475569]">终态送达率</div>
          <div className="mt-1 flex items-baseline gap-2">
            <span
              className={cn(
                'font-telemetry text-[24px] font-semibold tracking-tight leading-8',
                summary?.deliveryRate === null || summary?.deliveryRate === undefined
                  ? 'text-[#64748B]'
                  : summary.deliveryRate >= 98
                    ? 'text-[#059669]'
                    : summary.deliveryRate >= 90
                      ? 'text-[#D97706]'
                      : 'text-[#DC2626]'
              )}
            >
              {isLoading
                ? '—'
                : summary?.deliveryRate !== null && summary?.deliveryRate !== undefined
                  ? `${summary.deliveryRate.toFixed(2)}%`
                  : '暂无终态'}
            </span>
          </div>
          <div className="mt-1 font-telemetry text-[12px] text-[#64748B]">
            30 已送达 {formatNumber(summary?.deliveredCount ?? 0)} / 终态合计{' '}
            {formatNumber((summary?.deliveredCount ?? 0) + (summary?.failedCount ?? 0))}
          </div>
        </div>

        <div className="px-4 py-3.5 sm:border-t sm:border-[#E2E6EC] lg:border-t-0">
          <div className="flex items-center justify-between">
            <span className="text-[12px] font-medium text-[#475569]">在途 / 待对账</span>
            {(summary?.unknownCount ?? 0) > 0 && (
              <button
                type="button"
                onClick={() => navigate('/messages?status=45')}
                className="rounded-[2px] border border-[#FDE68A] bg-[#FFFBEB] px-1.5 py-0.5 font-telemetry text-[11px] font-semibold text-[#B45309] hover:bg-[#FEF3C7] cursor-pointer"
              >
                45 未知: {formatNumber(summary?.unknownCount ?? 0)}
              </button>
            )}
          </div>
          <div className="mt-1 font-telemetry text-[24px] font-semibold tracking-tight text-[#0284C7] leading-8">
            {isLoading ? '—' : formatNumber(summary?.inFlightCount ?? 0)}
          </div>
          <div className="mt-1 flex items-center justify-between text-[12px] text-[#64748B]">
            <span className="font-telemetry">
              10:{summary?.acceptedCount ?? 0} / 15:{summary?.sendingCount ?? 0} / 20:
              {summary?.vendorAcceptedCount ?? 0}
            </span>
            <Link to="/messages?status=45" className="text-[#1D4ED8] hover:underline">
              查 45 待对账
            </Link>
          </div>
        </div>

        <div className="px-4 py-3.5 sm:border-t sm:border-l sm:border-[#E2E6EC] lg:border-t-0 lg:border-l-0">
          <div className="flex items-center justify-between">
            <span className="text-[12px] font-medium text-[#475569]">终态失败 (40)</span>
            <Link to="/messages?status=40" className="text-[12px] text-[#1D4ED8] hover:underline">
              查看明细
            </Link>
          </div>
          <div className="mt-1 font-telemetry text-[24px] font-semibold tracking-tight text-[#DC2626] leading-8">
            {isLoading ? '—' : formatNumber(summary?.failedCount ?? 0)}
          </div>
          <div className="mt-1 font-telemetry text-[12px] text-[#64748B]">
            含群发撤回拦截 {formatNumber(summary?.cancelledFailedCount ?? 0)}
          </div>
        </div>
      </section>

      {/* Primary Visual Anchor: Primary/Backup Circuit Topology + 20-Slot Matrix */}
      <CircuitTopologyStrip
        breaker={vendorA}
        vendorACount={summary?.vendorACount ?? 0}
        vendorBCount={summary?.vendorBCount ?? 0}
        headerExtra={
          <span className="font-telemetry text-[12px] text-[#64748B]">
            EMAIL_MOCK {formatNumber(summary?.emailMockCount ?? 0)}
          </span>
        }
      />

      {/* Lower Split: ECharts Trend (Left) + Active Tasks & Latest Anomalies (Right) */}
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
        <section className="panel-surface flex flex-col lg:col-span-7">
          <div className="flex items-center justify-between border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
            <h2 className="text-[14px] font-semibold text-[#0F172A]">发送与送达分时趋势</h2>
            <span className="font-telemetry text-[11px] text-[#64748B]">
              {range === '1h' ? '5 分钟桶' : range === '7d' ? '按日分桶' : '按小时分桶'}
            </span>
          </div>
          <div className="flex-1 p-3">
            <TrendChart data={summary?.trend ?? []} />
          </div>
        </section>

        <section className="panel-surface flex flex-col lg:col-span-5">
          <div className="flex items-center justify-between border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
            <h2 className="text-[14px] font-semibold text-[#0F172A]">活跃群发与最新异常流水</h2>
            <Link to="/messages" className="text-[12px] text-[#1D4ED8] hover:underline">
              全部流水
            </Link>
          </div>

          <div className="divide-y divide-[#E2E6EC]">
            {/* Active / Recent Batch Tasks */}
            <div className="px-4 py-3">
              <div className="mb-2 flex items-center justify-between">
                <span className="text-[12px] font-semibold text-[#475569]">近 24 小时群发任务</span>
                <Link to="/campaigns" className="text-[12px] text-[#1D4ED8] hover:underline">
                  管理任务
                </Link>
              </div>
              {summary?.activeBatchTasks && summary.activeBatchTasks.length > 0 ? (
                <div className="space-y-2">
                  {summary.activeBatchTasks.slice(0, 3).map((task) => (
                    <div
                      key={task.taskId}
                      onClick={() => navigate(`/campaigns?taskId=${encodeURIComponent(task.taskId)}`)}
                      className="flex items-center justify-between gap-2 rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9]/70 px-2.5 py-2 hover:border-[#CBD2DC] hover:bg-[#F1F3F6] cursor-pointer"
                    >
                      <div className="min-w-0">
                        <div className="flex items-center gap-2">
                          <span className="truncate font-telemetry text-[12px] font-medium text-[#0F172A]">
                            {task.taskId}
                          </span>
                          <BatchStatusBadge status={task.status} />
                        </div>
                        <div className="mt-0.5 font-telemetry text-[11px] text-[#64748B]">
                          {task.templateCode} · 入队 {formatNumber(task.dispatchedItems)} / 送达{' '}
                          {formatNumber(task.deliveredCount)} / 在途{' '}
                          {formatNumber(task.inFlightCount)}
                        </div>
                      </div>
                      {task.canCancel && (
                        <span className="shrink-0 rounded-[2px] border border-[#FCA5A5] bg-[#FEF2F2] px-1.5 py-0.5 text-[11px] font-medium text-[#DC2626]">
                          可撤回
                        </span>
                      )}
                    </div>
                  ))}
                </div>
              ) : (
                <div className="rounded-[4px] border border-dashed border-[#E2E6EC] py-4 text-center text-[12px] text-[#64748B]">
                  当前时间窗内无群发任务
                </div>
              )}
            </div>

            {/* Latest 5 Anomalies (45 / 40) */}
            <div className="px-4 py-3">
              <div className="mb-2 flex items-center justify-between">
                <span className="text-[12px] font-semibold text-[#475569]">
                  最新 5 条 45/40 异常流水
                </span>
                <Link to="/messages?status=45" className="text-[12px] text-[#1D4ED8] hover:underline">
                  筛选 45 待对账
                </Link>
              </div>
              {summary?.recentAnomalies && summary.recentAnomalies.length > 0 ? (
                <div className="divide-y divide-[#E2E6EC] rounded-[4px] border border-[#E2E6EC]">
                  {summary.recentAnomalies.map((rec) => (
                    <button
                      key={rec.messageId}
                      type="button"
                      onClick={() =>
                        navigate(`/messages?messageId=${encodeURIComponent(rec.messageId)}`)
                      }
                      className="flex w-full items-center justify-between gap-2 px-2.5 py-2 text-left hover:bg-[#F6F7F9] cursor-pointer"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-2">
                          <MsgStatusBadge status={rec.status} compact />
                          <span className="truncate font-telemetry text-[12px] text-[#0F172A]">
                            {maskReceiver(rec.receiver)}
                          </span>
                          <span className="truncate font-telemetry text-[11px] text-[#64748B]">
                            {rec.templateCode}
                          </span>
                        </div>
                        <div className="mt-0.5 truncate text-[11px] text-[#64748B]">
                          {rec.errorCode ? `[${rec.errorCode}] ` : ''}
                          {rec.failReason || '等待对账或详情排查'}
                        </div>
                      </div>
                      <span className="shrink-0 font-telemetry text-[11px] text-[#64748B]">
                        {formatTimeOnly(rec.createTime)}
                      </span>
                    </button>
                  ))}
                </div>
              ) : (
                <div className="flex items-center justify-center gap-1.5 rounded-[4px] border border-dashed border-[#E2E6EC] py-5 text-[12px] text-[#059669]">
                  <AlertCircle className="h-3.5 w-3.5" />
                  <span>当前时间窗内无 45 未知或 40 失败记录</span>
                </div>
              )}
            </div>
          </div>
        </section>
      </div>
    </div>
  )
}

function TrendChart({ data }: { data: DashboardTrendPoint[] }) {
  const containerRef = useRef<HTMLDivElement | null>(null)
  const chartRef = useRef<echarts.ECharts | null>(null)

  useEffect(() => {
    if (!containerRef.current) return
    const instance = echarts.init(containerRef.current)
    chartRef.current = instance

    const observer = new ResizeObserver(() => {
      instance.resize()
    })
    observer.observe(containerRef.current)

    return () => {
      observer.disconnect()
      instance.dispose()
      chartRef.current = null
    }
  }, [])

  useEffect(() => {
    const chart = chartRef.current
    if (!chart) return

    chart.setOption({
      animation: false,
      grid: { top: 34, right: 16, bottom: 26, left: 46 },
      tooltip: {
        trigger: 'axis',
        backgroundColor: '#FFFFFF',
        borderColor: '#E2E6EC',
        borderWidth: 1,
        textStyle: { color: '#0F172A', fontSize: 12, fontFamily: 'JetBrains Mono, monospace' },
      },
      legend: {
        top: 0,
        right: 8,
        itemWidth: 10,
        itemHeight: 8,
        textStyle: { color: '#475569', fontSize: 11 },
      },
      xAxis: {
        type: 'category',
        data: data.map((d) => d.bucket),
        axisLine: { lineStyle: { color: '#CBD2DC' } },
        axisLabel: { color: '#64748B', fontSize: 11, fontFamily: 'JetBrains Mono, monospace' },
      },
      yAxis: {
        type: 'value',
        minInterval: 1,
        splitLine: { lineStyle: { color: '#F1F3F6' } },
        axisLabel: { color: '#64748B', fontSize: 11, fontFamily: 'JetBrains Mono, monospace' },
      },
      series: [
        {
          name: '30 已送达',
          type: 'bar',
          stack: 'total',
          barMaxWidth: 22,
          itemStyle: { color: '#059669' },
          data: data.map((d) => d.delivered),
        },
        {
          name: '10/15/20 在途',
          type: 'bar',
          stack: 'total',
          barMaxWidth: 22,
          itemStyle: { color: '#0284C7' },
          data: data.map((d) => d.inFlight),
        },
        {
          name: '45 未知',
          type: 'bar',
          stack: 'total',
          barMaxWidth: 22,
          itemStyle: { color: '#D97706' },
          data: data.map((d) => d.unknown),
        },
        {
          name: '40 失败',
          type: 'bar',
          stack: 'total',
          barMaxWidth: 22,
          itemStyle: { color: '#DC2626' },
          data: data.map((d) => d.failed),
        },
      ],
    })
  }, [data])

  if (data.length === 0) {
    return (
      <div className="flex h-[268px] flex-col items-center justify-center rounded-[4px] border border-dashed border-[#E2E6EC] text-[13px] text-[#64748B]">
        <span>当前时间窗暂无发送流水数据</span>
        <span className="mt-1 text-[12px]">可前往「发信调试台」或「容灾演练台」发送测试消息</span>
      </div>
    )
  }

  return <div ref={containerRef} className="h-[268px] w-full" />
}
