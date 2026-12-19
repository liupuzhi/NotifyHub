import * as React from 'react'
import { Slot } from '@radix-ui/react-slot'
import { cva, type VariantProps } from 'class-variance-authority'
import { cn } from '@/lib/cn'

const buttonVariants = cva(
  'inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-[4px] text-[13px] font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8]/30 focus-visible:border-[#1D4ED8] disabled:pointer-events-none disabled:opacity-50 cursor-pointer',
  {
    variants: {
      variant: {
        primary: 'bg-[#1D4ED8] text-white hover:bg-[#1E40AF] border border-[#1D4ED8]',
        secondary: 'bg-white text-[#0F172A] border border-[#CBD2DC] hover:bg-[#F1F3F6] hover:border-[#94A3B8]',
        subtle: 'bg-[#F1F3F6] text-[#0F172A] border border-[#E2E6EC] hover:bg-[#E2E6EC]',
        danger: 'bg-[#DC2626] text-white hover:bg-[#B91C1C] border border-[#DC2626]',
        dangerOutline: 'bg-white text-[#DC2626] border border-[#FCA5A5] hover:bg-[#FEF2F2]',
        ghost: 'bg-transparent text-[#475569] hover:bg-[#F1F3F6] hover:text-[#0F172A]',
      },
      size: {
        sm: 'h-7 px-2.5 text-[12px]',
        md: 'h-8 px-3 text-[13px]',
        lg: 'h-9 px-4 text-[13px]',
        icon: 'h-8 w-8 p-0',
      },
    },
    defaultVariants: {
      variant: 'secondary',
      size: 'md',
    },
  }
)

export interface ButtonProps
  extends React.ButtonHTMLAttributes<HTMLButtonElement>,
    VariantProps<typeof buttonVariants> {
  asChild?: boolean
}

export const Button = React.forwardRef<HTMLButtonElement, ButtonProps>(
  ({ className, variant, size, asChild = false, ...props }, ref) => {
    const Comp = asChild ? Slot : 'button'
    return (
      <Comp
        className={cn(buttonVariants({ variant, size, className }))}
        ref={ref}
        {...props}
      />
    )
  }
)
Button.displayName = 'Button'
