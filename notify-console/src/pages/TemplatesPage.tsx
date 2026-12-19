import { useEffect, useMemo, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useForm } from 'react-hook-form'
import { z } from 'zod'
import { zodResolver } from '@hookform/resolvers/zod'
import { AlertTriangle, Mail, MessageSquare, Plus, Search, Send } from 'lucide-react'
import { toast } from 'sonner'
import { adminApi } from '@/lib/api'
import { useAuth } from '@/lib/auth'
import { cn } from '@/lib/cn'
import {
  estimateSmsSegments,
  extractPlaceholders,
  formatDateTime,
  maxSmsCharsForSegments,
  renderTemplatePreview,
} from '@/lib/format'
import type { AdminTemplate, ChannelType } from '@/lib/types'
import { Button } from '@/components/ui/button'
import { Input, NativeSelect, Textarea } from '@/components/ui/input'
import { InspectorDrawer } from '@/components/ui/inspector-drawer'
import { ChannelTag, PriorityTag } from '@/components/telemetry/StatusBadge'

const templateSchema = z.object({
  templateCode: z
    .string()
    .trim()
    .min(1, '模板编码不能为空')
    .max(64, '模板编码不超过 64 字符')
    .regex(/^[A-Za-z0-9_-]+$/, '仅支持字母、数字、下划线与连字符'),
  channelType: z.enum(['SMS', 'EMAIL']),
  priority: z.union([z.literal(1), z.literal(2)]),
  ttlSeconds: z.string().optional(),
  status: z.union([z.literal(0), z.literal(1)]),
  content: z.string().trim().min(1, '模板正文不能为空').max(512, '模板正文上限 512 字符'),
})

type TemplateFormValues = z.infer<typeof templateSchema>

export function TemplatesPage() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const { capabilities } = useAuth()

  const [channelFilter, setChannelFilter] = useState('')
  const [priorityFilter, setPriorityFilter] = useState('')
  const [statusFilter, setStatusFilter] = useState('')
  const [keyword, setKeyword] = useState('')
  const [page, setPage] = useState(1)

  const [drawerOpen, setDrawerOpen] = useState(false)
  const [editing, setEditing] = useState<AdminTemplate | null>(null)
  const [sampleValues, setSampleValues] = useState<Record<string, string>>({})

  const { data: pageData, isLoading } = useQuery({
    queryKey: ['admin-templates', channelFilter, priorityFilter, statusFilter, keyword, page],
    queryFn: () =>
      adminApi.listTemplates({
        channelType: channelFilter || undefined,
        priority: priorityFilter || undefined,
        status: statusFilter || undefined,
        keyword: keyword.trim() || undefined,
        page,
        size: 20,
      }),
  })

  const { data: riskRules } = useQuery({
    queryKey: ['admin-risk-rules'],
    queryFn: () => adminApi.getRiskRules(),
    staleTime: 60000,
  })

  const maxSmsSegments = riskRules?.maxSmsSegments ?? capabilities?.maxSmsSegments ?? 3
  const maxSmsChars = maxSmsCharsForSegments(maxSmsSegments)
  const sensitiveWords = riskRules?.sensitiveWords ?? []

  const form = useForm<TemplateFormValues>({
    resolver: zodResolver(templateSchema),
    defaultValues: {
      templateCode: '',
      channelType: 'SMS',
      priority: 1,
      ttlSeconds: '',
      status: 1,
      content: '',
    },
  })

  const watchChannel = form.watch('channelType')
  const watchPriority = form.watch('priority')
  const watchContent = form.watch('content')

  const placeholders = useMemo(() => extractPlaceholders(watchContent || ''), [watchContent])

  useEffect(() => {
    setSampleValues((prev) => {
      const next: Record<string, string> = {}
      for (const key of placeholders) {
        if (prev[key] !== undefined) {
          next[key] = prev[key]
        } else if (key.toLowerCase().includes('code') || key.toLowerCase().includes('otp')) {
          next[key] = '668899'
        } else if (key.toLowerCase().includes('name')) {
          next[key] = '张明'
        } else {
          next[key] = `示例_${key}`
        }
      }
      return next
    })
  }, [placeholders])

  const renderedPreview = useMemo(
    () => renderTemplatePreview(watchContent || '', sampleValues),
    [watchContent, sampleValues]
  )

  const smsSegments = useMemo(
    () => (watchChannel === 'SMS' ? estimateSmsSegments(renderedPreview) : 0),
    [watchChannel, renderedPreview]
  )
  const exceedsBilling = watchChannel === 'SMS' && smsSegments > maxSmsSegments

  const sensitiveHits = useMemo(() => {
    if (!sensitiveWords.length) return []
    const text = renderedPreview || watchContent || ''
    return sensitiveWords.filter((w) => w && text.includes(w))
  }, [sensitiveWords, renderedPreview, watchContent])

  const openCreate = () => {
    setEditing(null)
    form.reset({
      templateCode: '',
      channelType: 'SMS',
      priority: 1,
      ttlSeconds: '',
      status: 1,
      content: '',
    })
    setDrawerOpen(true)
  }

  const openEdit = (tpl: AdminTemplate) => {
    setEditing(tpl)
    form.reset({
      templateCode: tpl.templateCode,
      channelType: tpl.channelType,
      priority: tpl.priority,
      ttlSeconds: tpl.ttlSeconds !== null ? String(tpl.ttlSeconds) : '',
      status: tpl.status,
      content: tpl.content,
    })
    setDrawerOpen(true)
  }

  const saveMutation = useMutation({
    mutationFn: async (values: TemplateFormValues) => {
      const ttlParsed =
        values.ttlSeconds && values.ttlSeconds.trim() !== ''
          ? Number.parseInt(values.ttlSeconds.trim(), 10)
          : null
      if (ttlParsed !== null && (!Number.isFinite(ttlParsed) || ttlParsed < 1)) {
        throw new Error('有效发送时长 TTL 必须为大于 0 的整数秒')
      }

      if (editing) {
        return adminApi.updateTemplate(editing.templateCode, {
          channelType: values.channelType,
          priority: values.priority,
          ttlSeconds: ttlParsed,
          status: values.status,
          content: values.content,
        })
      }
      return adminApi.createTemplate({
        templateCode: values.templateCode,
        channelType: values.channelType,
        priority: values.priority,
        ttlSeconds: ttlParsed,
        status: values.status,
        content: values.content,
      })
    },
    onSuccess: () => {
      toast.success(
        editing
          ? '模板已更新，并已向集群广播失效本地 L1 缓存'
          : '模板已创建，并已同步刷新多级模板缓存'
      )
      setDrawerOpen(false)
      void queryClient.invalidateQueries({ queryKey: ['admin-templates'] })
    },
    onError: (err) => {
      toast.error(err instanceof Error ? err.message : '保存模板失败')
    },
  })

  const toggleStatusMutation = useMutation({
    mutationFn: (tpl: AdminTemplate) =>
      adminApi.updateTemplate(tpl.templateCode, { status: tpl.status === 1 ? 0 : 1 }),
    onSuccess: (updated) => {
      toast.success(
        `模板 ${updated.templateCode} 已${updated.status === 1 ? '启用' : '停用'}，并已向集群广播失效本地 L1 缓存`
      )
      void queryClient.invalidateQueries({ queryKey: ['admin-templates'] })
    },
    onError: (err) => {
      toast.error(err instanceof Error ? err.message : '切换模板状态失败')
    },
  })

  const defaultTtlHint = useMemo(() => {
    if (watchChannel === 'EMAIL') {
      return `留空默认 ${capabilities?.emailDefaultTtlSeconds ?? 7200}s（邮件）`
    }
    return watchPriority === 1
      ? `留空默认 ${capabilities?.highPriorityDefaultTtlSeconds ?? 60}s（高优验证码过期即弃）`
      : `留空默认 ${capabilities?.lowPriorityDefaultTtlSeconds ?? 7200}s（低优营销短信）`
  }, [watchChannel, watchPriority, capabilities])

  return (
    <div className="mx-auto max-w-[1440px] space-y-4 p-4 lg:p-5">
      {/* Filter & Actions Bar */}
      <div className="panel-surface flex flex-wrap items-center justify-between gap-2.5 p-3">
        <div className="flex flex-wrap items-center gap-2">
          <div className="relative w-60">
            <Search className="pointer-events-none absolute left-2.5 top-2 h-4 w-4 text-[#64748B]" />
            <Input
              value={keyword}
              onChange={(e) => {
                setKeyword(e.target.value)
                setPage(1)
              }}
              placeholder="搜索模板编码或正文..."
              className="pl-8"
            />
          </div>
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
            value={priorityFilter}
            onChange={(e) => {
              setPriorityFilter(e.target.value)
              setPage(1)
            }}
            aria-label="筛选优先级"
          >
            <option value="">全部优先级</option>
            <option value="1">P1 高优</option>
            <option value="2">P2 低优</option>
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
            <option value="1">已启用</option>
            <option value="0">已停用</option>
          </NativeSelect>
        </div>

        <Button variant="primary" onClick={openCreate}>
          <Plus className="h-3.5 w-3.5" />
          <span>新建模板</span>
        </Button>
      </div>

      {/* High-Density Templates Table */}
      <div className="panel-surface overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left text-[13px]">
            <thead>
              <tr className="h-9 border-b border-[#E2E6EC] bg-[#F1F3F6] text-[12px] font-medium text-[#64748B]">
                <th className="px-3.5">模板编码</th>
                <th className="px-3">渠道</th>
                <th className="px-3">优先级</th>
                <th className="px-3">有效 TTL</th>
                <th className="px-3">模板正文与占位符</th>
                <th className="px-3">状态</th>
                <th className="px-3">更新时间</th>
                <th className="px-3.5 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[#E2E6EC]">
              {isLoading ? (
                <tr>
                  <td colSpan={8} className="px-4 py-10 text-center text-[#64748B]">
                    正在加载消息模板...
                  </td>
                </tr>
              ) : pageData && pageData.records.length > 0 ? (
                pageData.records.map((tpl) => (
                  <tr key={tpl.id} className="h-[42px] hover:bg-[#F6F7F9]">
                    <td className="px-3.5 font-telemetry font-medium text-[#0F172A] whitespace-nowrap">
                      {tpl.templateCode}
                    </td>
                    <td className="px-3 whitespace-nowrap">
                      <ChannelTag channelType={tpl.channelType} />
                    </td>
                    <td className="px-3 whitespace-nowrap">
                      <PriorityTag priority={tpl.priority} />
                    </td>
                    <td className="px-3 font-telemetry text-[12px] text-[#475569] whitespace-nowrap">
                      {tpl.ttlSeconds ? `${tpl.ttlSeconds}s` : '默认'}
                    </td>
                    <td className="max-w-[380px] px-3">
                      <div className="truncate text-[#0F172A]" title={tpl.content}>
                        {tpl.content}
                      </div>
                      {tpl.placeholders.length > 0 && (
                        <div className="mt-0.5 flex flex-wrap gap-1">
                          {tpl.placeholders.map((p) => (
                            <span
                              key={p}
                              className="rounded-[2px] border border-[#E2E6EC] bg-[#F1F3F6] px-1 font-telemetry text-[10px] text-[#475569]"
                            >
                              ${'{' + p + '}'}
                            </span>
                          ))}
                        </div>
                      )}
                    </td>
                    <td className="px-3 whitespace-nowrap">
                      <span
                        className={cn(
                          'inline-flex items-center gap-1 rounded-[2px] border px-1.5 py-0.5 text-[11px] font-medium',
                          tpl.status === 1
                            ? 'border-[#A7F3D0] bg-[#ECFDF5] text-[#047857]'
                            : 'border-[#E2E6EC] bg-[#F1F3F6] text-[#64748B]'
                        )}
                      >
                        <span
                          className={cn(
                            'h-1.5 w-1.5 rounded-full',
                            tpl.status === 1 ? 'bg-[#059669]' : 'bg-[#94A3B8]'
                          )}
                        />
                        {tpl.status === 1 ? '启用' : '停用'}
                      </span>
                    </td>
                    <td className="px-3 font-telemetry text-[12px] text-[#64748B] whitespace-nowrap">
                      {formatDateTime(tpl.updateTime)}
                    </td>
                    <td className="px-3.5 text-right whitespace-nowrap">
                      <div className="inline-flex items-center gap-1">
                        <Button variant="ghost" size="sm" onClick={() => openEdit(tpl)}>
                          编辑
                        </Button>
                        <Button
                          variant="ghost"
                          size="sm"
                          disabled={toggleStatusMutation.isPending}
                          onClick={() => toggleStatusMutation.mutate(tpl)}
                        >
                          {tpl.status === 1 ? '停用' : '启用'}
                        </Button>
                        <Button
                          variant="secondary"
                          size="sm"
                          disabled={tpl.status !== 1}
                          title={tpl.status !== 1 ? '停用模板无法直接调试发送' : '带此模板前往发信调试台'}
                          onClick={() =>
                            navigate(`/playground?templateCode=${encodeURIComponent(tpl.templateCode)}`)
                          }
                        >
                          <Send className="h-3 w-3" />
                          <span>去调试</span>
                        </Button>
                      </div>
                    </td>
                  </tr>
                ))
              ) : (
                <tr>
                  <td colSpan={8} className="px-4 py-12 text-center text-[#64748B]">
                    未找到匹配的消息模板，可点击右上角「新建模板」创建。
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        {/* Pagination footer */}
        {pageData && pageData.total > 0 && (
          <div className="flex items-center justify-between border-t border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2 text-[12px] text-[#64748B]">
            <span className="font-telemetry">
              共 {pageData.total} 个模板 · 第 {pageData.page} / {Math.max(1, pageData.pages)} 页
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

      {/* Create / Edit Template Drawer (560px) */}
      <InspectorDrawer
        open={drawerOpen}
        onOpenChange={setDrawerOpen}
        widthClass="w-full max-w-[560px]"
        title={editing ? `编辑模板 · ${editing.templateCode}` : '新建消息模板'}
        subtitle="保存后自动刷新 Redis L2 并经 MSG_TEMPLATE_REFRESH_TOPIC 广播失效全集群 Caffeine L1 缓存"
        footer={
          <>
            <Button variant="secondary" onClick={() => setDrawerOpen(false)}>
              取消
            </Button>
            <Button
              variant="primary"
              disabled={saveMutation.isPending}
              onClick={form.handleSubmit((vals) => saveMutation.mutate(vals))}
            >
              {saveMutation.isPending ? '正在保存...' : '保存并广播热更新'}
            </Button>
          </>
        }
      >
        <form className="space-y-4">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                模板编码 <span className="text-[#DC2626]">*</span>
              </label>
              <Input
                {...form.register('templateCode')}
                disabled={Boolean(editing)}
                placeholder="如 SMS_ORDER_PAID"
                className="font-telemetry"
              />
              {form.formState.errors.templateCode && (
                <p className="mt-1 text-[11px] text-[#DC2626]">
                  {form.formState.errors.templateCode.message}
                </p>
              )}
            </div>

            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">发送渠道</label>
              <NativeSelect
                value={watchChannel}
                onChange={(e) => form.setValue('channelType', e.target.value as ChannelType)}
                className="w-full"
              >
                <option value="SMS">SMS 短信</option>
                <option value="EMAIL">EMAIL 邮件</option>
              </NativeSelect>
            </div>

            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">优先级</label>
              <NativeSelect
                value={String(watchPriority)}
                onChange={(e) =>
                  form.setValue('priority', Number(e.target.value) as 1 | 2)
                }
                className="w-full"
              >
                <option value="1">P1 高优（验证码 / 核心通知）</option>
                <option value="2">P2 低优（营销活动 / 群发）</option>
              </NativeSelect>
            </div>

            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                有效发送时长 TTL（秒）
              </label>
              <Input
                {...form.register('ttlSeconds')}
                type="number"
                min={1}
                placeholder="留空使用渠道默认 TTL"
                className="font-telemetry"
              />
              <p className="mt-1 text-[11px] text-[#64748B]">{defaultTtlHint}</p>
            </div>
          </div>

          <div>
            <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">启用状态</label>
            <div className="inline-flex rounded-[4px] border border-[#CBD2DC] p-0.5">
              {[
                { val: 1 as const, label: '启用' },
                { val: 0 as const, label: '停用' },
              ].map((opt) => (
                <button
                  key={opt.val}
                  type="button"
                  onClick={() => form.setValue('status', opt.val)}
                  className={cn(
                    'h-7 rounded-[3px] px-3 text-[12px] font-medium cursor-pointer',
                    form.watch('status') === opt.val
                      ? 'bg-[#1D4ED8] text-white'
                      : 'text-[#475569] hover:bg-[#F1F3F6]'
                  )}
                >
                  {opt.label}
                </button>
              ))}
            </div>
          </div>

          <div>
            <div className="mb-1 flex items-center justify-between">
              <label className="text-[12px] font-medium text-[#0F172A]">
                模板正文（支持 {'${key}'} 占位符） <span className="text-[#DC2626]">*</span>
              </label>
              <span className="font-telemetry text-[11px] text-[#64748B]">
                {(watchContent || '').length} / 512
              </span>
            </div>
            <Textarea
              {...form.register('content')}
              rows={4}
              placeholder="例如：您的登录验证码是 ${code}，5分钟内有效。"
            />
            {form.formState.errors.content && (
              <p className="mt-1 text-[11px] text-[#DC2626]">
                {form.formState.errors.content.message}
              </p>
            )}
          </div>

          {/* Detected placeholders + sample inputs */}
          <div className="rounded-[6px] border border-[#E2E6EC] bg-[#F6F7F9] p-3">
            <div className="flex items-center justify-between">
              <span className="text-[12px] font-semibold text-[#0F172A]">
                自动解析占位符 ({placeholders.length})
              </span>
              <span className="text-[11px] text-[#64748B]">填入示例值以实时预估渲染后计费与风控</span>
            </div>
            {placeholders.length > 0 ? (
              <div className="mt-2.5 grid grid-cols-1 gap-2 sm:grid-cols-2">
                {placeholders.map((key) => (
                  <div key={key} className="flex items-center gap-2">
                    <span className="w-24 shrink-0 truncate rounded-[2px] border border-[#CBD2DC] bg-white px-1.5 py-1 font-telemetry text-[11px] text-[#0F172A]">
                      {key}
                    </span>
                    <Input
                      value={sampleValues[key] ?? ''}
                      onChange={(e) =>
                        setSampleValues((prev) => ({ ...prev, [key]: e.target.value }))
                      }
                      placeholder={`示例 ${key}`}
                      className="h-7 text-[12px]"
                    />
                  </div>
                ))}
              </div>
            ) : (
              <p className="mt-1.5 text-[12px] text-[#64748B]">
                当前正文未包含 {'${key}'} 动态变量。
              </p>
            )}
          </div>

          {/* SMS Billing Guardrail + Sensitive Word Check */}
          {watchChannel === 'SMS' && (
            <div
              className={cn(
                'rounded-[6px] border p-3',
                exceedsBilling
                  ? 'border-[#FCA5A5] bg-[#FEF2F2]'
                  : 'border-[#E2E6EC] bg-white'
              )}
            >
              <div className="flex items-center justify-between text-[12px]">
                <span className="font-medium text-[#0F172A]">短信计费分段护栏（70 / 67 规则）</span>
                <span
                  className={cn(
                    'font-telemetry font-semibold',
                    exceedsBilling ? 'text-[#DC2626]' : 'text-[#059669]'
                  )}
                >
                  {renderedPreview.length} 字 · 计费 {smsSegments} / {maxSmsSegments} 条
                </span>
              </div>
              <div className="relative mt-2 h-2 w-full overflow-hidden rounded-[2px] bg-[#F1F3F6]">
                <div
                  className={cn(
                    'h-full transition-all',
                    exceedsBilling
                      ? 'bg-[#DC2626]'
                      : smsSegments >= maxSmsSegments
                        ? 'bg-[#D97706]'
                        : 'bg-[#059669]'
                  )}
                  style={{
                    width: `${Math.min(100, (renderedPreview.length / maxSmsChars) * 100)}%`,
                  }}
                />
              </div>
              <div className="mt-1.5 flex items-center justify-between text-[11px] text-[#64748B]">
                <span>≤70 字按 1 条计费，超长按 67 字/条向上取整</span>
                <span className="font-telemetry text-[#B91C1C]">红线上限 {maxSmsChars} 字</span>
              </div>
              {exceedsBilling && (
                <div className="mt-2 flex items-center gap-1.5 text-[12px] font-medium text-[#B91C1C]">
                  <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                  <span>渲染后超出 {maxSmsSegments} 条上限，发信时将被责任链以 4010 拦截</span>
                </div>
              )}
            </div>
          )}

          {sensitiveHits.length > 0 && (
            <div className="flex items-start gap-2 rounded-[6px] border border-[#FCA5A5] bg-[#FEF2F2] p-3 text-[12px] text-[#B91C1C]">
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
              <div>
                <div className="font-semibold">检测到敏感词风险（发信将触发 4007 拦截）</div>
                <div className="mt-1 flex flex-wrap gap-1">
                  {sensitiveHits.map((w) => (
                    <span
                      key={w}
                      className="rounded-[2px] bg-[#DC2626] px-1.5 py-0.5 font-medium text-white"
                    >
                      {w}
                    </span>
                  ))}
                </div>
              </div>
            </div>
          )}

          {/* WYSIWYG Preview */}
          <div className="rounded-[6px] border border-[#E2E6EC] bg-[#F6F7F9] p-3.5">
            <div className="mb-2 flex items-center gap-1.5 text-[12px] font-semibold text-[#475569]">
              {watchChannel === 'SMS' ? (
                <>
                  <MessageSquare className="h-3.5 w-3.5 text-[#1D4ED8]" />
                  <span>短信终端渲染预览</span>
                </>
              ) : (
                <>
                  <Mail className="h-3.5 w-3.5 text-[#1D4ED8]" />
                  <span>邮件正文卡片预览</span>
                </>
              )}
            </div>

            {watchChannel === 'SMS' ? (
              <div className="max-w-[340px] rounded-[6px] rounded-tl-[2px] border border-[#CBD2DC] bg-white px-3.5 py-2.5 text-[13px] leading-5 text-[#0F172A]">
                <HighlightedText text={renderedPreview || '请输入模板正文以预览短信效果'} hits={sensitiveHits} />
              </div>
            ) : (
              <div className="rounded-[6px] border border-[#CBD2DC] bg-white">
                <div className="border-b border-[#E2E6EC] bg-[#F1F3F6]/70 px-3.5 py-2 text-[12px] text-[#475569]">
                  主题：<span className="font-medium text-[#0F172A]">{form.watch('templateCode') || '系统通知邮件'}</span>
                </div>
                <div className="px-3.5 py-3 text-[13px] leading-6 text-[#0F172A] whitespace-pre-wrap">
                  <HighlightedText text={renderedPreview || '请输入模板正文以预览邮件效果'} hits={sensitiveHits} />
                </div>
              </div>
            )}
          </div>
        </form>
      </InspectorDrawer>
    </div>
  )
}

function HighlightedText({ text, hits }: { text: string; hits: string[] }) {
  if (!hits.length || !text) return <>{text}</>
  const escaped = hits.map((h) => h.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
  const regex = new RegExp(`(${escaped.join('|')})`, 'g')
  const parts = text.split(regex)
  return (
    <>
      {parts.map((part, i) =>
        hits.includes(part) ? (
          <mark
            key={i}
            className="rounded-[2px] bg-[#FEE2E2] px-0.5 font-semibold text-[#B91C1C]"
          >
            {part}
          </mark>
        ) : (
          <span key={i}>{part}</span>
        )
      )}
    </>
  )
}
