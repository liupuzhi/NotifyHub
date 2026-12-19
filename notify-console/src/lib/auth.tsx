import React, { createContext, useCallback, useContext, useEffect, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { adminApi, getStoredToken, setStoredToken, setUnauthorizedListener } from './api'
import type { AdminCapabilities } from './types'

interface AuthContextValue {
  capabilities: AdminCapabilities | null
  username: string | null
  authenticated: boolean
  bootstrapping: boolean
  bootstrapError: string | null
  login: (username: string, password: string) => Promise<void>
  logout: () => void
  retryBootstrap: () => void
}

const AuthContext = createContext<AuthContextValue | null>(null)

export function AuthProvider({ children }: { children: React.ReactNode }) {
  const queryClient = useQueryClient()
  const [capabilities, setCapabilities] = useState<AdminCapabilities | null>(null)
  const [username, setUsername] = useState<string | null>(null)
  const [authenticated, setAuthenticated] = useState(false)
  const [bootstrapping, setBootstrapping] = useState(true)
  const [bootstrapError, setBootstrapError] = useState<string | null>(null)

  const logout = useCallback(() => {
    setStoredToken(null)
    setUsername(null)
    setAuthenticated(false)
    queryClient.clear()
  }, [queryClient])

  useEffect(() => {
    setUnauthorizedListener(() => {
      setUsername(null)
      setAuthenticated(false)
      queryClient.clear()
    })
    return () => setUnauthorizedListener(null)
  }, [queryClient])

  const bootstrap = useCallback(async () => {
    setBootstrapping(true)
    setBootstrapError(null)
    try {
      const caps = await adminApi.getCapabilities()
      setCapabilities(caps)

      if (!caps.authEnabled) {
        try {
          const me = await adminApi.getMe()
          setUsername(me.username)
        } catch {
          setUsername('admin')
        }
        setAuthenticated(true)
        return
      }

      const token = getStoredToken()
      if (!token) {
        setAuthenticated(false)
        setUsername(null)
        return
      }

      try {
        const me = await adminApi.getMe()
        setUsername(me.username)
        setAuthenticated(true)
      } catch {
        setStoredToken(null)
        setAuthenticated(false)
        setUsername(null)
      }
    } catch (err) {
      setBootstrapError(err instanceof Error ? err.message : '无法连接管理端服务')
    } finally {
      setBootstrapping(false)
    }
  }, [])

  useEffect(() => {
    void bootstrap()
  }, [bootstrap])

  const login = useCallback(async (user: string, password: string) => {
    const resp = await adminApi.login(user, password)
    setStoredToken(resp.token)
    setUsername(resp.username)
    setAuthenticated(true)
  }, [])

  return (
    <AuthContext.Provider
      value={{
        capabilities,
        username,
        authenticated,
        bootstrapping,
        bootstrapError,
        login,
        logout,
        retryBootstrap: bootstrap,
      }}
    >
      {children}
    </AuthContext.Provider>
  )
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext)
  if (!ctx) {
    throw new Error('useAuth must be used inside AuthProvider')
  }
  return ctx
}
