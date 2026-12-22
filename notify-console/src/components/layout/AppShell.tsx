import { useState } from 'react'
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import {
  Activity,
  FileCode2,
  Flame,
  ListChecks,
  LogOut,
  Menu,
  PanelLeftClose,
  PanelLeftOpen,
  Radio,
  Send,
  ShieldCheck,
  Users,
  // @workbench:message-send:start
  Workflow,
  // @workbench:message-send:end
  X,
} from 'lucide-react'
import { cn } from '@/lib/cn'
import { adminApi } from '@/lib/api'
import { useAuth } from '@/lib/auth'

interface NavItem {
  to: string
  label: string
  icon: React.ComponentType<{ className?: string }>
  end?: boolean
}

const OPS_NAV: NavItem[] = [
  { to: '/', label: '监控概览', icon: Activity, end: true },
  { to: '/templates', label: '消息模板', icon: FileCode2 },
  { to: '/playground', label: '发信调试台', icon: Send },
  { to: '/campaigns', label: '群发与撤回', icon: Users },
  { to: '/messages', label: '发送流水', icon: ListChecks },
  { to: '/risk', label: '风控与黑名单', icon: ShieldCheck },
]

const PAGE_TITLES: Record<string, string> = {
  '/': '监控概览',
  '/templates': '消息模板',
  '/playground': '发信调试台',
  '/campaigns': '群发任务与秒级撤回',
  '/messages': '发送流水与查单',
  '/risk': '风控与黑名单',
  '/chaos': '容灾与混沌演练台',
  // @workbench:message-send:start
  ...(import.meta.env.DEV
    ? { '/dev/workbench/message-send': '发送消息 · 说明与审阅工作台' }
    : {}),
  // @workbench:message-send:end
}

export function AppShell() {
  const { capabilities, username, logout } = useAuth()
  const location = useLocation()
  const navigate = useNavigate()
  const [collapsed, setCollapsed] = useState(false)
  const [mobileOpen, setMobileOpen] = useState(false)

  const chaosEnabled = capabilities?.chaosLabEnabled !== false
  const isChaosPage = location.pathname.startsWith('/chaos')

  const { data: breakers } = useQuery({
    queryKey: ['circuit-breakers', 'global-pill'],
    queryFn: () => adminApi.getCircuitBreakers(),
    refetchInterval: isChaosPage ? 1500 : 5000,
    refetchIntervalInBackground: false,
  })

  const vendorA = breakers?.find((b) => b.name === 'vendorA') ?? breakers?.[0]
  const cbState = vendorA?.state ?? 'CLOSED'
  const isOpen = cbState === 'OPEN' || cbState === 'FORCED_OPEN'
  const isHalfOpen = cbState === 'HALF_OPEN'

  const pageTitle = PAGE_TITLES[location.pathname] ?? 'NotifyHub 运营台'

  const renderNavContent = (isCompact: boolean) => (
    <div className="flex h-full flex-col">
      {/* Brand header aligned to 48px topbar */}
      <div className="flex h-12 shrink-0 items-center justify-between border-b border-[#E2E6EC] px-3.5">
        <Link to="/" className="flex items-center gap-2.5 overflow-hidden">
          <div className="flex h-7 w-7 shrink-0 items-center justify-center rounded-[4px] bg-[#1D4ED8] text-white">
            <Radio className="h-4 w-4" />
          </div>
          {!isCompact && (
            <div className="min-w-0">
              <div className="truncate text-[14px] font-semibold tracking-tight text-[#0F172A] leading-4">
                NotifyHub
              </div>
              <div className="truncate text-[11px] text-[#64748B] leading-3.5 mt-0.5">
                消息触达调度台
              </div>
            </div>
          )}
        </Link>
        {mobileOpen && (
          <button
            type="button"
            onClick={() => setMobileOpen(false)}
            className="flex h-7 w-7 items-center justify-center rounded-[4px] text-[#64748B] hover:bg-[#E2E6EC] lg:hidden cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        )}
      </div>

      {/* Navigation groups */}
      <nav className="flex-1 overflow-y-auto py-3">
        {!isCompact && (
          <div className="px-3.5 pb-1.5 text-[11px] font-medium text-[#64748B]">运营管控</div>
        )}
        <ul className="space-y-0.5">
          {OPS_NAV.map((item) => {
            const Icon = item.icon
            return (
              <li key={item.to}>
                <NavLink
                  to={item.to}
                  end={item.end}
                  onClick={() => setMobileOpen(false)}
                  title={isCompact ? item.label : undefined}
                  className={({ isActive }) =>
                    cn(
                      'relative flex h-9 items-center gap-2.5 px-3.5 text-[13px] transition-colors',
                      isCompact && 'justify-center px-0',
                      isActive
                        ? 'bg-white font-semibold text-[#0F172A] before:absolute before:inset-y-1 before:left-0 before:w-[2px] before:bg-[#1D4ED8]'
                        : 'text-[#475569] hover:bg-[#E2E6EC]/60 hover:text-[#0F172A]'
                    )
                  }
                >
                  {({ isActive }) => (
                    <>
                      <Icon
                        className={cn(
                          'h-4 w-4 shrink-0',
                          isActive ? 'text-[#1D4ED8]' : 'text-[#64748B]'
                        )}
                      />
                      {!isCompact && <span className="truncate">{item.label}</span>}
                    </>
                  )}
                </NavLink>
              </li>
            )
          })}
        </ul>

        {chaosEnabled && (
          <>
            <div className="my-3 border-t border-[#E2E6EC] mx-3" />
            {!isCompact && (
              <div className="px-3.5 pb-1.5 text-[11px] font-medium text-[#B45309]">演练空间</div>
            )}
            <ul>
              <li>
                <NavLink
                  to="/chaos"
                  onClick={() => setMobileOpen(false)}
                  title={isCompact ? '容灾演练台' : undefined}
                  className={({ isActive }) =>
                    cn(
                      'relative flex h-9 items-center gap-2.5 px-3.5 text-[13px] transition-colors',
                      isCompact && 'justify-center px-0',
                      isActive
                        ? 'bg-[#FFFBEB] font-semibold text-[#92400E] before:absolute before:inset-y-1 before:left-0 before:w-[2px] before:bg-[#D97706]'
                        : 'text-[#475569] hover:bg-[#FFFBEB]/70 hover:text-[#92400E]'
                    )
                  }
                >
                  {({ isActive }) => (
                    <>
                      <Flame
                        className={cn(
                          'h-4 w-4 shrink-0',
                          isActive ? 'text-[#D97706]' : 'text-[#B45309]'
                        )}
                      />
                      {!isCompact && (
                        <span className="flex flex-1 items-center justify-between truncate">
                          <span>容灾演练台</span>
                          <span className="rounded-[2px] border border-[#FDE68A] bg-[#FFFBEB] px-1 py-0.2 font-telemetry text-[10px] text-[#B45309]">
                            LAB
                          </span>
                        </span>
                      )}
                    </>
                  )}
                </NavLink>
              </li>
            </ul>
          </>
        )}
        {/* @workbench:message-send:start */}
        {import.meta.env.DEV && (
          <>
            <div className="my-3 border-t border-[#E2E6EC] mx-3" />
            {!isCompact && (
              <div className="px-3.5 pb-1.5 text-[11px] font-medium text-[#1D4ED8]">开发审阅</div>
            )}
            <ul>
              <li>
                <NavLink
                  to="/dev/workbench/message-send"
                  onClick={() => setMobileOpen(false)}
                  title={isCompact ? '发送消息工作台' : undefined}
                  className={({ isActive }) =>
                    cn(
                      'relative flex h-9 items-center gap-2.5 px-3.5 text-[13px] transition-colors',
                      isCompact && 'justify-center px-0',
                      isActive
                        ? 'bg-[#EFF6FF] font-semibold text-[#1D4ED8] before:absolute before:inset-y-1 before:left-0 before:w-[2px] before:bg-[#1D4ED8]'
                        : 'text-[#475569] hover:bg-[#EFF6FF]/70 hover:text-[#1D4ED8]'
                    )
                  }
                >
                  {({ isActive }) => (
                    <>
                      <Workflow
                        className={cn(
                          'h-4 w-4 shrink-0',
                          isActive ? 'text-[#1D4ED8]' : 'text-[#3B82F6]'
                        )}
                      />
                      {!isCompact && (
                        <span className="flex flex-1 items-center justify-between truncate">
                          <span>发送消息工作台</span>
                          <span className="rounded-[2px] border border-[#BFDBFE] bg-[#EFF6FF] px-1 py-0.2 font-telemetry text-[10px] text-[#1D4ED8]">
                            DEV
                          </span>
                        </span>
                      )}
                    </>
                  )}
                </NavLink>
              </li>
            </ul>
          </>
        )}
        {/* @workbench:message-send:end */}
      </nav>

      {/* Footer user & collapse */}
      <div className="shrink-0 border-t border-[#E2E6EC] px-2.5 py-2.5">
        <div
          className={cn(
            'flex items-center gap-1.5',
            isCompact ? 'flex-col' : 'justify-between'
          )}
        >
          <button
            type="button"
            onClick={() => setCollapsed((c) => !c)}
            title={isCompact ? '展开侧边栏' : '收起侧边栏'}
            className="hidden h-7 items-center gap-1.5 rounded-[4px] px-2 text-[12px] text-[#475569] hover:bg-[#E2E6EC]/70 hover:text-[#0F172A] lg:inline-flex cursor-pointer"
          >
            {isCompact ? (
              <PanelLeftOpen className="h-3.5 w-3.5" />
            ) : (
              <>
                <PanelLeftClose className="h-3.5 w-3.5" />
                <span>收起</span>
              </>
            )}
          </button>

          <div className={cn('flex items-center gap-1.5', isCompact && 'flex-col')}>
            {!isCompact && (
              <span className="max-w-[76px] truncate font-telemetry text-[12px] text-[#475569]">
                {username ?? 'admin'}
              </span>
            )}
            {capabilities?.authEnabled !== false && (
              <button
                type="button"
                onClick={logout}
                title="退出登录"
                className="inline-flex h-7 items-center gap-1 rounded-[4px] px-1.5 text-[12px] text-[#64748B] hover:bg-[#E2E6EC]/70 hover:text-[#DC2626] cursor-pointer"
              >
                <LogOut className="h-3.5 w-3.5" />
                {!isCompact && <span>退出</span>}
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  )

  return (
    <div className="flex min-h-screen bg-[#F6F7F9]">
      {/* Desktop fixed left rail */}
      <aside
        className={cn(
          'hidden shrink-0 border-r border-[#E2E6EC] bg-[#F1F3F6] transition-[width] duration-150 lg:block',
          collapsed ? 'w-[60px]' : 'w-[220px]'
        )}
      >
        <div className="sticky top-0 h-screen">{renderNavContent(collapsed)}</div>
      </aside>

      {/* Mobile slide-over nav */}
      {mobileOpen && (
        <div className="fixed inset-0 z-50 flex lg:hidden">
          <div
            className="fixed inset-0 bg-[#0F172A]/30"
            onClick={() => setMobileOpen(false)}
          />
          <aside className="relative z-10 w-[220px] border-r border-[#E2E6EC] bg-[#F1F3F6]">
            {renderNavContent(false)}
          </aside>
        </div>
      )}

      {/* Main workspace column */}
      <div className="flex min-w-0 flex-1 flex-col">
        {/* Global 48px slim topbar */}
        <header className="sticky top-0 z-30 flex h-12 shrink-0 items-center justify-between gap-3 border-b border-[#E2E6EC] bg-white px-4 lg:px-5">
          <div className="flex min-w-0 items-center gap-2.5">
            <button
              type="button"
              onClick={() => setMobileOpen(true)}
              aria-label="打开导航菜单"
              className="flex h-8 w-8 items-center justify-center rounded-[4px] border border-[#E2E6EC] text-[#475569] hover:bg-[#F1F3F6] lg:hidden cursor-pointer"
            >
              <Menu className="h-4 w-4" />
            </button>
            <h1 className="truncate text-[16px] font-semibold text-[#0F172A]">{pageTitle}</h1>
          </div>

          <div className="flex shrink-0 items-center gap-2">
            {/* Global vendorA circuit breaker status pill */}
            <button
              type="button"
              onClick={() => {
                if (chaosEnabled) navigate('/chaos')
              }}
              title={chaosEnabled ? '点击进入容灾演练台查看实时熔断窗口' : '主通道 vendorA 熔断器实时状态'}
              className={cn(
                'inline-flex h-7 items-center gap-1.5 rounded-[4px] border px-2.5 font-telemetry text-[12px] font-medium transition-colors',
                chaosEnabled ? 'cursor-pointer' : 'cursor-default',
                isOpen
                  ? 'border-[#FCA5A5] bg-[#FEF2F2] text-[#B91C1C] hover:bg-[#FEE2E2]'
                  : isHalfOpen
                    ? 'border-[#FDE68A] bg-[#FFFBEB] text-[#B45309] hover:bg-[#FEF3C7]'
                    : 'border-[#A7F3D0] bg-[#ECFDF5] text-[#047857] hover:bg-[#D1FAE5]'
              )}
            >
              <span
                className={cn(
                  'h-2 w-2 rounded-full',
                  isOpen
                    ? 'bg-[#DC2626] animate-signal-blink'
                    : isHalfOpen
                      ? 'bg-[#D97706] animate-signal-blink'
                      : 'bg-[#059669]'
                )}
              />
              <span>
                {isOpen
                  ? 'vendorA OPEN · 切流 VENDOR_B'
                  : isHalfOpen
                    ? 'vendorA HALF_OPEN'
                    : 'vendorA CLOSED'}
              </span>
            </button>

            {chaosEnabled && !isChaosPage && (
              <Link
                to="/chaos"
                className="hidden h-7 items-center gap-1 rounded-[4px] border border-[#FDE68A] bg-[#FFFBEB] px-2.5 text-[12px] font-medium text-[#B45309] hover:bg-[#FEF3C7] sm:inline-flex"
              >
                <Flame className="h-3.5 w-3.5" />
                <span>演练台</span>
              </Link>
            )}
          </div>
        </header>

        {/* Page body */}
        <main className="flex-1">
          <Outlet />
        </main>
      </div>
    </div>
  )
}
