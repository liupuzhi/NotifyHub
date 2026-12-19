import { useState } from 'react'
import * as Tabs from '@radix-ui/react-tabs'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { AlertCircle, CheckCircle2, Info, Plus, Search, ShieldAlert, Trash2 } from 'lucide-react'
import { toast } from 'sonner'
import { adminApi } from '@/lib/api'
import { cn } from '@/lib/cn'
import type { AdminRiskCheckResp, ChannelType } from '@/lib/types'
import { Button } from '@/components/ui/button'
import { Input, NativeSelect, Textarea } from '@/components/ui/input'

export function RiskGuardrailsPage() {
  const queryClient = useQueryClient()
  const [activeTab, setActiveTab] = useState<'blacklist' | 'guardrails'>('blacklist')

  // Blacklist state
  const [channel, setChannel] = useState<ChannelType>('SMS')
  const [keyword, setKeyword] = useState('')
  const [page, setPage] = useState(1)
  const [batchInput, setBatchInput] = useState('')

  // Online checker state
  const [checkChannel, setCheckChannel] = useState<ChannelType>('SMS')
  const [checkContent, setCheckContent] = useState('')
  const [checkResult, setCheckResult] = useState<AdminRiskCheckResp | null>(null)

  const { data: blacklistData, isLoading: loadingBlacklist } = useQuery({
    queryKey: ['admin-blacklist', channel, keyword, page],
    queryFn: () =>
      adminApi.listBlacklist({
        channelType: channel,
        keyword: keyword.trim() || undefined,
        page,
        size: 50,
      }),
  })

  const { data: riskRules } = useQuery({
    queryKey: ['admin-risk-rules'],
    queryFn: () => adminApi.getRiskRules(),
  })

  const batchAddMutation = useMutation({
    mutationFn: async () => {
      const items = batchInput
        .split(/[\n,;，；\s]+/)
        .map((s) => s.trim())
        .filter(Boolean)
      if (items.length === 0) throw new Error('请输入至少一个手机号或邮箱')
      if (items.length === 1) {
        const resp = await adminApi.addBlacklist(channel, items[0])
        return {
          addedCount: resp.changed ? 1 : 0,
          existedCount: resp.changed ? 0 : 1,
          invalidCount: 0,
          invalidReceivers: [] as string[],
        }
      }
      return adminApi.batchAddBlacklist(channel, items)
    },
    onSuccess: (res) => {
      if (res.invalidCount > 0) {
        toast.warning(
          `新增 ${res.addedCount} 条，已存在 ${res.existedCount} 条，格式非法跳过 ${res.invalidCount} 条（${res.invalidReceivers.slice(0, 3).join(', ')}）`
        )
      } else {
        toast.success(`已加入 ${channel} 黑名单：新增 ${res.addedCount} 条，已存在 ${res.existedCount} 条`)
      }
      setBatchInput('')
      void queryClient.invalidateQueries({ queryKey: ['admin-blacklist'] })
    },
    onError: (err) => {
      toast.error(err instanceof Error ? err.message : '拉黑操作失败')
    },
  })

  const removeMutation = useMutation({
    mutationFn: (receiver: string) => adminApi.removeBlacklist(channel, receiver),
    onSuccess: (resp) => {
      toast.success(`已将 ${resp.receiver} 从 ${resp.channelType} 黑名单解封`)
      void queryClient.invalidateQueries({ queryKey: ['admin-blacklist'] })
    },
    onError: (err) => {
      toast.error(err instanceof Error ? err.message : '解封失败')
    },
  })

  const riskCheckMutation = useMutation({
    mutationFn: () => adminApi.checkRisk(checkContent, checkChannel),
    onSuccess: (res) => setCheckResult(res),
    onError: (err) => toast.error(err instanceof Error ? err.message : '风控试测失败'),
  })

  const skipHighPriority =
    blacklistData?.skipHighPriority ?? riskRules?.blacklistSkipHighPriority ?? true

  return (
    <div className="mx-auto max-w-[1440px] space-y-4 p-4 lg:p-5">
      <Tabs.Root
        value={activeTab}
        onValueChange={(v) => setActiveTab(v as 'blacklist' | 'guardrails')}
      >
        <Tabs.List className="inline-flex rounded-[4px] border border-[#CBD2DC] bg-white p-0.5">
          <Tabs.Trigger
            value="blacklist"
            className={cn(
              'h-8 rounded-[3px] px-4 text-[13px] font-medium transition-colors cursor-pointer',
              activeTab === 'blacklist'
                ? 'bg-[#1D4ED8] text-white'
                : 'text-[#475569] hover:bg-[#F1F3F6]'
            )}
          >
            渠道拒收黑名单
          </Tabs.Trigger>
          <Tabs.Trigger
            value="guardrails"
            className={cn(
              'h-8 rounded-[3px] px-4 text-[13px] font-medium transition-colors cursor-pointer',
              activeTab === 'guardrails'
                ? 'bg-[#1D4ED8] text-white'
                : 'text-[#475569] hover:bg-[#F1F3F6]'
            )}
          >
            敏感词词库与计费护栏试测
          </Tabs.Trigger>
        </Tabs.List>

        {/* Tab 1: Channel Blacklist */}
        <Tabs.Content value="blacklist" className="mt-4 space-y-4 focus:outline-none">
          {/* Policy disclosure strip */}
          <div className="flex items-start gap-2.5 rounded-[6px] border border-[#BAE6FD] bg-[#F0F9FF] px-4 py-2.5 text-[13px] text-[#0369A1]">
            <Info className="mt-0.5 h-4 w-4 shrink-0" />
            <div>
              {skipHighPriority ? (
                <>
                  当前策略{' '}
                  <span className="font-telemetry font-semibold">
                    blacklist.skip-high-priority=true
                  </span>
                  ：高优验证码（P1）默认跳过黑名单拦截，黑名单仅对低优营销消息（P2）生效（拦截码{' '}
                  <span className="font-telemetry font-semibold">4006</span>）。
                </>
              ) : (
                <>
                  当前策略{' '}
                  <span className="font-telemetry font-semibold">
                    blacklist.skip-high-priority=false
                  </span>
                  ：高优与低优消息均受渠道黑名单拦截。
                </>
              )}
            </div>
          </div>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
            {/* Left: Blacklist table */}
            <section className="panel-surface overflow-hidden lg:col-span-8">
              <div className="flex flex-wrap items-center justify-between gap-2.5 border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
                <div className="flex items-center gap-2">
                  <div className="inline-flex rounded-[4px] border border-[#CBD2DC] bg-white p-0.5">
                    {(['SMS', 'EMAIL'] as const).map((ch) => (
                      <button
                        key={ch}
                        type="button"
                        onClick={() => {
                          setChannel(ch)
                          setPage(1)
                        }}
                        className={cn(
                          'h-6 rounded-[3px] px-2.5 font-telemetry text-[12px] font-medium cursor-pointer',
                          channel === ch
                            ? 'bg-[#0F172A] text-white'
                            : 'text-[#475569] hover:bg-[#F1F3F6]'
                        )}
                      >
                        {ch}
                      </button>
                    ))}
                  </div>
                  <span className="font-telemetry text-[12px] text-[#64748B]">
                    Redis Set 共 {blacklistData?.totalInChannel ?? 0} 条
                  </span>
                </div>

                <div className="relative w-56">
                  <Search className="pointer-events-none absolute left-2.5 top-2 h-3.5 w-3.5 text-[#64748B]" />
                  <Input
                    value={keyword}
                    onChange={(e) => {
                      setKeyword(e.target.value)
                      setPage(1)
                    }}
                    placeholder="检索已拉黑接收人..."
                    className="pl-7 font-telemetry text-[12px]"
                  />
                </div>
              </div>

              <div className="overflow-x-auto">
                <table className="w-full border-collapse text-left text-[13px]">
                  <thead>
                    <tr className="h-9 border-b border-[#E2E6EC] bg-[#F1F3F6] text-[12px] font-medium text-[#64748B]">
                      <th className="px-4">渠道</th>
                      <th className="px-4">已拉黑接收人</th>
                      <th className="px-4 text-right">操作</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#E2E6EC]">
                    {loadingBlacklist ? (
                      <tr>
                        <td colSpan={3} className="px-4 py-10 text-center text-[#64748B]">
                          正在读取 Redis 渠道黑名单...
                        </td>
                      </tr>
                    ) : blacklistData && blacklistData.records.length > 0 ? (
                      blacklistData.records.map((receiver) => (
                        <tr key={receiver} className="h-[38px] hover:bg-[#F6F7F9]">
                          <td className="px-4 font-telemetry text-[12px] text-[#475569]">
                            {channel}
                          </td>
                          <td className="px-4 font-telemetry text-[13px] font-medium text-[#0F172A]">
                            {receiver}
                          </td>
                          <td className="px-4 text-right">
                            <Button
                              variant="ghost"
                              size="sm"
                              disabled={removeMutation.isPending}
                              onClick={() => removeMutation.mutate(receiver)}
                              className="text-[#DC2626] hover:bg-[#FEF2F2] hover:text-[#B91C1C]"
                            >
                              <Trash2 className="h-3.5 w-3.5" />
                              <span>解封</span>
                            </Button>
                          </td>
                        </tr>
                      ))
                    ) : (
                      <tr>
                        <td colSpan={3} className="px-4 py-12 text-center text-[#64748B]">
                          {channel} 渠道当前无匹配黑名单记录。
                        </td>
                      </tr>
                    )}
                  </tbody>
                </table>
              </div>

              {blacklistData && blacklistData.total > blacklistData.size && (
                <div className="flex items-center justify-between border-t border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2 text-[12px] text-[#64748B]">
                  <span className="font-telemetry">
                    匹配 {blacklistData.total} 条 · 第 {blacklistData.page} / {blacklistData.pages} 页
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
                      disabled={page >= blacklistData.pages}
                      onClick={() => setPage((p) => p + 1)}
                    >
                      下一页
                    </Button>
                  </div>
                </div>
              )}
            </section>

            {/* Right: Single / Batch Add Panel */}
            <section className="panel-surface lg:col-span-4">
              <div className="border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
                <h2 className="text-[14px] font-semibold text-[#0F172A]">
                  新增 {channel} 黑名单（支持批量）
                </h2>
              </div>
              <div className="space-y-3 p-4">
                <p className="text-[12px] text-[#64748B]">
                  每行输入一个{channel === 'SMS' ? '中国大陆手机号' : '邮箱地址'}
                  （也支持逗号分隔，单次上限 500 条），写入 Redis Set{' '}
                  <span className="font-telemetry">notify:blacklist:{channel}</span> 即刻生效。
                </p>
                <Textarea
                  rows={6}
                  value={batchInput}
                  onChange={(e) => setBatchInput(e.target.value)}
                  placeholder={
                    channel === 'SMS'
                      ? '13800138001\n13800138002'
                      : 'blocked1@example.com\nblocked2@example.com'
                  }
                  className="font-telemetry text-[12px]"
                />
                <Button
                  variant="primary"
                  className="w-full"
                  disabled={batchAddMutation.isPending || !batchInput.trim()}
                  onClick={() => batchAddMutation.mutate()}
                >
                  <Plus className="h-3.5 w-3.5" />
                  <span>{batchAddMutation.isPending ? '正在写入...' : `加入 ${channel} 黑名单`}</span>
                </Button>
              </div>
            </section>
          </div>
        </Tabs.Content>

        {/* Tab 2: Readonly DFA Words + Online Risk & Billing Checker */}
        <Tabs.Content value="guardrails" className="mt-4 space-y-4 focus:outline-none">
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
            {/* Left: Readonly DFA Rules & Billing Parameters */}
            <section className="panel-surface space-y-4 p-4 lg:col-span-5">
              <div>
                <h2 className="text-[14px] font-semibold text-[#0F172A]">
                  短信拆分计费护栏（SmsBillingCalculator）
                </h2>
                <div className="mt-2.5 grid grid-cols-3 divide-x divide-[#E2E6EC] rounded-[4px] border border-[#E2E6EC] bg-[#F6F7F9]">
                  <div className="px-3 py-2">
                    <div className="text-[11px] text-[#64748B]">单条阈值</div>
                    <div className="mt-0.5 font-telemetry text-[15px] font-semibold text-[#0F172A]">
                      ≤ {riskRules?.singleSegmentMaxLength ?? 70} 字
                    </div>
                  </div>
                  <div className="px-3 py-2">
                    <div className="text-[11px] text-[#64748B]">长短信分段</div>
                    <div className="mt-0.5 font-telemetry text-[15px] font-semibold text-[#0F172A]">
                      {riskRules?.multiSegmentUnitLength ?? 67} 字/条
                    </div>
                  </div>
                  <div className="px-3 py-2">
                    <div className="text-[11px] text-[#64748B]">拦截红线</div>
                    <div className="mt-0.5 font-telemetry text-[15px] font-semibold text-[#DC2626]">
                      {riskRules?.maxSmsSegments ?? 3} 条 ({riskRules?.maxSmsLength ?? 201}字)
                    </div>
                  </div>
                </div>
              </div>

              <div className="border-t border-[#E2E6EC] pt-4">
                <div className="flex items-center justify-between">
                  <h2 className="text-[14px] font-semibold text-[#0F172A]">
                    已加载 DFA 敏感词库（只读）
                  </h2>
                  <span className="font-telemetry text-[12px] text-[#64748B]">
                    共 {riskRules?.sensitiveWords.length ?? 0} 个词条
                  </span>
                </div>
                <p className="mt-1 text-[12px] text-[#64748B]">
                  来源 <span className="font-telemetry">classpath:sensitive-words.txt</span>
                  ，启动时构建内存前缀树；发信命中任一词即触发{' '}
                  <span className="font-telemetry font-semibold">4007</span> 拦截并释放防重键。
                </p>
                <div className="mt-3 flex flex-wrap gap-1.5">
                  {(riskRules?.sensitiveWords ?? []).map((word) => (
                    <span
                      key={word}
                      className="rounded-[2px] border border-[#E2E6EC] bg-[#F1F3F6] px-2 py-0.5 text-[12px] font-medium text-[#0F172A]"
                    >
                      {word}
                    </span>
                  ))}
                </div>
              </div>
            </section>

            {/* Right: Online Content Checker */}
            <section className="panel-surface lg:col-span-7">
              <div className="border-b border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
                <h2 className="text-[14px] font-semibold text-[#0F172A]">在线文案风控与计费试测</h2>
                <p className="mt-0.5 text-[12px] text-[#64748B]">
                  直连后端 <span className="font-telemetry">POST /api/v1/admin/risk/check</span>
                  ，与入口责任链 100% 同口径校验
                </p>
              </div>
              <div className="space-y-3.5 p-4">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2">
                    <label className="text-[12px] font-medium text-[#0F172A]">模拟渠道</label>
                    <NativeSelect
                      value={checkChannel}
                      onChange={(e) => setCheckChannel(e.target.value as ChannelType)}
                    >
                      <option value="SMS">SMS 短信（校验敏感词 + 计费条数）</option>
                      <option value="EMAIL">EMAIL 邮件（仅校验敏感词）</option>
                    </NativeSelect>
                  </div>
                  <span className="font-telemetry text-[12px] text-[#64748B]">
                    当前 {checkContent.length} 字符
                  </span>
                </div>

                <Textarea
                  rows={5}
                  value={checkContent}
                  onChange={(e) => setCheckContent(e.target.value)}
                  placeholder="输入待检验的完整渲染后文案，例如测试敏感词或超过 201 字的长短信..."
                />

                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex flex-wrap gap-1.5">
                    <Button
                      variant="subtle"
                      size="sm"
                      onClick={() => setCheckContent('您的登录验证码是 884512，5分钟内有效。')}
                    >
                      填入正常验证码
                    </Button>
                    <Button
                      variant="subtle"
                      size="sm"
                      onClick={() => setCheckContent('限时福利通知，点击链接参与高返现刷单与赌博活动！')}
                    >
                      填入敏感词示例
                    </Button>
                    <Button
                      variant="subtle"
                      size="sm"
                      onClick={() => setCheckContent('【NotifyHub】' + '这是一段超长营销测试文案。'.repeat(18))}
                    >
                      填入超长计费示例
                    </Button>
                  </div>

                  <Button
                    variant="primary"
                    disabled={riskCheckMutation.isPending}
                    onClick={() => riskCheckMutation.mutate()}
                  >
                    {riskCheckMutation.isPending ? '检测中...' : '执行后端风控试测'}
                  </Button>
                </div>

                {checkResult && (
                  <div
                    className={cn(
                      'rounded-[6px] border p-3.5',
                      checkResult.passed
                        ? 'border-[#A7F3D0] bg-[#ECFDF5]'
                        : 'border-[#FECACA] bg-[#FEF2F2]'
                    )}
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-2 font-semibold text-[13px]">
                        {checkResult.passed ? (
                          <>
                            <CheckCircle2 className="h-4 w-4 text-[#059669]" />
                            <span className="text-[#047857]">风控预检通过，允许放行</span>
                          </>
                        ) : (
                          <>
                            <ShieldAlert className="h-4 w-4 text-[#DC2626]" />
                            <span className="text-[#B91C1C]">风控预检拦截（将拒绝入队）</span>
                          </>
                        )}
                      </div>
                      <span className="font-telemetry text-[12px] text-[#0F172A]">
                        {checkResult.charCount} 字 ·{' '}
                        {checkResult.channelType === 'SMS'
                          ? `计费 ${checkResult.smsSegments} / ${checkResult.maxSmsSegments} 条`
                          : 'EMAIL 无分段计费限制'}
                      </span>
                    </div>

                    {checkResult.exceedsBillingLimit && (
                      <div className="mt-2 flex items-center gap-1.5 text-[12px] text-[#B91C1C]">
                        <AlertCircle className="h-3.5 w-3.5 shrink-0" />
                        <span>
                          触发 4010 拦截：短信计费 {checkResult.smsSegments} 条，超出上限{' '}
                          {checkResult.maxSmsSegments} 条。
                        </span>
                      </div>
                    )}

                    {checkResult.firstSensitiveWord && (
                      <div className="mt-2 space-y-1.5 text-[12px] text-[#B91C1C]">
                        <div>
                          触发 4007 拦截：首个命中敏感词「
                          <span className="font-semibold">{checkResult.firstSensitiveWord}</span>
                          」（共命中 {checkResult.sensitiveHits.length} 处）
                        </div>
                        <div className="rounded-[4px] border border-[#FECACA] bg-white px-3 py-2 text-[13px] text-[#0F172A] break-all">
                          <RenderSpanHighlight
                            text={checkContent}
                            hits={checkResult.sensitiveHits}
                          />
                        </div>
                      </div>
                    )}
                  </div>
                )}
              </div>
            </section>
          </div>
        </Tabs.Content>
      </Tabs.Root>
    </div>
  )
}

function RenderSpanHighlight({
  text,
  hits,
}: {
  text: string
  hits: Array<{ word: string; start: number; end: number }>
}) {
  if (!hits.length) return <>{text}</>
  const nodes: React.ReactNode[] = []
  let cursor = 0
  for (let i = 0; i < hits.length; i++) {
    const h = hits[i]
    if (h.start > cursor) {
      nodes.push(<span key={`t-${i}`}>{text.slice(cursor, h.start)}</span>)
    }
    nodes.push(
      <mark
        key={`h-${i}`}
        className="rounded-[2px] bg-[#FEE2E2] px-0.5 font-semibold text-[#B91C1C]"
      >
        {text.slice(h.start, h.end)}
      </mark>
    )
    cursor = h.end
  }
  if (cursor < text.length) {
    nodes.push(<span key="tail">{text.slice(cursor)}</span>)
  }
  return <>{nodes}</>
}
