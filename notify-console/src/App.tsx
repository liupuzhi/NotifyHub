import { Navigate, Route, Routes } from 'react-router-dom'
import { AlertTriangle, RefreshCw } from 'lucide-react'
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
              <Button variant="primary" size="sm" className="mt-4" onClick={retryBootstrap}>
                <RefreshCw className="h-3.5 w-3.5" />
                <span>重新连接</span>
              </Button>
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
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
    </Routes>
  )
}
