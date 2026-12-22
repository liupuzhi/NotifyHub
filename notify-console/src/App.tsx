// @workbench:message-send:start
import { Suspense, lazy } from 'react'
import { Link, useLocation } from 'react-router-dom'
// @workbench:message-send:end
import { Navigate, Route, Routes } from 'react-router-dom'
import { AlertTriangle, RefreshCw } from 'lucide-react'
// @workbench:message-send:start
const DevMessageSendWorkbench = import.meta.env.DEV
  ? lazy(() =>
      import('@/workbench/message-send').then((m) => ({
        default: m.MessageSendWorkbenchPage,
      }))
    )
  : null
// @workbench:message-send:end
import { useAuth } from '@/lib/auth'
import { AppShell } from '@/components/layout/AppShell'
import { Button } from '@/components/ui/button'
import { LoginPage } from '@/pages/LoginPage'
import { OverviewPage } from '@/pages/OverviewPage'
import { TemplatesPage } from '@/pages/TemplatesPage'
import { SendPlaygroundPage } from '@/pages/SendPlaygroundPage'
import { BatchCampaignsPage } from '@/pages/BatchCampaignsPage'
import { MessageRecordsPage } from '@/pages/MessageRecordsPage'
import { RiskGuardrailsPage } from '@/pages/RiskGuardrailsPage'
import { ChaosLabPage } from '@/pages/ChaosLabPage'

export function App() {
  const { capabilities, authenticated, bootstrapping, bootstrapError, retryBootstrap } = useAuth()
  // @workbench:message-send:start
  const location = useLocation()
  // @workbench:message-send:end

  if (bootstrapping) {
    return (
      <div className="flex min-h-screen items-center justify-center bg-[#F6F7F9]">
        <div className="flex items-center gap-2.5 rounded-[6px] border border-[#E2E6EC] bg-white px-5 py-3.5 text-[13px] text-[#475569]">
          <RefreshCw className="h-4 w-4 animate-spin text-[#1D4ED8]" />
          <span>正在连接 NotifyHub 管理端...</span>
        </div>
      </div>
    )
  }

  if (bootstrapError) {
    // @workbench:message-send:start
    if (
      import.meta.env.DEV &&
      DevMessageSendWorkbench &&
      location.pathname.startsWith('/dev/workbench/message-send')
    ) {
      return (
        <div className="flex min-h-screen flex-col bg-[#F6F7F9]">
          <header className="flex h-12 shrink-0 items-center justify-between border-b border-[#E2E6EC] bg-white px-4">
            <div className="flex items-center gap-2 text-[13px] font-semibold text-[#0F172A]">
              <span>NotifyHub · 开发审阅工作台</span>
              <span className="rounded-[3px] border border-[#FDE68A] bg-[#FFFBEB] px-1.5 py-0.5 font-telemetry text-[11px] font-medium text-[#B45309]">
                离线开发态（notify-core 未启动 · 仅静态机制与脱敏快照）
              </span>
            </div>
            <Button variant="secondary" size="sm" onClick={retryBootstrap}>
              <RefreshCw className="h-3.5 w-3.5" />
              <span>重连后端</span>
            </Button>
          </header>
          <Suspense
            fallback={
              <div className="flex flex-1 items-center justify-center text-[13px] text-[#64748B]">
                正在加载发送消息审阅工作台...
              </div>
            }
          >
            <DevMessageSendWorkbench />
          </Suspense>
        </div>
      )
    }
    // @workbench:message-send:end
    return (
      <div className="flex min-h-screen items-center justify-center bg-[#F6F7F9] px-4">
        <div className="w-full max-w-[420px] rounded-[6px] border border-[#E2E6EC] bg-white p-5">
          <div className="flex items-start gap-3">
            <AlertTriangle className="mt-0.5 h-5 w-5 shrink-0 text-[#DC2626]" />
            <div>
              <h1 className="text-[15px] font-semibold text-[#0F172A]">无法连接后端管理接口</h1>
              <p className="mt-1 text-[13px] text-[#475569]">{bootstrapError}</p>
              <p className="mt-2 font-telemetry text-[12px] text-[#64748B]">
                检查 notify-core (8080) 是否正常运行且 /api/v1/admin/capabilities 可访问。
              </p>
              <div className="mt-4 flex flex-wrap items-center gap-2">
                <Button variant="primary" size="sm" onClick={retryBootstrap}>
                  <RefreshCw className="h-3.5 w-3.5" />
                  <span>重新连接</span>
                </Button>
                {/* @workbench:message-send:start */}
                {import.meta.env.DEV && (
                  <Link
                    to="/dev/workbench/message-send"
                    className="inline-flex h-7 items-center rounded-[4px] border border-[#BFDBFE] bg-[#EFF6FF] px-2.5 text-[12px] font-medium text-[#1D4ED8] hover:bg-[#DBEAFE]"
                  >
                    打开发送消息工作台（离线快照态）
                  </Link>
                )}
                {/* @workbench:message-send:end */}
              </div>
            </div>
          </div>
        </div>
      </div>
    )
  }

  if (!authenticated) {
    return <LoginPage />
  }

  const chaosEnabled = capabilities?.chaosLabEnabled !== false

  return (
    <Routes>
      <Route element={<AppShell />}>
        <Route path="/" element={<OverviewPage />} />
        <Route path="/templates" element={<TemplatesPage />} />
        <Route path="/playground" element={<SendPlaygroundPage />} />
        <Route path="/campaigns" element={<BatchCampaignsPage />} />
        <Route path="/messages" element={<MessageRecordsPage />} />
        <Route path="/risk" element={<RiskGuardrailsPage />} />
        {chaosEnabled && <Route path="/chaos" element={<ChaosLabPage />} />}
        {/* @workbench:message-send:start */}
        {import.meta.env.DEV && DevMessageSendWorkbench && (
          <Route
            path="/dev/workbench/message-send"
            element={
              <Suspense
                fallback={
                  <div className="flex h-64 items-center justify-center text-[13px] text-[#64748B]">
                    正在加载发送消息审阅工作台...
                  </div>
                }
              >
                <DevMessageSendWorkbench />
              </Suspense>
            }
          />
        )}
        {/* @workbench:message-send:end */}
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
    </Routes>
  )
}
