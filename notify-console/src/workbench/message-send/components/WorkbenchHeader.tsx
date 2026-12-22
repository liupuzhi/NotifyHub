import { useRef } from 'react'
import {
  ArrowLeft,
  Database,
  Eye,
  EyeOff,
  FileUp,
  Radio,
  RefreshCw,
  Share2,
  X,
} from 'lucide-react'
import { cn } from '@/lib/cn'
import { Button } from '@/components/ui/button'
import { NativeSelect } from '@/components/ui/input'
import type { EvidenceRun, NavigationOrigin } from '../types'

export type DataSourceMode = 'snapshot' | 'uploaded' | 'live'

interface WorkbenchHeaderProps {
  sourceMode: DataSourceMode
  onSourceModeChange: (mode: DataSourceMode) => void
  liveAvailable: boolean
  liveLoading: boolean
  liveError: string | null
  onRefreshLive: () => void
  onUploadSnapshotFile: (file: File) => void
  runs: EvidenceRun[]
  selectedRunId: string | null
  onSelectRun: (runId: string | null) => void
  pureSpecMode: boolean
  onTogglePureSpecMode: () => void
  backOrigin: NavigationOrigin | null
  onGoBack: () => void
  onOpenHandoff: () => void
  gitCommit: string
}

const CATEGORY_PREFIX: Record<EvidenceRun['category'], string> = {
  divergence: '[分歧]',
  anomaly: '[异常]',
  failover: '[切流]',
  intercepted: '[拦截]',
  normal: '[正常]',
  live: '[实时]',
}

export function WorkbenchHeader({
  sourceMode,
  onSourceModeChange,
  liveAvailable,
  liveLoading,
  liveError,
  onRefreshLive,
  onUploadSnapshotFile,
  runs,
  selectedRunId,
  onSelectRun,
  pureSpecMode,
  onTogglePureSpecMode,
  backOrigin,
  onGoBack,
  onOpenHandoff,
  gitCommit,
}: WorkbenchHeaderProps) {
  const fileInputRef = useRef<HTMLInputElement>(null)

  return (
    <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#E2E6EC] bg-white px-3.5 py-2">
      {/* Left: feature identity + read-only safety tag + back breadcrumb */}
      <div className="flex min-w-0 items-center gap-2">
        <span className="inline-flex items-center gap-1.5 rounded-[4px] border border-[#BFDBFE] bg-[#EFF6FF] px-2 py-0.5 text-[12px] font-semibold text-[#1D4ED8]">
          <Radio className="h-3.5 w-3.5" />
          <span>发送消息 · 说明与审阅工作台</span>
        </span>
        <span
          title="工作台严格只读：不会触发消息发送、群发撤回、熔断演练或对账写库"
          className="hidden rounded-[3px] border border-[#A7F3D0] bg-[#ECFDF5] px-1.5 py-0.5 font-telemetry text-[11px] font-medium text-[#047857] sm:inline-flex"
        >
          只读 · {gitCommit}
        </span>
        {backOrigin && (
          <button
            type="button"
            onClick={onGoBack}
            className="inline-flex h-7 items-center gap-1 rounded-[4px] border border-[#CBD2DC] bg-[#F6F7F9] px-2 text-[12px] font-medium text-[#0F172A] hover:bg-[#E2E6EC]/70 cursor-pointer"
          >
            <ArrowLeft className="h-3.5 w-3.5 text-[#1D4ED8]" />
            <span className="max-w-[180px] truncate">返回：{backOrigin.label}</span>
          </button>
        )}
      </div>

      {/* Right: source switcher + run selector + pure-spec toggle + handoff */}
      <div className="flex flex-wrap items-center gap-1.5">
        {/* Source mode pills */}
        <div
          className="inline-flex items-center rounded-[4px] border border-[#CBD2DC] bg-[#F6F7F9] p-0.5"
          role="group"
          aria-label="运行证据来源"
        >
          <button
            type="button"
            onClick={() => onSourceModeChange('snapshot')}
            className={cn(
              'inline-flex h-6 items-center gap-1 rounded-[3px] px-2 text-[11px] font-medium transition-colors cursor-pointer',
              sourceMode === 'snapshot'
                ? 'bg-white text-[#0F172A] shadow-2xs'
                : 'text-[#64748B] hover:text-[#0F172A]'
            )}
          >
            <Database className="h-3 w-3" />
            <span>本地实测快照</span>
          </button>
          <button
            type="button"
            onClick={() => fileInputRef.current?.click()}
            title="导入由 workbench:snapshot:message-send 生成的脱敏快照 JSON"
            className={cn(
              'inline-flex h-6 items-center gap-1 rounded-[3px] px-2 text-[11px] font-medium transition-colors cursor-pointer',
              sourceMode === 'uploaded'
                ? 'bg-white text-[#0F172A] shadow-2xs'
                : 'text-[#64748B] hover:text-[#0F172A]'
            )}
          >
            <FileUp className="h-3 w-3" />
            <span>导入快照</span>
          </button>
          <button
            type="button"
            disabled={!liveAvailable}
            onClick={() => onSourceModeChange('live')}
            title={
              liveAvailable
                ? '只读查询运行中 notify-core 的 /api/v1/admin/messages'
                : '后端 notify-core 未连接或未登录，当前仅支持静态与本地快照模式'
            }
            className={cn(
              'inline-flex h-6 items-center gap-1 rounded-[3px] px-2 text-[11px] font-medium transition-colors',
              !liveAvailable
                ? 'cursor-not-allowed opacity-45 text-[#94A3B8]'
                : sourceMode === 'live'
                  ? 'bg-white text-[#047857] shadow-2xs cursor-pointer'
                  : 'text-[#64748B] hover:text-[#0F172A] cursor-pointer'
            )}
          >
            <span
              className={cn(
                'h-1.5 w-1.5 rounded-full',
                liveAvailable ? 'bg-[#059669]' : 'bg-[#CBD2DC]'
              )}
            />
            <span>实时只读</span>
          </button>
        </div>

        <input
          ref={fileInputRef}
          type="file"
          accept="application/json,.json"
          className="hidden"
          onChange={(e) => {
            const f = e.target.files?.[0]
            if (f) onUploadSnapshotFile(f)
            e.target.value = ''
          }}
        />

        {sourceMode === 'live' && (
          <Button
            variant="secondary"
            size="sm"
            onClick={onRefreshLive}
            disabled={liveLoading}
            title={liveError ?? '刷新实时最近 20 条只读流水'}
          >
            <RefreshCw className={cn('h-3.5 w-3.5', liveLoading && 'animate-spin')} />
          </Button>
        )}

        {/* Run Selector */}
        {!pureSpecMode && (
          <div className="flex items-center gap-1">
            <NativeSelect
              aria-label="选择一次实测运行"
              value={selectedRunId ?? ''}
              onChange={(e) => onSelectRun(e.target.value || null)}
              className="h-7 max-w-[290px] font-telemetry text-[12px]"
            >
              <option value="">不选运行 · 仅看静态机制与分支推演</option>
              {runs.map((r) => (
                <option key={r.runId} value={r.runId}>
                  {CATEGORY_PREFIX[r.category]} {r.title}
                </option>
              ))}
            </NativeSelect>
            {selectedRunId && (
              <button
                type="button"
                onClick={() => onSelectRun(null)}
                title="清除选中运行，返回纯静态机制视图（保留当前节点）"
                className="inline-flex h-7 w-7 items-center justify-center rounded-[4px] border border-[#CBD2DC] bg-white text-[#64748B] hover:bg-[#F1F3F6] hover:text-[#0F172A] cursor-pointer"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}
          </div>
        )}

        {/* Pure Spec / Hide Run & Question Hints Toggle */}
        <button
          type="button"
          onClick={onTogglePureSpecMode}
          title="隐藏运行数据与审阅问题提示，专注理解功能全景与节点机制"
          className={cn(
            'inline-flex h-7 items-center gap-1 rounded-[4px] border px-2 text-[12px] font-medium transition-colors cursor-pointer',
            pureSpecMode
              ? 'border-[#1D4ED8] bg-[#EFF6FF] text-[#1D4ED8]'
              : 'border-[#CBD2DC] bg-white text-[#475569] hover:bg-[#F1F3F6]'
          )}
        >
          {pureSpecMode ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
          <span>{pureSpecMode ? '纯净说明态' : '隐藏运行/问题'}</span>
        </button>

        {/* Export Handoff Context */}
        <Button variant="secondary" size="sm" onClick={onOpenHandoff}>
          <Share2 className="h-3.5 w-3.5" />
          <span className="hidden md:inline">交接上下文</span>
        </Button>
      </div>
    </div>
  )
}
