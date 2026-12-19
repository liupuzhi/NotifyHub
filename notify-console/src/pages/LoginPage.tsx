import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { z } from 'zod'
import { zodResolver } from '@hookform/resolvers/zod'
import { LockKeyhole, Radio } from 'lucide-react'
import { useAuth } from '@/lib/auth'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'

const loginSchema = z.object({
  username: z.string().trim().min(1, '请输入管理员账号'),
  password: z.string().min(1, '请输入密码'),
})

type LoginFormValues = z.infer<typeof loginSchema>

export function LoginPage() {
  const { login, capabilities } = useAuth()
  const [serverError, setServerError] = useState<string | null>(null)

  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<LoginFormValues>({
    resolver: zodResolver(loginSchema),
    defaultValues: { username: 'admin', password: '' },
  })

  const onSubmit = async (values: LoginFormValues) => {
    setServerError(null)
    try {
      await login(values.username, values.password)
    } catch (err) {
      setServerError(err instanceof Error ? err.message : '登录失败，请检查凭据')
    }
  }

  return (
    <div
      className="flex min-h-screen flex-col items-center justify-center bg-[#F6F7F9] px-4"
      style={{
        backgroundImage:
          'linear-gradient(to right, rgba(226,230,236,0.55) 1px, transparent 1px), linear-gradient(to bottom, rgba(226,230,236,0.55) 1px, transparent 1px)',
        backgroundSize: '32px 32px',
      }}
    >
      <div className="w-full max-w-[380px] rounded-[6px] border border-[#E2E6EC] bg-white">
        <div className="border-b border-[#E2E6EC] bg-[#F6F7F9] px-6 py-4">
          <div className="flex items-center gap-2.5">
            <div className="flex h-8 w-8 items-center justify-center rounded-[4px] bg-[#1D4ED8] text-white">
              <Radio className="h-4 w-4" />
            </div>
            <div>
              <h1 className="text-[16px] font-semibold text-[#0F172A] leading-5">
                NotifyHub 管理台
              </h1>
              <p className="text-[12px] text-[#64748B]">
                企业级消息触达运营与容灾调度控制台
              </p>
            </div>
          </div>
        </div>

        <form onSubmit={handleSubmit(onSubmit)} className="space-y-4 px-6 py-5">
          <div>
            <label htmlFor="username" className="mb-1.5 block text-[13px] font-medium text-[#0F172A]">
              管理员账号
            </label>
            <Input
              id="username"
              autoComplete="username"
              placeholder="输入管理员用户名"
              className="h-9 font-telemetry"
              {...register('username')}
            />
            {errors.username && (
              <p className="mt-1 text-[12px] text-[#DC2626]">{errors.username.message}</p>
            )}
          </div>

          <div>
            <label htmlFor="password" className="mb-1.5 block text-[13px] font-medium text-[#0F172A]">
              登录密码
            </label>
            <Input
              id="password"
              type="password"
              autoComplete="current-password"
              placeholder="输入登录密码"
              className="h-9"
              {...register('password')}
            />
            {errors.password && (
              <p className="mt-1 text-[12px] text-[#DC2626]">{errors.password.message}</p>
            )}
          </div>

          {serverError && (
            <div className="rounded-[4px] border border-[#FECACA] bg-[#FEF2F2] px-3 py-2 text-[12px] text-[#B91C1C]">
              {serverError}
            </div>
          )}

          <Button
            type="submit"
            variant="primary"
            size="lg"
            disabled={isSubmitting}
            className="w-full"
          >
            <LockKeyhole className="h-3.5 w-3.5" />
            <span>{isSubmitting ? '正在验证凭据...' : '登录管理台'}</span>
          </Button>
        </form>

        <div className="flex items-center justify-between border-t border-[#E2E6EC] bg-[#F6F7F9] px-6 py-2.5 text-[11px] text-[#64748B]">
          <span className="font-telemetry">/api/v1/admin/** · JWT</span>
          <span className="font-telemetry">
            {capabilities?.chaosLabEnabled ? 'Ops + Chaos Lab' : 'Ops Plane Only'}
          </span>
        </div>
      </div>
    </div>
  )
}
