import { useMemo, useState } from 'react'
import { Check, Copy, ShieldCheck, X } from 'lucide-react'
import * as Dialog from '@radix-ui/react-dialog'
import { Button } from '@/components/ui/button'
import { buildSanitizedHandoffYaml } from '../lib/evidenceAdapter'
import type { EvidenceRun, ReviewQuestionSpec } from '../types'

interface HandoffDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  gitCommit: string
  lineName: string
  nodeLabel: string
  question: ReviewQuestionSpec | null
  run: EvidenceRun | null
  verdictSummary: string
  evidenceGaps: string[]
}

export function HandoffDialog({
  open,
  onOpenChange,
  gitCommit,
  lineName,
  nodeLabel,
  question,
  run,
  verdictSummary,
  evidenceGaps,
}: HandoffDialogProps) {
  const [comment, setComment] = useState('')
  const [copied, setCopied] = useState(false)

  const yamlPreview = useMemo(
    () =>
      buildSanitizedHandoffYaml({
        gitCommit,
        lineName,
        nodeLabel,
        question,
        run,
        verdictSummary,
        evidenceGaps,
        comment,
      }),
    [gitCommit, lineName, nodeLabel, question, run, verdictSummary, evidenceGaps, comment]
  )

  const handleCopy = async () => {
    try {
      await navigator.clipboard.writeText(yamlPreview)
      setCopied(true)
      setTimeout(() => setCopied(false), 1800)
    } catch {
      // Fallback for non-HTTPS local preview
      const ta = document.createElement('textarea')
      ta.value = yamlPreview
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      document.body.removeChild(ta)
      setCopied(true)
      setTimeout(() => setCopied(false), 1800)
    }
  }

  return (
    <Dialog.Root open={open} onOpenChange={onOpenChange}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-50 bg-[#0F172A]/35" />
        <Dialog.Content className="fixed left-1/2 top-1/2 z-50 w-[94vw] max-w-[640px] -translate-x-1/2 -translate-y-1/2 rounded-[6px] border border-[#E2E6EC] bg-white shadow-xl">
          <div className="flex items-center justify-between border-b border-[#E2E6EC] px-4 py-3">
            <div>
              <Dialog.Title className="text-[14px] font-semibold text-[#0F172A]">
                预览并复制脱敏交接上下文（YAML）
              </Dialog.Title>
              <Dialog.Description className="mt-0.5 text-[12px] text-[#64748B]">
                仅含白名单引用字段，手机号、邮箱、验证码与凭据已自动脱敏；复制纯本地执行，不调用外部服务。
              </Dialog.Description>
            </div>
            <Dialog.Close asChild>
              <button
                type="button"
                aria-label="关闭"
                className="flex h-7 w-7 items-center justify-center rounded-[4px] text-[#64748B] hover:bg-[#F1F3F6] hover:text-[#0F172A] cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </Dialog.Close>
          </div>

          <div className="space-y-3 p-4">
            <div className="flex items-center gap-1.5 rounded-[4px] border border-[#A7F3D0] bg-[#ECFDF5] px-2.5 py-1.5 text-[12px] text-[#047857]">
              <ShieldCheck className="h-4 w-4 shrink-0" />
              <span>已通过安全白名单裁剪：不包含原始载荷、明文接收人、密码或 JWT Token。</span>
            </div>

            <div>
              <label className="mb-1 block text-[12px] font-medium text-[#0F172A]">
                补充给下一位审阅者或 Agent 的核查备注（可选）
              </label>
              <input
                type="text"
                value={comment}
                onChange={(e) => setComment(e.target.value)}
                placeholder="例如：请复核 V5 停机滞留 10 补投时若主通道熔断切流是否可能跨通道双发"
                className="h-8 w-full rounded-[4px] border border-[#CBD2DC] px-2.5 text-[12px] text-[#0F172A] focus:border-[#1D4ED8] focus:outline-none"
              />
            </div>

            <div>
              <div className="mb-1 flex items-center justify-between text-[11px] font-medium text-[#64748B]">
                <span>将要复制的完整内容预览</span>
                <span className="font-telemetry">{yamlPreview.length} 字符</span>
              </div>
              <pre className="max-h-[300px] overflow-auto rounded-[4px] border border-[#E2E6EC] bg-[#0F172A] p-3 font-telemetry text-[11.5px] leading-5 text-[#E2E8F0] whitespace-pre-wrap break-all">
                {yamlPreview}
              </pre>
            </div>
          </div>

          <div className="flex items-center justify-end gap-2 border-t border-[#E2E6EC] bg-[#F6F7F9] px-4 py-2.5">
            <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
              取消
            </Button>
            <Button variant="primary" size="sm" onClick={() => void handleCopy()}>
              {copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
              <span>{copied ? '已复制到剪贴板' : '复制脱敏上下文'}</span>
            </Button>
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
