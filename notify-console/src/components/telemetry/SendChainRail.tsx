import { CheckCircle2, Circle, ShieldAlert } from 'lucide-react'
import { cn } from '@/lib/cn'

export interface SendChainEvaluation {
  status: 'idle' | 'submitting' | 'accepted' | 'rejected'
  errorCode?: number
  errorMessage?: string
  messageId?: string
}

interface GateDef {
  step: number
  name: string
  hint: string
}

const GATES: GateDef[] = [
  { step: 1, name: '参数校验', hint: '格式与必填' },
  { step: 2, name: 'SETNX 防重', hint: 'bizId 24h 锁' },
  { step: 3, name: '模板缓存渲染', hint: 'L1/L2 与变量' },
  { step: 4, name: '敏感词与计费', hint: 'DFA / 70-67' },
  { step: 5, name: '渠道黑名单', hint: '高优跳过策略' },
  { step: 6, name: 'MQ 分级入队', hint: '高低优隔离投递' },
]

function resolveFailedStep(errorCode?: number, errorMessage?: string): number {
  if (!errorCode) return 6
  switch (errorCode) {
    case 4001:
      // 手机号/邮箱格式校验与渲染超长发生在第 3 关，参数必填为空发生在第 1 关
      if (
        errorMessage &&
        (errorMessage.includes('手机号') ||
          errorMessage.includes('邮箱') ||
          errorMessage.includes('渲染') ||
          errorMessage.includes('标量'))
      ) {
        return 3
      }
      return 1
    case 4005:
      return 2
    case 4002:
    case 4003:
    case 4004:
      return 3
    case 4007:
    case 4010:
      return 4
    case 4006:
      return 5
    default:
      return 6
  }
}

export function SendChainRail({ evaluation }: { evaluation: SendChainEvaluation }) {
  const failedStep =
    evaluation.status === 'rejected'
      ? resolveFailedStep(evaluation.errorCode, evaluation.errorMessage)
      : null

  return (
    <div className="panel-surface p-4">
      <div className="mb-3 flex items-center justify-between gap-2">
        <h3 className="text-[14px] font-semibold text-[#0F172A]">入口责任链 6 关闸门</h3>
        {evaluation.status === 'accepted' && (
          <span className="inline-flex items-center gap-1 rounded-[2px] border border-[#A7F3D0] bg-[#ECFDF5] px-2 py-0.5 font-telemetry text-[11px] font-semibold text-[#047857]">
            code=0 全部放行
          </span>
        )}
        {evaluation.status === 'rejected' && (
          <span className="inline-flex items-center gap-1 rounded-[2px] border border-[#FECACA] bg-[#FEF2F2] px-2 py-0.5 font-telemetry text-[11px] font-semibold text-[#B91C1C]">
            code={evaluation.errorCode} 在第 {failedStep} 关拦截
          </span>
        )}
        {evaluation.status === 'idle' && (
          <span className="text-[12px] text-[#64748B]">提交测试消息后实时定位执行路径</span>
        )}
      </div>

      <div className="grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-6">
        {GATES.map((gate) => {
          let state: 'idle' | 'passed' | 'blocked' = 'idle'
          if (evaluation.status === 'accepted') {
            state = 'passed'
          } else if (evaluation.status === 'rejected' && failedStep !== null) {
            if (gate.step < failedStep) state = 'passed'
            else if (gate.step === failedStep) state = 'blocked'
          }

          return (
            <div
              key={gate.step}
              className={cn(
                'flex flex-col justify-between rounded-[4px] border px-2.5 py-2 transition-colors',
                state === 'passed'
                  ? 'border-[#A7F3D0] bg-[#ECFDF5]/70'
                  : state === 'blocked'
                    ? 'border-[#DC2626] bg-[#FEF2F2]'
                    : 'border-[#E2E6EC] bg-[#F6F7F9]'
              )}
            >
              <div className="flex items-center justify-between gap-1">
                <span
                  className={cn(
                    'font-telemetry text-[11px] font-semibold',
                    state === 'passed'
                      ? 'text-[#059669]'
                      : state === 'blocked'
                        ? 'text-[#DC2626]'
                        : 'text-[#64748B]'
                  )}
                >
                  0{gate.step}
                </span>
                {state === 'passed' ? (
                  <CheckCircle2 className="h-3.5 w-3.5 text-[#059669]" />
                ) : state === 'blocked' ? (
                  <ShieldAlert className="h-3.5 w-3.5 text-[#DC2626]" />
                ) : (
                  <Circle className="h-3.5 w-3.5 text-[#CBD2DC]" />
                )}
              </div>
              <div className="mt-1.5">
                <div
                  className={cn(
                    'text-[12px] font-semibold leading-4',
                    state === 'blocked' ? 'text-[#991B1B]' : 'text-[#0F172A]'
                  )}
                >
                  {gate.name}
                </div>
                <div className="mt-0.5 text-[11px] text-[#64748B]">{gate.hint}</div>
              </div>
            </div>
          )
        })}
      </div>

      {evaluation.status === 'rejected' && (
        <div className="mt-3 rounded-[4px] border border-[#FECACA] bg-[#FEF2F2] px-3 py-2.5 text-[13px] text-[#991B1B]">
          <div className="flex flex-wrap items-center gap-2 font-medium">
            <span className="font-telemetry rounded-[2px] bg-[#DC2626] px-1.5 py-0.5 text-[11px] text-white">
              {evaluation.errorCode}
            </span>
            <span>{evaluation.errorMessage}</span>
          </div>
          <p className="mt-1 text-[12px] text-[#B91C1C]">
            {evaluation.errorCode === 4005
              ? '命中 Redis SETNX 幂等防重锁（24h 内同 bizId 拒绝重发），不会产生重复发送流水。'
              : '前置风控或校验拦截已自动释放 bizId 防重键，不会写入 msg_record 流水表；修正参数后可用同一 bizId 重试。'}
          </p>
        </div>
      )}
    </div>
  )
}
