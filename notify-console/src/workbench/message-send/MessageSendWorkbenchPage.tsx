import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { toast } from 'sonner'
import { useAuth } from '@/lib/auth'
import {
  BUSINESS_LINES,
  REVIEW_QUESTIONS,
  getBusinessLine,
} from './spec/messageSendSpec'
import {
  fetchLiveRecentRuns,
  getBundledSnapshot,
  parseUploadedSnapshot,
} from './lib/evidenceAdapter'
import {
  buildTimelineEvents,
  evaluateRunOnLine,
  evaluateStaticSimulation,
} from './lib/pathMatcher'
import { WorkbenchHeader, type DataSourceMode } from './components/WorkbenchHeader'
import { PanoramaSidebar } from './components/PanoramaSidebar'
import { FlowCanvas } from './components/FlowCanvas'
import { NodeInspector } from './components/NodeInspector'
import { EvidenceDrawer } from './components/EvidenceDrawer'
import { HandoffDialog } from './components/HandoffDialog'
import type {
  BusinessLineId,
  EvidenceRun,
  NavigationOrigin,
  ReviewQuestionSpec,
  SnapshotPayload,
  StaticSimulationInput,
} from './types'

const DEFAULT_SIMULATION: StaticSimulationInput = {
  channel: 'SMS',
  priority: 1,
  logBusMode: 'V5_LOG_BUS',
  scenario: 'normal',
}

export function MessageSendWorkbenchPage() {
  const { authenticated, bootstrapError } = useAuth()
  const [searchParams, setSearchParams] = useSearchParams()

  const liveAvailable = authenticated && !bootstrapError

  const [sourceMode, setSourceMode] = useState<DataSourceMode>('snapshot')
  const [bundledSnapshot] = useState<SnapshotPayload>(() => getBundledSnapshot())
  const [uploadedSnapshot, setUploadedSnapshot] = useState<SnapshotPayload | null>(null)
  const [liveRuns, setLiveRuns] = useState<EvidenceRun[]>([])
  const [liveLoading, setLiveLoading] = useState(false)
  const [liveError, setLiveError] = useState<string | null>(null)

  // Stale-response guard for async live fetches
  const liveReqSeqRef = useRef(0)

  const initialLineId = (searchParams.get('line') as BusinessLineId | null) ?? 'single-send'
  const validInitialLine = BUSINESS_LINES.some((l) => l.id === initialLineId)
    ? initialLineId
    : 'single-send'

  const [activeLineId, setActiveLineId] = useState<BusinessLineId>(validInitialLine)
  const [selectedNodeIdByLine, setSelectedNodeIdByLine] = useState<Record<string, string>>(() => {
    const init: Record<string, string> = {}
    for (const l of BUSINESS_LINES) {
      init[l.id] = l.defaultNodeId
    }
    return init
  })

  const [selectedRunId, setSelectedRunId] = useState<string | null>(
    () => searchParams.get('messageId') || null
  )
  const [activeQuestionId, setActiveQuestionId] = useState<string | null>(null)
  const [pureSpecMode, setPureSpecMode] = useState(false)

  const [simulationEnabled, setSimulationEnabled] = useState(false)
  const [simulationInput, setSimulationInput] = useState<StaticSimulationInput>(DEFAULT_SIMULATION)

  const [leftCollapsed, setLeftCollapsed] = useState(
    () => typeof window !== 'undefined' && window.innerWidth < 1200
  )
  const [rightCollapsed, setRightCollapsed] = useState(false)
  const [evidenceOpen, setEvidenceOpen] = useState(false)
  const [handoffOpen, setHandoffOpen] = useState(false)
  const [backOrigin, setBackOrigin] = useState<NavigationOrigin | null>(null)

  const activeSnapshot =
    sourceMode === 'uploaded' && uploadedSnapshot ? uploadedSnapshot : bundledSnapshot

  const availableRuns: EvidenceRun[] = useMemo(() => {
    if (sourceMode === 'live') return liveRuns
    return activeSnapshot.runs
  }, [sourceMode, liveRuns, activeSnapshot.runs])

  const selectedRun = useMemo(
    () =>
      selectedRunId
        ? availableRuns.find(
            (r) => r.runId === selectedRunId || (r.messageId !== null && r.messageId === selectedRunId)
          ) ?? null
        : null,
    [availableRuns, selectedRunId]
  )

  const activeLine = useMemo(() => getBusinessLine(activeLineId), [activeLineId])
  const selectedNodeId = selectedNodeIdByLine[activeLine.id] ?? activeLine.defaultNodeId
  const selectedNode = useMemo(
    () => activeLine.nodes.find((n) => n.id === selectedNodeId) ?? activeLine.nodes[0],
    [activeLine, selectedNodeId]
  )

  const activeQuestion = useMemo(
    () => REVIEW_QUESTIONS.find((q) => q.id === activeQuestionId) ?? null,
    [activeQuestionId]
  )

  const loadLiveRuns = useCallback(
    async (focusMessageId?: string) => {
      if (!liveAvailable) return
      const seq = ++liveReqSeqRef.current
      setLiveLoading(true)
      setLiveError(null)
      try {
        const res = await fetchLiveRecentRuns({
          messageId: focusMessageId,
          size: 20,
        })
        if (seq !== liveReqSeqRef.current) return
        setLiveRuns(res.runs)
        if (focusMessageId && res.runs.length > 0) {
          setSelectedRunId(res.runs[0].runId)
        }
      } catch (err) {
        if (seq !== liveReqSeqRef.current) return
        const msg = err instanceof Error ? err.message : '读取实时只读流水失败'
        setLiveError(msg)
        toast.error(msg)
      } finally {
        if (seq === liveReqSeqRef.current) {
          setLiveLoading(false)
        }
      }
    },
    [liveAvailable]
  )

  // Handle URL ?messageId=... deep link from MessageRecordsPage
  useEffect(() => {
    const qMsgId = searchParams.get('messageId')
    if (!qMsgId) return
    const inSnapshot = bundledSnapshot.runs.find(
      (r) => r.messageId === qMsgId || r.runId === qMsgId
    )
    if (inSnapshot) {
      setSourceMode('snapshot')
      setSelectedRunId(inSnapshot.runId)
      setActiveLineId(inSnapshot.primaryLineId)
      setEvidenceOpen(true)
    } else if (liveAvailable) {
      setSourceMode('live')
      void loadLiveRuns(qMsgId)
      setEvidenceOpen(true)
    }
  }, [searchParams, bundledSnapshot.runs, liveAvailable, loadLiveRuns])

  // Switch source mode cleanly
  const handleSourceModeChange = (mode: DataSourceMode) => {
    if (mode === 'live' && !liveAvailable) return
    setSourceMode(mode)
    setSelectedRunId(null)
    if (mode === 'live') {
      void loadLiveRuns()
    }
  }

  const handleUploadSnapshotFile = async (file: File) => {
    try {
      const text = await file.text()
      const parsed = parseUploadedSnapshot(text)
      setUploadedSnapshot(parsed)
      setSourceMode('uploaded')
      setSelectedRunId(null)
      toast.success(`已导入脱敏快照：${parsed.runs.length} 条实测运行`)
    } catch (err) {
      toast.error(err instanceof Error ? err.message : '快照解析失败')
    }
  }

  const handleSelectLine = (lineId: BusinessLineId) => {
    setActiveLineId(lineId)
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev)
      next.set('line', lineId)
      return next
    }, { replace: true })
  }

  const handleSelectNode = (nodeId: string) => {
    setSelectedNodeIdByLine((prev) => ({ ...prev, [activeLineId]: nodeId }))
    if (rightCollapsed) setRightCollapsed(false)
  }

  const handleSelectRun = (runId: string | null) => {
    // Switching runs clears previous highlight automatically via derived evaluation,
    // while strictly PRESERVING the currently selected node!
    setSelectedRunId(runId)
    if (runId) {
      setSimulationEnabled(false)
      setPureSpecMode(false)
      setEvidenceOpen(true)
    }
  }

  const handleSelectRunById = (runId: string) => {
    const found = availableRuns.find((r) => r.runId === runId || r.messageId === runId)
    if (!found && sourceMode !== 'snapshot') {
      const inBundled = bundledSnapshot.runs.find((r) => r.runId === runId)
      if (inBundled) {
        setSourceMode('snapshot')
        setSelectedRunId(inBundled.runId)
        setEvidenceOpen(true)
        return
      }
    }
    if (found) {
      setSelectedRunId(found.runId)
      setSimulationEnabled(false)
      setPureSpecMode(false)
      setEvidenceOpen(true)
    } else {
      toast.info(`未在当前数据源中找到运行 ${runId}`)
    }
  }

  const handleSelectQuestion = (q: ReviewQuestionSpec) => {
    setBackOrigin({
      label: `${activeLine.shortName} · ${selectedNode.label}`,
      lineId: activeLineId,
      nodeId: selectedNode.id,
      questionId: activeQuestionId,
      runId: selectedRunId,
    })
    setPureSpecMode(false)
    setActiveQuestionId(q.id)
    setActiveLineId(q.lineId)
    setSelectedNodeIdByLine((prev) => ({ ...prev, [q.lineId]: q.nodeId }))
    setRightCollapsed(false)
  }

  const handleSelectQuestionById = (questionId: string) => {
    const q = REVIEW_QUESTIONS.find((item) => item.id === questionId)
    if (q) handleSelectQuestion(q)
  }

  const handleJumpToNodeFromEvidence = (
    lineId: BusinessLineId,
    nodeId: string,
    originLabel: string
  ) => {
    setBackOrigin({
      label: originLabel,
      lineId: activeLineId,
      nodeId: selectedNode.id,
      questionId: activeQuestionId,
      runId: selectedRunId,
    })
    setActiveLineId(lineId)
    setSelectedNodeIdByLine((prev) => ({ ...prev, [lineId]: nodeId }))
    setRightCollapsed(false)
  }

  const handleGoBack = () => {
    if (!backOrigin) return
    setActiveLineId(backOrigin.lineId)
    setSelectedNodeIdByLine((prev) => ({
      ...prev,
      [backOrigin.lineId]: backOrigin.nodeId,
    }))
    setActiveQuestionId(backOrigin.questionId ?? null)
    setBackOrigin(null)
  }

  const handleTogglePureSpecMode = () => {
    setPureSpecMode((prev) => {
      const next = !prev
      if (next) {
        setSelectedRunId(null)
        setActiveQuestionId(null)
        setEvidenceOpen(false)
      }
      return next
    })
  }

  // Evaluate selected run OR static simulation on current line
  const evaluation = useMemo(() => {
    if (!pureSpecMode && selectedRun) {
      return evaluateRunOnLine(selectedRun, activeLine)
    }
    if (simulationEnabled) {
      return evaluateStaticSimulation(simulationInput, activeLine)
    }
    return null
  }, [pureSpecMode, selectedRun, activeLine, simulationEnabled, simulationInput])

  const timeline = useMemo(() => {
    if (!selectedRun) return []
    return buildTimelineEvents(selectedRun, activeSnapshot.circuitBreakerEvents)
  }, [selectedRun, activeSnapshot.circuitBreakerEvents])

  const selectedNodeEval = evaluation?.nodeStates[selectedNode.id] ?? null

  return (
    <div className="flex h-[calc(100vh-48px)] min-h-[620px] flex-col bg-[#F6F7F9] overflow-hidden">
      {/* Top 1-Row Workbench Toolbar */}
      <WorkbenchHeader
        sourceMode={sourceMode}
        onSourceModeChange={handleSourceModeChange}
        liveAvailable={liveAvailable}
        liveLoading={liveLoading}
        liveError={liveError}
        onRefreshLive={() => void loadLiveRuns()}
        onUploadSnapshotFile={(f) => void handleUploadSnapshotFile(f)}
        runs={availableRuns}
        selectedRunId={selectedRunId}
        onSelectRun={handleSelectRun}
        pureSpecMode={pureSpecMode}
        onTogglePureSpecMode={handleTogglePureSpecMode}
        backOrigin={backOrigin}
        onGoBack={handleGoBack}
        onOpenHandoff={() => setHandoffOpen(true)}
        gitCommit={activeSnapshot.gitCommit}
      />

      {/* Middle 3-Pane Workspace: L1 Panorama | L2 Flow Canvas | L3/L4 Node Inspector */}
      <div className="flex min-h-0 flex-1 flex-col lg:flex-row overflow-hidden">
        <PanoramaSidebar
          collapsed={leftCollapsed}
          onToggleCollapse={() => setLeftCollapsed((c) => !c)}
          activeLineId={activeLineId}
          onSelectLine={handleSelectLine}
          runs={availableRuns}
          pureSpecMode={pureSpecMode}
          activeQuestionId={activeQuestionId}
          onSelectQuestion={handleSelectQuestion}
        />

        <FlowCanvas
          line={activeLine}
          selectedNodeId={selectedNode.id}
          onSelectNode={handleSelectNode}
          selectedRun={pureSpecMode ? null : selectedRun}
          evaluation={evaluation}
          pureSpecMode={pureSpecMode}
          simulationEnabled={simulationEnabled}
          onToggleSimulation={() => setSimulationEnabled((v) => !v)}
          simulationInput={simulationInput}
          onChangeSimulationInput={setSimulationInput}
          onSelectRunById={handleSelectRunById}
          onSelectQuestionById={handleSelectQuestionById}
        />

        <NodeInspector
          collapsed={rightCollapsed}
          onToggleCollapse={() => setRightCollapsed((c) => !c)}
          node={selectedNode}
          nodeEval={selectedNodeEval}
          selectedRun={pureSpecMode ? null : selectedRun}
          pureSpecMode={pureSpecMode}
          activeQuestion={activeQuestion}
          onJumpToLine={handleSelectLine}
          onSelectRunById={handleSelectRunById}
          onSelectQuestion={handleSelectQuestion}
          onOpenEvidenceDrawer={() => setEvidenceOpen(true)}
        />
      </div>

      {/* Bottom Collapsible Multi-Source Evidence & Global Distribution Drawer */}
      {!pureSpecMode && (
        <EvidenceDrawer
          open={evidenceOpen}
          onToggleOpen={() => setEvidenceOpen((o) => !o)}
          snapshot={activeSnapshot}
          selectedRun={selectedRun}
          evaluation={evaluation}
          timeline={timeline}
          onSelectRunById={handleSelectRunById}
          onJumpToNode={handleJumpToNodeFromEvidence}
        />
      )}

      {/* Sanitized Handoff Context Dialog */}
      <HandoffDialog
        open={handoffOpen}
        onOpenChange={setHandoffOpen}
        gitCommit={activeSnapshot.gitCommit}
        lineName={activeLine.name}
        nodeLabel={selectedNode.label}
        question={activeQuestion}
        run={selectedRun}
        verdictSummary={evaluation?.verdictSummary ?? ''}
        evidenceGaps={evaluation?.evidenceGaps ?? []}
      />
    </div>
  )
}
