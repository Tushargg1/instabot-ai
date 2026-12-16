import { useState, useCallback, useEffect } from 'react'
import { apiClient } from '../api/client'

export function useAuth() {
  const [isAuthenticated, setIsAuthenticated] = useState(false)
  const [isCheckingAuth, setIsCheckingAuth] = useState(true)
  const [username, setUsername] = useState('')
  const [role, setRole] = useState('')

  useEffect(() => {
    // Purge legacy localStorage auth keys
    try {
      localStorage.removeItem('token')
      localStorage.removeItem('username')
      localStorage.removeItem('role')
    } catch { /* ignore */ }

    let active = true
    apiClient.getSession()
      .then(res => {
        if (!active) return
        setIsAuthenticated(true)
        setUsername(res.username)
        setRole(res.role)
      })
      .catch(() => {
        if (!active) return
        setIsAuthenticated(false)
        setUsername('')
        setRole('')
      })
      .finally(() => {
        if (active) setIsCheckingAuth(false)
      })

    const onExpired = () => {
      setIsAuthenticated(false)
      setUsername('')
      setRole('')
    }
    window.addEventListener('auth:expired', onExpired)
    return () => {
      active = false
      window.removeEventListener('auth:expired', onExpired)
    }
  }, [])

  const login = useCallback(async (user: string, password: string) => {
    const response = await apiClient.login(user, password)
    setIsAuthenticated(true)
    setUsername(response.username)
    setRole(response.role)
  }, [])

  const register = useCallback(async (user: string, password: string, email?: string, displayName?: string) => {
    const response = await apiClient.register(user, password, email, displayName)
    setIsAuthenticated(true)
    setUsername(response.username)
    setRole(response.role)
  }, [])

  const demoLogin = useCallback(async () => {
    const response = await apiClient.demoLogin()
    setIsAuthenticated(true)
    setUsername(response.username)
    setRole(response.role)
  }, [])

  const logout = useCallback(() => {
    apiClient.logoutSession().catch(() => { /* ignore */ })
    setIsAuthenticated(false)
    setUsername('')
    setRole('')
  }, [])

  return { isAuthenticated, isCheckingAuth, username, role, login, register, demoLogin, logout }
}
