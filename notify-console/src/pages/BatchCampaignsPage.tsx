import { useEffect, useMemo, useRef, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  AlertOctagon,
  Download,
  ExternalLink,
  FileSpreadsheet,
  RefreshCw,
  Search,
  Upload,
} from 'lucide-react'
import { toast } from 'sonner'
import { adminApi } from '@/lib/api'
import { cn } from '@/lib/cn'
import {
  buildSampleCsv,
  formatDateTime,
  formatNumber,
  previewBatchFile,
  type CsvPreviewResult,
} from '@/lib/format'
import type { AdminBatchTask } from '@/lib/types'
import { Button } from '@/components/ui/button'
import { Input, NativeSelect } from '@/components/ui/input'
import { InspectorDrawer } from '@/components/ui/inspector-drawer'
import { ConfirmDialog } from '@/components/ui/confirm-dialog'
import { BatchStatusBadge } from '@/components/telemetry/StatusBadge'
import { CopyButton } from '@/components/telemetry/CopyButton'

export function BatchCampaignsPage() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [searchParams, setSearchParams] = useSearchParams()

  const [statusFilter, setStatusFilter] = useState('')
  const [keyword, setKeyword] = useState('')
  const [page, setPage] = useState(1)

  const [submitOpen, setSubmitOpen] = useState(false)
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(
    () => searchParams.get('taskId')
  )
  const [cancelTarget, setCancelTarget] = useState<AdminBatchTask | null>(null)
  const [lastCancelReceipt, setLastCancelReceipt] = useState<{
    taskId: string
    broadcastSent: boolean
    elapsedMs: number
    alreadyCancelled: boolean
  } | null>(null)

  // Upload form states
  const [uploadTemplateCode, setUploadTemplateCode] = useState('')
  const [selectedFile, setSelectedFile] = useState<File | null>(null)
  const [dragActive, setDragActive] = useState(false)
  const [preview, setPreview] = useState<CsvPreviewResult | null>(null)
  const fileInputRef = useRef<HTMLInputElement | null>(null)

  const { data: templatesPage } = useQuery({
    queryKey: ['admin-templates', 'batch-all'],
    queryFn: () => adminApi.listTemplates({ page: 1, size: 100 }),
  })

  const allTemplates = templatesPage?.records ?? []
  const selectableSmsTemplates = useMemo(
    () => allTemplates.filter((t) => t.channelType === 'SMS' && t.status === 1),
    [allTemplates]
  )

  useEffect(() => {
    if (!uploadTemplateCode && selectableSmsTemplates.length > 0) {
      setUploadTemplateCode(selectableSmsTemplates[0].templateCode)
    }
  }, [selectableSmsTemplates, uploadTemplateCode])

  const activeUploadTemplate = useMemo(
    () => allTemplates.find((t) => t.templateCode === uploadTemplateCode) ?? null,
    [allTemplates, uploadTemplateCode]
  )

  // Re-run local 10KB preview when file or template changes
  useEffect(() => {
    if (!selectedFile) {
      setPreview(null)
      return
    }
    let cancelled = false
    void previewBatchFile(selectedFile, activeUploadTemplate?.placeholders ?? []).then((res) => {
      if (!cancelled) setPreview(res)
    })
    return () => {
      cancelled = true
    }
  }, [selectedFile, activeUploadTemplate?.templateCode, activeUploadTemplate?.placeholders])

  const {
    data: tasksPage,
    isLoading,
    refetch: refetchTasks,
  } = useQuery({
    queryKey: ['admin-batch-tasks', statusFilter, keyword, page],
    queryFn: () =>
      adminApi.listTasks({
        status: statusFilter || undefined,
        keyword: keyword.trim() || undefined,
        page,
        size: 20,
      }),
    refetchInterval: (query) => {
      const records = query.state.data?.records ?? []
      const hasActive = records.some((t) => t.status === 'RUNNING' || t.inFlightCount > 0)
      return hasActive ? 1500 : false
    },
    refetchIntervalInBackground: false,
  })

  const { data: detailTask, refetch: refetchDetail } = useQuery({
    queryKey: ['admin-batch-task-detail', selectedTaskId],
    queryFn: () => adminApi.getTask(selectedTaskId!),
    enabled: Boolean(selectedTaskId),
    refetchInterval: (query) => {
      const task = query.state.data
      if (!task) return 1500
      return task.status === 'RUNNING' || task.inFlightCount > 0 ? 1500 : false
    },
    refetchIntervalInBackground: false,
  })

  const submitMutation = useMutation({
    mutationFn: async () => {
      if (!uploadTemplateCode) throw new Error('请选择一个已启用的 SMS 模板')
      if (!selectedFile) throw new Error('请上传 CSV 或 TXT 人群包文件')
      if (selectedFile.size > 100 * 1024 * 1024) {
        throw new Error('文件体积超过 100MB 上限')
      }
      return adminApi.submitBatchSend(selectedFile, uploadTemplateCode)
    },
    onSuccess: (resp) => {
      toast.success(`群发任务已受理：${resp.taskId}，后台正在按 500 条/片流式投递`)
      setSubmitOpen(false)
      setSelectedFile(null)
      setPreview(null)
      setSelectedTaskId(resp.taskId)
      setSearchParams({ taskId: resp.taskId })
      void queryClient.invalidateQueries({ queryKey: ['admin-batch-tasks'] })
    },
    onError: (err) => {
      toast.error(err instanceof Error ? err.message : '发起群发任务失败')
    },
  })

  const cancelMutation = useMutation({
    mutationFn: async (taskId: string) => {
      const start = performance.now()
      const resp = await adminApi.cancelTask(taskId)
      return { resp, elapsedMs: Math.round(performance.now() - start) }
    },
    onSuccess: ({ resp, elapsedMs }) => {
      setCancelTarget(null)
      setLastCancelReceipt({
        taskId: resp.taskId,
        broadcastSent: resp.broadcastSent,
        elapsedMs,
        alreadyCancelled: resp.alreadyCancelled,
      })
      toast.success(
        resp.broadcastSent
          ? `已执行秒级撤回（${elapsedMs}ms），全集群本地缓存已广播刷新`
          : `已写入 Redis 撤回标志（${elapsedMs}ms），消费端将按短缓存兜底停发`
      )
      void Promise.all([refetchTasks(), refetchDetail()])
    },
    onError: (err) => {
      toast.error(err instanceof Error ? err.message : '执行秒级撤回失败')
    },
  })

  const handleDownloadSample = () => {
    const placeholders = activeUploadTemplate?.placeholders ?? []
    const csv = buildSampleCsv(placeholders)
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `sample_${uploadTemplateCode || 'batch'}.csv`
    a.click()
    URL.revokeObjectURL(url)
  }

  const handleFilePick = (file: File | undefined) => {
    if (!file) return
    if (file.size > 100 * 1024 * 1024) {
      toast.error('人群包文件不能超过 100MB')
      return
    }
    setSelectedFile(file)
  }

  const closeDetail = (open: boolean) => {
    if (!open) {
      setSelectedTaskId(null)
      setSearchParams({})
    }
  }

  return (
    <div className="mx-auto max-w-[1440px] space-y-4 p-4 lg:p-5">
      {/* Toolbar */}
      <div className="panel-surface flex flex-wrap items-center justify-between gap-2.5 p-3">
        <div className="flex flex-wrap items-center gap-2">
          <div className="relative w-64">
            <Search className="pointer-events-none absolute left-2.5 top-2 h-4 w-4 text-[#64748B]" />
            <Input
              value={keyword}
              onChange={(e) => {
                setKeyword(e.target.value)
                setPage(1)
              }}
              placeholder="搜索 taskId / 模板编码 / 文件名..."
              className="pl-8"
            />
          </div>
          <NativeSelect
            value={statusFilter}
            onChange={(e) => {
              setStatusFilter(e.target.value)
              setPage(1)
            }}
          >
            <option value="">全部状态</option>
            <option value="RUNNING">投递中 (RUNNING)</option>
            <option value="COMPLETED">入队完成 (COMPLETED)</option>
            <option value="CANCELLED">已撤回 (CANCELLED)</option>
            <option value="FAILED">任务异常 (FAILED)</option>
          </NativeSelect>
          <Button variant="secondary" size="md" onClick={() => void refetchTasks()}>
            <RefreshCw className="h-3.5 w-3.5" />
            <span>刷新</span>
          </Button>
        </div>

        <Button variant="primary" onClick={() => setSubmitOpen(true)}>
          <Upload className="h-3.5 w-3.5" />
          <span>上传人群包发起群发</span>
        </Button>
      </div>

      {/* Tasks table */}
      <div className="panel-surface overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left text-[13px]">
            <thead>
              <tr className="h-9 border-b border-[#E2E6EC] bg-[#F1F3F6] text-[12px] font-medium text-[#64748B]">
                <th className="px-3.5">任务 ID</th>
                <th className="px-3">模板编码</th>
                <th className="px-3">状态</th>
                <th className="px-3">阶段一 · 流式入队</th>
                <th className="px-3 min-w-[220px]">阶段二 · 下游收敛守恒</th>
                <th className="px-3">创建时间</th>
                <th className="px-3.5 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[#E2E6EC]">
              {isLoading ? (
                <tr>
                  <td colSpan={7} className="px-4 py-10 text-center text-[#64748B]">
                    正在加载群发任务...
                  </td>
                </tr>
              ) : tasksPage && tasksPage.records.length > 0 ? (
                tasksPage.records.map((task) => (
                  <tr
                    key={task.taskId}
                    onClick={() => {
                      setSelectedTaskId(task.taskId)
                      setSearchParams({ taskId: task.taskId })
                    }}
                    className="h-[46px] hover:bg-[#F6F7F9] cursor-pointer"
                  >
                    <td className="px-3.5 whitespace-nowrap">
                      <div className="font-telemetry text-[12px] font-medium text-[#0F172A]">
                        {task.taskId}
                      </div>
                      {task.fileName && (
                        <div className="max-w-[200px] truncate text-[11px] text-[#64748B]">
                          {task.fileName}
                        </div>
                      )}
                    </td>
                    <td className="px-3 font-telemetry text-[12px] text-[#0F172A] whitespace-nowrap">
                      {task.templateCode}
                    </td>
                    <td className="px-3 whitespace-nowrap">
                      <BatchStatusBadge status={task.status} />
                    </td>
                    <td className="px-3 font-telemetry text-[12px] whitespace-nowrap">
                      <span className="font-semibold text-[#0F172A]">
                        {formatNumber(task.dispatchedItems)}
                      </span>
                      <span className="text-[#64748B]">
                        {' '}
                        / 总 {formatNumber(task.totalLines)} ({task.dispatchedBatches} 片)
                      </span>
                    </td>
                    <td className="px-3">
                      <ConvergenceBar task={task} compact />
                    </td>
                    <td className="px-3 font-telemetry text-[12px] text-[#64748B] whitespace-nowrap">
                      {formatDateTime(task.createTime)}
                    </td>
                    <td
                      className="px-3.5 text-right whitespace-nowrap"
                      onClick={(e) => e.stopPropagation()}
                    >
                      <div className="inline-flex items-center gap-1.5">
                        {task.canCancel && (
                          <Button
                            variant="danger"
                            size="sm"
                            onClick={() => setCancelTarget(task)}
                          >
                            <AlertOctagon className="h-3 w-3" />
                            <span>秒级撤回</span>
                          </Button>
                        )}
                        <Button
                          variant="secondary"
                          size="sm"
                          onClick={() => {
                            setSelectedTaskId(task.taskId)
                            setSearchParams({ taskId: task.taskId })
                          }}
                        >
                          详情
                        </Button>
                      </div>
                    </td>
                  </tr>
                ))
              ) : (
                <tr>
                  <td colSpan={7} className="px-4 py-12 text-center text-[#64748B]">
                    暂无群发任务记录，可点击右上角「上传人群包发起群发」创建新任务。
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        {tasksPage && tasksPage.total > 0 && (
          <div className="flex items-center justify-between border-t border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2 text-[12px] text-[#64748B]">
            <span className="font-telemetry">
              共 {tasksPage.total} 个任务 · 第 {tasksPage.page} / {Math.max(1, tasksPage.pages)} 页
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
                disabled={page >= tasksPage.pages}
                onClick={() => setPage((p) => p + 1)}
              >
                下一页
              </Button>
            </div>
          </div>
        )}
      </div>

      {/* Submit Batch Drawer */}
      <InspectorDrawer
        open={submitOpen}
        onOpenChange={setSubmitOpen}
        widthClass="w-full max-w-[560px]"
        title="发起流式人群包群发"
        subtitle="支持最大 100MB CSV/TXT 文件，服务端逐行流式读取并按 500 条/片投递至低优短信队列"
        footer={
          <>
            <Button variant="secondary" onClick={() => setSubmitOpen(false)}>
              取消
            </Button>
            <Button
              variant="primary"
              disabled={submitMutation.isPending || !selectedFile || !uploadTemplateCode}
              onClick={() => submitMutation.mutate()}
            >
              {submitMutation.isPending ? '正在上传并提交...' : '确认提交群发任务'}
            </Button>
          </>
        }
      >
        <div className="space-y-4">
          <div>
            <div className="mb-1 flex items-center justify-between">
              <label className="text-[12px] font-medium text-[#0F172A]">
                选择 SMS 短信模板 <span className="text-[#DC2626]">*</span>
              </label>
              <Button
                type="button"
                variant="ghost"
                size="sm"
                disabled={!uploadTemplateCode}
                onClick={handleDownloadSample}
              >
                <Download className="h-3.5 w-3.5" />
                <span>下载示例 CSV</span>
              </Button>
            </div>
            <NativeSelect
              value={uploadTemplateCode}
              onChange={(e) => setUploadTemplateCode(e.target.value)}
              className="w-full font-telemetry"
            >
              {allTemplates.map((tpl) => {
                const disabled = tpl.channelType !== 'SMS' || tpl.status !== 1
                const suffix =
                  tpl.channelType !== 'SMS'
                    ? ' [仅支持 SMS]'
                    : tpl.status !== 1
                      ? ' [已停用]'
                      : ` (P${tpl.priority})`
                return (
                  <option key={tpl.templateCode} value={tpl.templateCode} disabled={disabled}>
                    {tpl.templateCode}
                    {suffix}
                  </option>
                )
              })}
            </NativeSelect>
            <p className="mt-1 text-[11px] text-[#64748B]">
              遵循后端规则：人群包群发仅允许选择已启用状态的 SMS 模板，固定投递至低优短信队列（MSG_SMS_LOW_TOPIC）。
            </p>
            {activeUploadTemplate && (
              <div className="mt-2 rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9] px-3 py-2 text-[12px] text-[#475569]">
                <div>正文：{activeUploadTemplate.content}</div>
                {activeUploadTemplate.placeholders.length > 0 && (
                  <div className="mt-1 font-telemetry text-[11px] text-[#64748B]">
                    必需列：receiver, {activeUploadTemplate.placeholders.join(', ')}
                  </div>
                )}
              </div>
            )}
          </div>

          {/* Drag & Drop File Upload */}
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
              上传人群包文件（.csv / .txt，UTF-8，上限 100MB）
            </label>
            <div
              onDragOver={(e) => {
                e.preventDefault()
                setDragActive(true)
              }}
              onDragLeave={() => setDragActive(false)}
              onDrop={(e) => {
                e.preventDefault()
                setDragActive(false)
                handleFilePick(e.dataTransfer.files[0])
              }}
              onClick={() => fileInputRef.current?.click()}
              className={cn(
                'flex flex-col items-center justify-center rounded-[6px] border border-dashed px-4 py-7 text-center transition-colors cursor-pointer',
                dragActive
                  ? 'border-[#1D4ED8] bg-[#EFF6FF]'
                  : 'border-[#CBD2DC] bg-[#F6F7F9] hover:border-[#94A3B8] hover:bg-[#F1F3F6]'
              )}
            >
              <input
                ref={fileInputRef}
                type="file"
                accept=".csv,.txt,text/csv,text/plain"
                className="hidden"
                onChange={(e) => handleFilePick(e.target.files?.[0])}
              />
              <FileSpreadsheet className="h-6 w-6 text-[#1D4ED8]" />
              {selectedFile ? (
                <div className="mt-2">
                  <div className="font-telemetry text-[13px] font-semibold text-[#0F172A]">
                    {selectedFile.name}
                  </div>
                  <div className="mt-0.5 font-telemetry text-[11px] text-[#64748B]">
                    {(selectedFile.size / 1024).toFixed(1)} KB · 点击重新选择文件
                  </div>
                </div>
              ) : (
                <div className="mt-2">
                  <div className="text-[13px] font-medium text-[#0F172A]">
                    拖放文件到此处，或点击选择本地文件
                  </div>
                  <div className="mt-1 text-[11px] text-[#64748B]">
                    兼容「带表头 receiver,code」与「无表头 13800138000,code=1234」双模式；浏览器仅采样前 10KB 预检
                  </div>
                </div>
              )}
            </div>
          </div>

          {/* Local 10KB lightweight preview */}
          {preview && (
            <div className="rounded-[6px] border border-[#E2E6EC] bg-white">
              <div className="flex items-center justify-between border-b border-[#E2E6EC] bg-[#F6F7F9] px-3 py-2 text-[12px]">
                <span className="font-semibold text-[#0F172A]">
                  前 {preview.rows.length} 行格式预检（
                  {preview.mode === 'HEADER'
                    ? '带表头 CSV 模式'
                    : preview.mode === 'KEY_VALUE'
                      ? '无表头 key=value 模式'
                      : '空文件'}
                  ）
                </span>
                {preview.truncatedBytes && (
                  <span className="font-telemetry text-[11px] text-[#64748B]">已截取前 10KB</span>
                )}
              </div>
              {preview.rows.length > 0 ? (
                <div className="max-h-[220px] overflow-y-auto divide-y divide-[#E2E6EC] text-[12px]">
                  {preview.rows.map((row) => (
                    <div
                      key={row.lineNo}
                      className={cn(
                        'flex items-center justify-between gap-2 px-3 py-1.5',
                        !row.valid && 'bg-[#FEF2F2]'
                      )}
                    >
                      <div className="min-w-0 truncate font-telemetry">
                        <span className="mr-2 text-[#64748B]">L{row.lineNo}</span>
                        <span className="text-[#0F172A]">{row.raw}</span>
                      </div>
                      <span
                        className={cn(
                          'shrink-0 text-[11px] font-medium',
                          row.valid ? 'text-[#059669]' : 'text-[#DC2626]'
                        )}
                      >
                        {row.valid ? '格式通过' : row.reason}
                      </span>
                    </div>
                  ))}
                </div>
              ) : (
                <div className="px-3 py-4 text-center text-[12px] text-[#DC2626]">
                  未解析到任何有效数据行
                </div>
              )}
            </div>
          )}
        </div>
      </InspectorDrawer>

      {/* Dual-Stage Task Inspector Drawer */}
      <InspectorDrawer
        open={Boolean(selectedTaskId)}
        onOpenChange={closeDetail}
        widthClass="w-full max-w-[560px]"
        title={
          <span className="font-telemetry">{detailTask?.taskId ?? selectedTaskId}</span>
        }
        subtitle={
          detailTask ? (
            <span>
              模板 {detailTask.templateCode} ·{' '}
              {detailTask.status === 'RUNNING' || detailTask.inFlightCount > 0
                ? '1.5s 实时追踪双阶段收敛'
                : '下游投递已收敛'}
            </span>
          ) : undefined
        }
        footer={
          detailTask && (
            <>
              <Button
                variant="secondary"
                onClick={() =>
                  navigate(`/messages?taskIdPrefix=${encodeURIComponent(detailTask.taskId)}`)
                }
              >
                <ExternalLink className="h-3.5 w-3.5" />
                <span>查看本任务全部流水</span>
              </Button>
              {detailTask.canCancel && (
                <Button variant="danger" onClick={() => setCancelTarget(detailTask)}>
                  <AlertOctagon className="h-3.5 w-3.5" />
                  <span>执行秒级撤回</span>
                </Button>
              )}
            </>
          )
        }
      >
        {detailTask ? (
          <div className="space-y-4">
            {/* Header status row */}
            <div className="flex flex-wrap items-center justify-between gap-2 rounded-[6px] border border-[#E2E6EC] bg-[#F6F7F9] px-3.5 py-2.5">
              <div className="flex items-center gap-2">
                <BatchStatusBadge status={detailTask.status} />
                <span className="font-telemetry text-[12px] text-[#475569]">
                  {detailTask.fileName || '未记录文件名'}
                </span>
              </div>
              <div className="flex items-center gap-1 font-telemetry text-[12px] text-[#64748B]">
                <span>{detailTask.taskId}</span>
                <CopyButton value={detailTask.taskId} />
              </div>
            </div>

            {lastCancelReceipt && lastCancelReceipt.taskId === detailTask.taskId && (
              <div className="rounded-[6px] border border-[#FDE68A] bg-[#FFFBEB] px-3.5 py-2.5 text-[12px] text-[#92400E]">
                <div className="font-semibold">
                  秒级撤回回执（耗时 {lastCancelReceipt.elapsedMs}ms）
                </div>
                <div className="mt-0.5">
                  Redis 撤回标记已生效 · RocketMQ 全集群广播：
                  {lastCancelReceipt.broadcastSent ? '已送达广播成功' : '广播降级，依赖短缓存兜底'}
                  {lastCancelReceipt.alreadyCancelled ? '（幂等重复撤回）' : ''}
                </div>
              </div>
            )}

            {detailTask.failReason && (
              <div className="rounded-[6px] border border-[#FECACA] bg-[#FEF2F2] px-3.5 py-2.5 text-[12px] text-[#B91C1C]">
                任务异常原因：{detailTask.failReason}
              </div>
            )}

            {/* Stage 1: Streaming Enqueue */}
            <div className="rounded-[6px] border border-[#E2E6EC] bg-white">
              <div className="border-b border-[#E2E6EC] bg-[#F6F7F9] px-3.5 py-2 text-[12px] font-semibold text-[#0F172A]">
                阶段一 · 流式分片入队（Redis 实时进度 + msg_batch_task）
              </div>
              <div className="grid grid-cols-3 divide-x divide-y divide-[#E2E6EC]">
                <MiniStat label="文件总行数" value={formatNumber(detailTask.totalLines)} />
                <MiniStat label="校验有效数" value={formatNumber(detailTask.validCount)} tone="ok" />
                <MiniStat
                  label="格式/风控非法"
                  value={formatNumber(detailTask.invalidCount)}
                  tone={detailTask.invalidCount > 0 ? 'warn' : undefined}
                />
                <MiniStat
                  label="黑名单过滤"
                  value={formatNumber(detailTask.blacklistedCount)}
                  tone={detailTask.blacklistedCount > 0 ? 'warn' : undefined}
                />
                <MiniStat label="已入队分片数" value={`${detailTask.dispatchedBatches} 片`} />
                <MiniStat
                  label="已入队总条目"
                  value={formatNumber(detailTask.dispatchedItems)}
                  tone="info"
                />
              </div>
            </div>

            {/* Stage 2: Downstream Delivery Convergence + Conservation Check */}
            <div className="rounded-[6px] border border-[#E2E6EC] bg-white p-3.5">
              <div className="mb-2.5 flex items-center justify-between">
                <span className="text-[12px] font-semibold text-[#0F172A]">
                  阶段二 · 下游投递收敛守恒核对
                </span>
                <span className="font-telemetry text-[11px] text-[#64748B]">
                  biz_id 前缀 {detailTask.taskId}_*
                </span>
              </div>

              <ConvergenceBar task={detailTask} />

              <div className="mt-3 grid grid-cols-2 gap-2 text-[12px]">
                <div className="flex items-center justify-between rounded-[4px] border border-[#A7F3D0] bg-[#ECFDF5] px-2.5 py-1.5">
                  <span className="text-[#047857]">30 已送达</span>
                  <span className="font-telemetry font-semibold text-[#047857]">
                    {formatNumber(detailTask.deliveredCount)}
                  </span>
                </div>
                <div className="flex items-center justify-between rounded-[4px] border border-[#FDE68A] bg-[#FFFBEB] px-2.5 py-1.5">
                  <span className="text-[#B45309]">40 群发撤回拦截</span>
                  <span className="font-telemetry font-semibold text-[#B45309]">
                    {formatNumber(detailTask.cancelledFailedCount)}
                  </span>
                </div>
                <div className="flex items-center justify-between rounded-[4px] border border-[#FECACA] bg-[#FEF2F2] px-2.5 py-1.5">
                  <span className="text-[#B91C1C]">40 其他失败</span>
                  <span className="font-telemetry font-semibold text-[#B91C1C]">
                    {formatNumber(detailTask.otherFailedCount)}
                  </span>
                </div>
                <div className="flex items-center justify-between rounded-[4px] border border-[#BAE6FD] bg-[#F0F9FF] px-2.5 py-1.5">
                  <span className="text-[#0369A1]">
                    在途 / 待收敛 (含45:{detailTask.unknownCount})
                  </span>
                  <span className="font-telemetry font-semibold text-[#0369A1]">
                    {formatNumber(detailTask.inFlightCount)}
                  </span>
                </div>
              </div>
            </div>

            {/* Timestamps */}
            <div className="grid grid-cols-2 gap-2 text-[12px]">
              <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9] px-3 py-2">
                <div className="text-[11px] text-[#64748B]">创建时间</div>
                <div className="mt-0.5 font-telemetry text-[#0F172A]">
                  {formatDateTime(detailTask.createTime)}
                </div>
              </div>
              <div className="rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9] px-3 py-2">
                <div className="text-[11px] text-[#64748B]">首次撤回时间</div>
                <div className="mt-0.5 font-telemetry text-[#0F172A]">
                  {formatDateTime(detailTask.cancelledAt)}
                </div>
              </div>
            </div>
          </div>
        ) : (
          <div className="py-12 text-center text-[13px] text-[#64748B]">正在读取任务双阶段详情...</div>
        )}
      </InspectorDrawer>

      {/* High-Risk Kill-Switch Confirm Modal */}
      <ConfirmDialog
        open={Boolean(cancelTarget)}
        onOpenChange={(open) => {
          if (!open) setCancelTarget(null)
        }}
        title="确认执行群发任务秒级撤回（Kill-Switch）？"
        description={
          cancelTarget ? (
            <div className="space-y-2">
              <p>
                即将向全集群广播中止任务{' '}
                <span className="font-telemetry font-semibold text-[#0F172A]">
                  {cancelTarget.taskId}
                </span>
                （模板 <span className="font-telemetry">{cancelTarget.templateCode}</span>）。
              </p>
              <p>
                执行后将立即写入 Redis 撤回标志并经 RocketMQ 广播刷新所有消费节点 Caffeine 本地缓存：
                尚未投递的剩余分片与消费前未发出的在途消息（当前约{' '}
                <span className="font-telemetry font-semibold text-[#DC2626]">
                  {formatNumber(cancelTarget.inFlightCount)}
                </span>{' '}
                条）将即时停发并记录为「群发任务已撤回」。已送达用户的短信不可追回。
              </p>
            </div>
          ) : null
        }
        confirmLabel="确认秒级撤回"
        loading={cancelMutation.isPending}
        onConfirm={() => {
          if (cancelTarget) cancelMutation.mutate(cancelTarget.taskId)
        }}
      />
    </div>
  )
}

function ConvergenceBar({ task, compact = false }: { task: AdminBatchTask; compact?: boolean }) {
  const denom = Math.max(
    1,
    task.dispatchedItems,
    task.deliveredCount + task.cancelledFailedCount + task.otherFailedCount + task.inFlightCount
  )
  const pDelivered = (task.deliveredCount / denom) * 100
  const pCancelled = (task.cancelledFailedCount / denom) * 100
  const pFailed = (task.otherFailedCount / denom) * 100
  const pInFlight = (task.inFlightCount / denom) * 100
  const sum =
    task.deliveredCount + task.cancelledFailedCount + task.otherFailedCount + task.inFlightCount

  return (
    <div>
      <div className="flex h-2 w-full overflow-hidden rounded-[2px] bg-[#F1F3F6]">
        {pDelivered > 0 && (
          <div
            style={{ width: `${pDelivered}%` }}
            className="bg-[#059669]"
            title={`已送达: ${task.deliveredCount}`}
          />
        )}
        {pCancelled > 0 && (
          <div
            style={{ width: `${pCancelled}%` }}
            className="bg-[#D97706]"
            title={`撤回拦截: ${task.cancelledFailedCount}`}
          />
        )}
        {pFailed > 0 && (
          <div
            style={{ width: `${pFailed}%` }}
            className="bg-[#DC2626]"
            title={`其他失败: ${task.otherFailedCount}`}
          />
        )}
        {pInFlight > 0 && (
          <div
            style={{ width: `${pInFlight}%` }}
            className="bg-[#0284C7]"
            title={`在途/待对账: ${task.inFlightCount}`}
          />
        )}
      </div>
      <div
        className={cn(
          'mt-1 flex items-center justify-between font-telemetry text-[11px] text-[#64748B]',
          compact && 'text-[10.5px]'
        )}
      >
        <span>
          达 {task.deliveredCount} · 撤 {task.cancelledFailedCount} · 败 {task.otherFailedCount} ·
          途 {task.inFlightCount}
        </span>
        {!compact && (
          <span className="font-semibold text-[#0F172A]">
            守恒 {formatNumber(sum)} / {formatNumber(task.dispatchedItems)}
          </span>
        )}
      </div>
    </div>
  )
}

function MiniStat({
  label,
  value,
  tone,
}: {
  label: string
  value: string
  tone?: 'ok' | 'warn' | 'info'
}) {
  return (
    <div className="px-3 py-2.5">
      <div className="text-[11px] text-[#64748B]">{label}</div>
      <div
        className={cn(
          'mt-0.5 font-telemetry text-[15px] font-semibold',
          tone === 'ok'
            ? 'text-[#059669]'
            : tone === 'warn'
              ? 'text-[#D97706]'
              : tone === 'info'
                ? 'text-[#0284C7]'
                : 'text-[#0F172A]'
        )}
      >
        {value}
      </div>
    </div>
  )
}
