import { useEffect, useMemo, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  createColumnHelper,
  flexRender,
  getCoreRowModel,
  useReactTable,
} from '@tanstack/react-table'
import { Eye, EyeOff, Flame, RefreshCw, RotateCcw, Search, Send } from 'lucide-react'
// @workbench:message-send:start
import { Workflow } from 'lucide-react'
// @workbench:message-send:end
import { toast } from 'sonner'
import { adminApi } from '@/lib/api'
import { useAuth } from '@/lib/auth'
import { cn } from '@/lib/cn'
import { formatDateTime, maskReceiver } from '@/lib/format'
import type { MsgRecord } from '@/lib/types'
import { Button } from '@/components/ui/button'
import { Input, NativeSelect } from '@/components/ui/input'
import { InspectorDrawer } from '@/components/ui/inspector-drawer'
import {
  ChannelTag,
  MsgStatusBadge,
  PriorityTag,
  VendorTag,
} from '@/components/telemetry/StatusBadge'
import { StateMachineRail } from '@/components/telemetry/StateMachineRail'
import { CopyButton } from '@/components/telemetry/CopyButton'

type WindowPreset = '1h' | '24h' | '7d' | 'all'

function computeStartIso(preset: WindowPreset): string | undefined {
  if (preset === 'all') return undefined
  const now = new Date()
  const deltaMs =
    preset === '1h'
      ? 3600 * 1000
      : preset === '7d'
        ? 7 * 24 * 3600 * 1000
        : 24 * 3600 * 1000
  const target = new Date(now.getTime() - deltaMs)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${target.getFullYear()}-${pad(target.getMonth() + 1)}-${pad(target.getDate())}T${pad(target.getHours())}:${pad(target.getMinutes())}:${pad(target.getSeconds())}`
}

const columnHelper = createColumnHelper<MsgRecord>()

export function MessageRecordsPage() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const { capabilities } = useAuth()
  const [searchParams, setSearchParams] = useSearchParams()

  const [windowPreset, setWindowPreset] = useState<WindowPreset>('24h')
  const [messageIdFilter, setMessageIdFilter] = useState(() => searchParams.get('messageId') ?? '')
  const [bizIdFilter, setBizIdFilter] = useState(() => searchParams.get('bizId') ?? '')
  const [taskIdPrefix, setTaskIdPrefix] = useState(() => searchParams.get('taskIdPrefix') ?? '')
  const [receiverFilter, setReceiverFilter] = useState('')
  const [templateCodeFilter, setTemplateCodeFilter] = useState('')
  const [channelFilter, setChannelFilter] = useState('')
  const [priorityFilter, setPriorityFilter] = useState(() => searchParams.get('priority') ?? '')
  const [statusFilter, setStatusFilter] = useState(() => searchParams.get('status') ?? '')
  const [vendorFilter, setVendorFilter] = useState('')
  const [page, setPage] = useState(1)

  const [inspectedId, setInspectedId] = useState<string | null>(
    () => searchParams.get('messageId')
  )
  const [revealReceiver, setRevealReceiver] = useState(false)

  // Sync URL jump parameters when navigating into /messages with query
  useEffect(() => {
    const qMsgId = searchParams.get('messageId')
    const qStatus = searchParams.get('status')
    const qTask = searchParams.get('taskIdPrefix')
    if (qMsgId) {
      setMessageIdFilter(qMsgId)
      setInspectedId(qMsgId)
    }
    if (qStatus !== null) setStatusFilter(qStatus)
    if (qTask !== null) setTaskIdPrefix(qTask)
  }, [searchParams])

  const startTimeIso = useMemo(() => {
    if (messageIdFilter.trim() || bizIdFilter.trim() || taskIdPrefix.trim()) {
      return undefined
    }
    return computeStartIso(windowPreset)
  }, [windowPreset, messageIdFilter, bizIdFilter, taskIdPrefix])

  const {
    data: pageData,
    isLoading,
    isFetching,
    refetch,
  } = useQuery({
    queryKey: [
      'admin-messages',
      windowPreset,
      messageIdFilter,
      bizIdFilter,
      taskIdPrefix,
      receiverFilter,
      templateCodeFilter,
      channelFilter,
      priorityFilter,
      statusFilter,
      vendorFilter,
      page,
    ],
    queryFn: () =>
      adminApi.listMessages({
        messageId: messageIdFilter.trim() || undefined,
        bizId: bizIdFilter.trim() || undefined,
        taskIdPrefix: taskIdPrefix.trim() || undefined,
        receiver: receiverFilter.trim() || undefined,
        templateCode: templateCodeFilter.trim() || undefined,
        channelType: channelFilter || undefined,
        priority: priorityFilter || undefined,
        status: statusFilter || undefined,
        vendorCode: vendorFilter || undefined,
        startTime: startTimeIso,
        page,
        size: 20,
      }),
  })

  const { data: inspectedRecord, refetch: refetchInspected } = useQuery({
    queryKey: ['admin-message-detail', inspectedId],
    queryFn: () => adminApi.getMessage(inspectedId!),
    enabled: Boolean(inspectedId),
  })

  useEffect(() => {
    setRevealReceiver(false)
  }, [inspectedId])

  const reconcileMutation = useMutation({
    mutationFn: (messageId: string) => adminApi.reconcileMessage(messageId),
    onSuccess: (resp) => {
      if (resp.currentStatus !== resp.previousStatus) {
        toast.success(
          `对账完成：供应商返回 ${resp.vendorQueryStatus}，状态已由 ${resp.previousStatus} 推进至 ${resp.currentStatus}`
        )
      } else {
        toast.info(
          `对账已执行：供应商返回 ${resp.vendorQueryStatus}，状态维持 ${resp.currentStatus}（已按退避刷新查单记录）`
        )
      }
      void Promise.all([
        refetchInspected(),
        queryClient.invalidateQueries({ queryKey: ['admin-messages'] }),
      ])
    },
    onError: (err) => {
      toast.error(err instanceof Error ? err.message : '主动查单对账失败')
    },
  })

  const columns = useMemo(
    () => [
      columnHelper.accessor('status', {
        header: '状态',
        cell: (info) => <MsgStatusBadge status={info.getValue()} compact />,
      }),
      columnHelper.accessor('messageId', {
        header: 'messageId',
        cell: (info) => (
          <span className="font-telemetry text-[12px] font-medium text-[#0F172A]">
            {info.getValue()}
          </span>
        ),
      }),
      columnHelper.accessor('receiver', {
        header: '接收人（脱敏）',
        cell: (info) => (
          <span className="font-telemetry text-[12px] text-[#0F172A]">
            {maskReceiver(info.getValue())}
          </span>
        ),
      }),
      columnHelper.accessor('templateCode', {
        header: '模板编码',
        cell: (info) => (
          <span className="font-telemetry text-[12px] text-[#475569]">{info.getValue()}</span>
        ),
      }),
      columnHelper.accessor('channelType', {
        header: '渠道 / 优先级',
        cell: (info) => (
          <div className="flex items-center gap-1">
            <ChannelTag channelType={info.getValue()} />
            <PriorityTag priority={info.row.original.priority} />
          </div>
        ),
      }),
      columnHelper.accessor('vendorCode', {
        header: '供应商通道',
        cell: (info) => <VendorTag vendorCode={info.getValue()} />,
      }),
      columnHelper.accessor('failReason', {
        header: '备注 / 异常',
        cell: (info) => {
          const reason = info.getValue()
          const errCode = info.row.original.errorCode
          if (!reason && !errCode) return <span className="text-[#94A3B8]">—</span>
          return (
            <span
              className="block max-w-[200px] truncate text-[12px] text-[#B91C1C]"
              title={reason ?? ''}
            >
              {errCode ? `[${errCode}] ` : ''}
              {reason}
            </span>
          )
        },
      }),
      columnHelper.accessor('createTime', {
        header: '创建时间',
        cell: (info) => (
          <span className="font-telemetry text-[12px] text-[#64748B]">
            {formatDateTime(info.getValue())}
          </span>
        ),
      }),
    ],
    []
  )

  const table = useReactTable({
    data: pageData?.records ?? [],
    columns,
    getCoreRowModel: getCoreRowModel(),
  })

  const applyQuickCapsule = (preset: 'all' | '45' | '40' | 'p1') => {
    setPage(1)
    if (preset === 'all') {
      setStatusFilter('')
      setPriorityFilter('')
    } else if (preset === '45') {
      setStatusFilter('45')
      setPriorityFilter('')
    } else if (preset === '40') {
      setStatusFilter('40')
      setPriorityFilter('')
    } else if (preset === 'p1') {
      setStatusFilter('')
      setPriorityFilter('1')
    }
  }

  const resetAllFilters = () => {
    setWindowPreset('24h')
    setMessageIdFilter('')
    setBizIdFilter('')
    setTaskIdPrefix('')
    setReceiverFilter('')
    setTemplateCodeFilter('')
    setChannelFilter('')
    setPriorityFilter('')
    setStatusFilter('')
    setVendorFilter('')
    setPage(1)
    setSearchParams({})
  }

  const isQuickAll = !statusFilter && !priorityFilter
  const isQuick45 = statusFilter === '45' && !priorityFilter
  const isQuick40 = statusFilter === '40' && !priorityFilter
  const isQuickP1 = !statusFilter && priorityFilter === '1'

  const canReconcile =
    inspectedRecord &&
    (inspectedRecord.status === 45 || inspectedRecord.status === 20) &&
    inspectedRecord.channelType !== 'EMAIL' &&
    inspectedRecord.vendorCode !== 'EMAIL_MOCK'

  const isSmsRecord =
    inspectedRecord &&
    inspectedRecord.channelType !== 'EMAIL' &&
    inspectedRecord.vendorCode !== 'EMAIL_MOCK'

  return (
    <div className="mx-auto max-w-[1440px] space-y-4 p-4 lg:p-5">
      {/* Quick Filter Capsules + Time Window Bar */}
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <div className="flex flex-wrap items-center gap-1.5">
          {[
            { id: 'all' as const, label: '全部流水', active: isQuickAll },
            { id: '45' as const, label: '仅看 45 待对账', active: isQuick45 },
            { id: '40' as const, label: '仅看 40 终态失败', active: isQuick40 },
            { id: 'p1' as const, label: '仅看高优 P1', active: isQuickP1 },
          ].map((cap) => (
            <button
              key={cap.id}
              type="button"
              onClick={() => applyQuickCapsule(cap.id)}
              className={cn(
                'h-7 rounded-[4px] border px-2.5 text-[12px] font-medium transition-colors cursor-pointer',
                cap.active
                  ? 'border-[#1D4ED8] bg-[#EFF6FF] text-[#1D4ED8]'
                  : 'border-[#CBD2DC] bg-white text-[#475569] hover:bg-[#F1F3F6]'
              )}
            >
              {cap.label}
            </button>
          ))}
        </div>

        <div className="flex items-center gap-2">
          <NativeSelect
            value={windowPreset}
            onChange={(e) => {
              setWindowPreset(e.target.value as WindowPreset)
              setPage(1)
            }}
            aria-label="时间范围"
          >
            <option value="1h">近 1 小时</option>
            <option value="24h">近 24 小时（默认防全扫）</option>
            <option value="7d">近 7 天</option>
            <option value="all">全部历史（按需使用）</option>
          </NativeSelect>
          <Button variant="secondary" size="sm" onClick={() => void refetch()} disabled={isFetching}>
            <RefreshCw className={cn('h-3.5 w-3.5', isFetching && 'animate-spin')} />
            <span>刷新</span>
          </Button>
          <Button variant="ghost" size="sm" onClick={resetAllFilters}>
            <RotateCcw className="h-3.5 w-3.5" />
            <span>重置</span>
          </Button>
        </div>
      </div>

      {/* Multi-Condition Filter Grid (symmetric 2-row 4-col layout) */}
      <div className="panel-surface grid grid-cols-1 gap-2 p-3 sm:grid-cols-2 lg:grid-cols-4">
        <div className="relative">
          <Search className="pointer-events-none absolute left-2.5 top-2 h-3.5 w-3.5 text-[#64748B]" />
          <Input
            value={messageIdFilter}
            onChange={(e) => {
              setMessageIdFilter(e.target.value)
              setPage(1)
            }}
            placeholder="精确 messageId"
            className="pl-7 font-telemetry text-[12px]"
          />
        </div>
        <Input
          value={bizIdFilter}
          onChange={(e) => {
            setBizIdFilter(e.target.value)
            setPage(1)
          }}
          placeholder="精确 bizId"
          className="font-telemetry text-[12px]"
        />
        <Input
          value={taskIdPrefix}
          onChange={(e) => {
            setTaskIdPrefix(e.target.value)
            setPage(1)
          }}
          placeholder="群发 taskId 前缀"
          className="font-telemetry text-[12px]"
        />
        <Input
          value={receiverFilter}
          onChange={(e) => {
            setReceiverFilter(e.target.value)
            setPage(1)
          }}
          placeholder="完整手机号或邮箱"
          className="font-telemetry text-[12px]"
        />
        <Input
          value={templateCodeFilter}
          onChange={(e) => {
            setTemplateCodeFilter(e.target.value)
            setPage(1)
          }}
          placeholder="模板编码"
          className="font-telemetry text-[12px]"
        />
        <NativeSelect
          value={channelFilter}
          onChange={(e) => {
            setChannelFilter(e.target.value)
            setPage(1)
          }}
          aria-label="筛选渠道"
        >
          <option value="">全部渠道</option>
          <option value="SMS">SMS 短信</option>
          <option value="EMAIL">EMAIL 邮件</option>
        </NativeSelect>
        <NativeSelect
          value={statusFilter}
          onChange={(e) => {
            setStatusFilter(e.target.value)
            setPage(1)
          }}
          aria-label="筛选状态"
        >
          <option value="">全部状态</option>
          <option value="10">10 已受理</option>
          <option value="15">15 发送中</option>
          <option value="20">20 通道已受理</option>
          <option value="30">30 已送达</option>
          <option value="40">40 终态失败</option>
          <option value="45">45 结果未知</option>
        </NativeSelect>
        <NativeSelect
          value={vendorFilter}
          onChange={(e) => {
            setVendorFilter(e.target.value)
            setPage(1)
          }}
          aria-label="筛选通道"
        >
          <option value="">全部通道</option>
          <option value="VENDOR_A">VENDOR_A（主）</option>
          <option value="VENDOR_B">VENDOR_B（备）</option>
          <option value="EMAIL_MOCK">EMAIL_MOCK</option>
        </NativeSelect>
      </div>

      {/* High-Density TanStack Table */}
      <div className="panel-surface overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left text-[13px]">
            <thead>
              {table.getHeaderGroups().map((hg) => (
                <tr
                  key={hg.id}
                  className="h-9 border-b border-[#E2E6EC] bg-[#F1F3F6] text-[12px] font-medium text-[#64748B]"
                >
                  {hg.headers.map((header) => (
                    <th key={header.id} className="px-3 whitespace-nowrap">
                      {header.isPlaceholder
                        ? null
                        : flexRender(header.column.columnDef.header, header.getContext())}
                    </th>
                  ))}
                </tr>
              ))}
            </thead>
            <tbody className="divide-y divide-[#E2E6EC]">
              {isLoading ? (
                <tr>
                  <td colSpan={columns.length} className="px-4 py-12 text-center text-[#64748B]">
                    正在查询发送流水...
                  </td>
                </tr>
              ) : table.getRowModel().rows.length > 0 ? (
                table.getRowModel().rows.map((row) => (
                  <tr
                    key={row.id}
                    onClick={() => setInspectedId(row.original.messageId)}
                    className={cn(
                      'h-[38px] hover:bg-[#F6F7F9] cursor-pointer',
                      inspectedId === row.original.messageId && 'bg-[#EFF6FF]/60'
                    )}
                  >
                    {row.getVisibleCells().map((cell) => (
                      <td key={cell.id} className="px-3 whitespace-nowrap">
                        {flexRender(cell.column.columnDef.cell, cell.getContext())}
                      </td>
                    ))}
                  </tr>
                ))
              ) : (
                <tr>
                  <td colSpan={columns.length} className="px-4 py-12 text-center text-[#64748B]">
                    当前筛选条件与时间窗内无匹配流水记录。
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        {pageData && pageData.total > 0 && (
          <div className="flex items-center justify-between border-t border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2 text-[12px] text-[#64748B]">
            <span className="font-telemetry">
              共 {pageData.total.toLocaleString()} 条流水 · 第 {pageData.page} /{' '}
              {Math.max(1, pageData.pages)} 页
            </span>
            <div className="flex items-center gap-1.5">
              <Button
                variant="secondary"
                size="sm"
                disabled={page <= 1}
                onClick={() => setPage((p) => Math.max(1, p - 1))}
              >
                上一页
              </Button>
              <Button
                variant="secondary"
                size="sm"
                disabled={page >= pageData.pages}
                onClick={() => setPage((p) => p + 1)}
              >
                下一页
              </Button>
            </div>
          </div>
        )}
      </div>

      {/* Inspector Drawer (540px) */}
      <InspectorDrawer
        open={Boolean(inspectedId)}
        onOpenChange={(open) => {
          if (!open) setInspectedId(null)
        }}
        widthClass="w-full max-w-[540px]"
        title={
          <div className="flex items-center gap-2">
            <span>发送流水详情</span>
            {inspectedRecord && <MsgStatusBadge status={inspectedRecord.status} compact />}
          </div>
        }
        subtitle={
          inspectedRecord ? (
            <span className="font-telemetry">{inspectedRecord.messageId}</span>
          ) : undefined
        }
        footer={
          inspectedRecord && (
            <div className="flex w-full flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-1.5">
                {canReconcile && (
                  <Button
                    variant="primary"
                    size="sm"
                    disabled={reconcileMutation.isPending}
                    onClick={() => reconcileMutation.mutate(inspectedRecord.messageId)}
                  >
                    <RefreshCw
                      className={cn(
                        'h-3.5 w-3.5',
                        reconcileMutation.isPending && 'animate-spin'
                      )}
                    />
                    <span>立即查单对账</span>
                  </Button>
                )}
                {inspectedRecord.status === 40 && (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() =>
                      navigate(
                        `/playground?templateCode=${encodeURIComponent(inspectedRecord.templateCode)}&receiver=${encodeURIComponent(inspectedRecord.receiver)}`
                      )
                    }
                  >
                    <Send className="h-3.5 w-3.5" />
                    <span>带原参数重发</span>
                  </Button>
                )}
                {capabilities?.chaosLabEnabled !== false && isSmsRecord && (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() => {
                      const sp = new URLSearchParams({ messageId: inspectedRecord.messageId })
                      if (inspectedRecord.vendorMsgId)
                        sp.set('vendorMsgId', inspectedRecord.vendorMsgId)
                      if (inspectedRecord.vendorCode)
                        sp.set('vendorCode', inspectedRecord.vendorCode)
                      navigate(`/chaos?${sp.toString()}`)
                    }}
                  >
                    <Flame className="h-3.5 w-3.5 text-[#D97706]" />
                    <span>去演练台重放回执</span>
                  </Button>
                )}
                {/* @workbench:message-send:start */}
                {import.meta.env.DEV && (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() =>
                      navigate(
                        `/dev/workbench/message-send?messageId=${encodeURIComponent(inspectedRecord.messageId)}`
                      )
                    }
                  >
                    <Workflow className="h-3.5 w-3.5 text-[#1D4ED8]" />
                    <span>在工作台审阅</span>
                  </Button>
                )}
                {/* @workbench:message-send:end */}
              </div>

              <Button variant="ghost" size="sm" onClick={() => setInspectedId(null)}>
                关闭
              </Button>
            </div>
          )
        }
      >
        {inspectedRecord ? (
          <div className="space-y-4">
            {/* 1. State Machine Rail */}
            <StateMachineRail
              status={inspectedRecord.status}
              vendorCode={inspectedRecord.vendorCode}
            />

            {/* 2. Core Identity & Channel Fields */}
            <div className="rounded-[6px] border border-[#E2E6EC] bg-white divide-y divide-[#E2E6EC]">
              <KeyValueRow label="messageId" value={inspectedRecord.messageId} mono copyable />
              <KeyValueRow label="bizId（防重键）" value={inspectedRecord.bizId} mono copyable />
              <KeyValueRow
                label="vendorMsgId"
                value={inspectedRecord.vendorMsgId ?? '—'}
                mono
                copyable={Boolean(inspectedRecord.vendorMsgId)}
              />
              <div className="flex items-center justify-between gap-2 px-3.5 py-2 text-[12px]">
                <span className="text-[#64748B]">接收人（默认脱敏）</span>
                <div className="flex items-center gap-1.5">
                  <span className="font-telemetry font-medium text-[#0F172A]">
                    {revealReceiver
                      ? inspectedRecord.receiver
                      : maskReceiver(inspectedRecord.receiver)}
                  </span>
                  <button
                    type="button"
                    onClick={() => setRevealReceiver((v) => !v)}
                    title={revealReceiver ? '隐藏明文' : '查看明文接收人'}
                    className="inline-flex h-5 w-5 items-center justify-center rounded-[2px] text-[#64748B] hover:bg-[#F1F3F6] hover:text-[#0F172A] cursor-pointer"
                  >
                    {revealReceiver ? (
                      <EyeOff className="h-3.5 w-3.5" />
                    ) : (
                      <Eye className="h-3.5 w-3.5" />
                    )}
                  </button>
                  {revealReceiver && <CopyButton value={inspectedRecord.receiver} />}
                </div>
              </div>
              <KeyValueRow label="模板编码" value={inspectedRecord.templateCode} mono />
              <div className="flex items-center justify-between gap-2 px-3.5 py-2 text-[12px]">
                <span className="text-[#64748B]">渠道与优先级</span>
                <div className="flex items-center gap-1.5">
                  <ChannelTag channelType={inspectedRecord.channelType} />
                  <PriorityTag priority={inspectedRecord.priority} />
                </div>
              </div>
              <div className="flex items-center justify-between gap-2 px-3.5 py-2 text-[12px]">
                <span className="text-[#64748B]">实际发送通道</span>
                <VendorTag vendorCode={inspectedRecord.vendorCode} />
              </div>
            </div>

            {/* 3. Rendered Content */}
            <div className="rounded-[6px] border border-[#E2E6EC] bg-[#F6F7F9] p-3">
              <div className="mb-1.5 flex items-center justify-between text-[11px] font-medium text-[#64748B]">
                <span>渲染后最终文案</span>
                <span className="font-telemetry">{inspectedRecord.renderedContent.length} 字符</span>
              </div>
              <p className="text-[13px] leading-5 text-[#0F172A] whitespace-pre-wrap break-all">
                {inspectedRecord.renderedContent}
              </p>
            </div>

            {/* 4. Anomaly & Self-Healing Telemetry */}
            <div className="rounded-[6px] border border-[#E2E6EC] bg-white">
              <div className="border-b border-[#E2E6EC] bg-[#F6F7F9] px-3.5 py-2 text-[12px] font-semibold text-[#0F172A]">
                异常与自愈对账遥测
              </div>
              <div className="divide-y divide-[#E2E6EC]">
                <KeyValueRow
                  label="错误码 errorCode"
                  value={inspectedRecord.errorCode ? String(inspectedRecord.errorCode) : '—'}
                  mono
                />
                <KeyValueRow
                  label="失败/拦截原因"
                  value={inspectedRecord.failReason ?? '—'}
                  danger={Boolean(inspectedRecord.failReason)}
                />
                <KeyValueRow
                  label="有效发送截止 expireTime"
                  value={formatDateTime(inspectedRecord.expireTime)}
                  mono
                />
                <KeyValueRow
                  label="自动补偿重投 requeueCount"
                  value={`${inspectedRecord.requeueCount ?? 0} 次（下次：${formatDateTime(inspectedRecord.nextRetryTime)}）`}
                  mono
                />
                <KeyValueRow
                  label="主动对账查单 queryCount"
                  value={`${inspectedRecord.queryCount ?? 0} 次（下次：${formatDateTime(inspectedRecord.nextQueryTime)}）`}
                  mono
                />
                <KeyValueRow
                  label="创建时间 / 更新时间"
                  value={`${formatDateTime(inspectedRecord.createTime)} / ${formatDateTime(inspectedRecord.updateTime)}`}
                  mono
                />
              </div>
            </div>
          </div>
        ) : (
          <div className="py-12 text-center text-[13px] text-[#64748B]">正在加载流水详情...</div>
        )}
      </InspectorDrawer>
    </div>
  )
}

function KeyValueRow({
  label,
  value,
  mono = false,
  copyable = false,
  danger = false,
}: {
  label: string
  value: string
  mono?: boolean
  copyable?: boolean
  danger?: boolean
}) {
  return (
    <div className="flex items-start justify-between gap-3 px-3.5 py-2 text-[12px]">
      <span className="shrink-0 text-[#64748B]">{label}</span>
      <div className="flex min-w-0 items-center gap-1 text-right">
        <span
          className={cn(
            'break-all',
            mono && 'font-telemetry',
            danger ? 'font-medium text-[#B91C1C]' : 'text-[#0F172A]'
          )}
        >
          {value}
        </span>
        {copyable && <CopyButton value={value} />}
      </div>
    </div>
  )
}
