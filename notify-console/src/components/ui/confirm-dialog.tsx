import * as React from 'react'
import * as Dialog from '@radix-ui/react-dialog'
import { AlertTriangle } from 'lucide-react'
import { Button } from './button'

interface ConfirmDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  title: string
  description: React.ReactNode
  confirmLabel: string
  cancelLabel?: string
  danger?: boolean
  loading?: boolean
  onConfirm: () => void
}

export function ConfirmDialog({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel,
  cancelLabel = '取消',
  danger = true,
  loading = false,
  onConfirm,
}: ConfirmDialogProps) {
  return (
    <Dialog.Root open={open} onOpenChange={onOpenChange}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-50 bg-[#0F172A]/35 backdrop-blur-[1px]" />
        <Dialog.Content className="fixed left-1/2 top-1/2 z-50 w-[92vw] max-w-[440px] -translate-x-1/2 -translate-y-1/2 rounded-[6px] bg-white p-5 popover-elevation focus:outline-none">
          <div className="flex items-start gap-3">
            <div
              className={
                danger
                  ? 'mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-[4px] border border-[#FECACA] bg-[#FEF2F2] text-[#DC2626]'
                  : 'mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-[4px] border border-[#FDE68A] bg-[#FFFBEB] text-[#D97706]'
              }
            >
              <AlertTriangle className="h-4 w-4" />
            </div>
            <div className="min-w-0 flex-1">
              <Dialog.Title className="text-[15px] font-semibold text-[#0F172A]">
                {title}
              </Dialog.Title>
              <Dialog.Description asChild>
                <div className="mt-1.5 text-[13px] leading-5 text-[#475569]">{description}</div>
              </Dialog.Description>
            </div>
          </div>

          <div className="mt-5 flex items-center justify-end gap-2">
            <Dialog.Close asChild>
              <Button variant="secondary" disabled={loading}>
                {cancelLabel}
              </Button>
            </Dialog.Close>
            <Button
              variant={danger ? 'danger' : 'primary'}
              disabled={loading}
              onClick={onConfirm}
            >
              {loading ? '执行中...' : confirmLabel}
            </Button>
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
