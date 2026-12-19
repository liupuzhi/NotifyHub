import * as React from 'react'
import * as Dialog from '@radix-ui/react-dialog'
import { X } from 'lucide-react'
import { cn } from '@/lib/cn'

interface InspectorDrawerProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  title: React.ReactNode
  subtitle?: React.ReactNode
  widthClass?: string
  footer?: React.ReactNode
  children: React.ReactNode
}

export function InspectorDrawer({
  open,
  onOpenChange,
  title,
  subtitle,
  widthClass = 'w-full max-w-[540px]',
  footer,
  children,
}: InspectorDrawerProps) {
  return (
    <Dialog.Root open={open} onOpenChange={onOpenChange}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-40 bg-[#0F172A]/25 backdrop-blur-[1px]" />
        <Dialog.Content
          aria-describedby={undefined}
          className={cn(
            'fixed inset-y-0 right-0 z-50 flex flex-col bg-white drawer-elevation focus:outline-none',
            widthClass
          )}
        >
          <div className="flex min-h-[52px] items-center justify-between gap-3 border-b border-[#E2E6EC] bg-[#F6F7F9] px-5 py-3">
            <div className="min-w-0">
              <Dialog.Title className="truncate text-[15px] font-semibold text-[#0F172A]">
                {title}
              </Dialog.Title>
              {subtitle && (
                <div className="mt-0.5 truncate text-[12px] text-[#64748B]">{subtitle}</div>
              )}
            </div>
            <Dialog.Close asChild>
              <button
                type="button"
                aria-label="关闭抽屉"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-[4px] border border-transparent text-[#64748B] hover:border-[#CBD2DC] hover:bg-white hover:text-[#0F172A] cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </Dialog.Close>
          </div>

          <div className="flex-1 overflow-y-auto px-5 py-4">{children}</div>

          {footer && (
            <div className="flex items-center justify-end gap-2 border-t border-[#E2E6EC] bg-[#F6F7F9] px-5 py-3">
              {footer}
            </div>
          )}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
