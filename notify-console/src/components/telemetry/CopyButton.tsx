import { useState } from 'react'
import { Check, Copy } from 'lucide-react'
import { cn } from '@/lib/cn'

interface CopyButtonProps {
  value: string | null | undefined
  label?: string
  className?: string
}

export function CopyButton({ value, label = '复制', className }: CopyButtonProps) {
  const [copied, setCopied] = useState(false)

  if (!value) return null

  const handleCopy = async (e: React.MouseEvent) => {
    e.stopPropagation()
    try {
      await navigator.clipboard.writeText(value)
      setCopied(true)
      window.setTimeout(() => setCopied(false), 1400)
    } catch {
      // ignore clipboard restrictions
    }
  }

  return (
    <button
      type="button"
      onClick={handleCopy}
      title={copied ? '已复制' : label}
      className={cn(
        'inline-flex h-5 w-5 items-center justify-center rounded-[2px] text-[#64748B] hover:bg-[#F1F3F6] hover:text-[#0F172A] cursor-pointer',
        className
      )}
    >
      {copied ? <Check className="h-3.5 w-3.5 text-[#059669]" /> : <Copy className="h-3.5 w-3.5" />}
    </button>
  )
}
