import { useEffect, useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import {
  Bell,
  BookmarkCheck,
  Calendar,
  CheckCircle2,
  Clock,
  Eye,
  EyeOff,
  ExternalLink,
  Film,
  Instagram,
  KeyRound,
  Languages,
  Lock,
  LogOut,
  Play,
  Plus,
  RefreshCw,
  Search,
  Send,
  Sparkles,
  Trash2,
} from 'lucide-react'
import { CardSkeletonGrid, InlineSpinner, Loader } from '../components/Loader'

const AUTH_STEP_KEY = 'portal_auth_step'
const AUTH_USER_KEY = 'portal_auth_username'
const AUTH_MODE_KEY = 'portal_auth_mode'

function getPortalTabFromUrl(): 'reels' | 'reminders' {
  const path = window.location.pathname.toLowerCase()
  const params = new URLSearchParams(window.location.search)
  if (path.endsWith('/reminders') || params.get('tab') === 'reminders') {
    return 'reminders'
  }
  return 'reels'
}

interface PortalUser {
  igsid: string
  username: string
  displayName: string
  profilePicUrl: string
  totalReels: number
  pendingReminders: number
  sentReminders: number
  hasPassword?: boolean
  canSetPasswordWithoutCurrent?: boolean
}

interface PortalReel {
  reelId: string
  sourceUrl: string
  thumbnailUrl?: string | null
  platform: string
  creatorUsername?: string
  processingStatus: string
  requestedAt: string
  replyStatus: string
  title: string
  summary?: string | null
  language?: string | null
  keyPoints: string[]
  actionItems: string[]
  tools: string[]
  topics: string[]
  titleEn?: string | null
  summaryEn?: string | null
  keyPointsEn?: string[]
  actionItemsEn?: string[]
  toolsEn?: string[]
  resourceUrl?: string | null
  resourceStatus?: string | null
  knowledgeItems: Array<{
    id: string
    category: string
    title: string
    summary: string
    keyData: string
  }>
}

interface PortalReminder {
  id: string
  reelId?: string | null
  reelTitle?: string | null
  title: string
  description?: string | null
  actionUrl?: string | null
  deadlineAt?: string | null
  remindAt: string
  status: 'PENDING' | 'SENT' | 'COMPLETED' | 'CANCELLED' | 'FAILED'
  source: string
  sentAt?: string | null
  lastError?: string | null
  createdAt: string
}

async function portalFetch<T>(path: string, options: RequestInit = {}): Promise<T> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...((options.headers as Record<string, string>) || {}),
  }

  const res = await fetch(`/api${path}`, {
    ...options,
    headers,
    credentials: 'include',
  })
  if (!res.ok) {
    let msg = `Request failed (${res.status})`
    try {
      const data = await res.json() as { error?: string; message?: string }
      msg = data.error || data.message || msg
    } catch { /* ignore */ }
    throw new Error(msg)
  }
  if (res.status === 204) return undefined as T
  return res.json() as Promise<T>
}

function ReelThumbnailPreview({ reel }: { reel: PortalReel }) {
  const [failed, setFailed] = useState(false)
  const thumbSrc = reel.thumbnailUrl ? (reel.thumbnailUrl.startsWith('/api') ? reel.thumbnailUrl : `/api/public/thumbnails/${reel.reelId}`) : `/api/public/thumbnails/${reel.reelId}`

  const inner = (
    <div className="relative w-24 h-36 sm:w-28 sm:h-40 rounded-xl overflow-hidden bg-gradient-to-br from-slate-900 via-indigo-950 to-purple-950 border border-slate-200 shrink-0 group shadow-sm">
      {!failed ? (
        <img
          src={thumbSrc}
          alt={reel.title}
          loading="lazy"
          onError={() => setFailed(true)}
          className="w-full h-full object-cover group-hover:scale-105 transition duration-300"
        />
      ) : (
        <div className="w-full h-full flex flex-col items-center justify-center text-white/70 p-2 text-center">
          <Film className="w-6 h-6 mb-1 opacity-80" />
          <span className="text-[10px] font-medium uppercase tracking-wider">{reel.platform || 'REEL'}</span>
        </div>
      )}
      <div className="absolute inset-0 bg-gradient-to-t from-black/50 via-transparent to-transparent opacity-80 group-hover:opacity-100 transition" />
      <div className="absolute bottom-2 right-2 w-7 h-7 rounded-full bg-white/90 text-slate-900 flex items-center justify-center shadow">
        <Play className="w-3.5 h-3.5 fill-current ml-0.5" />
      </div>
    </div>
  )

  if (isSafeHttpUrl(reel.sourceUrl)) {
    return (
      <a href={reel.sourceUrl} target="_blank" rel="noopener noreferrer" title="Open Original Reel">
        {inner}
      </a>
    )
  }
  return inner
}

function isSafeHttpUrl(url?: string | null): boolean {
  if (!url) return false
  try {
    const parsed = new URL(url)
    return parsed.protocol === 'http:' || parsed.protocol === 'https:'
  } catch {
    return false
  }
}

function toLocalDateTimeInput(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export default function UserPortalPage() {
  const [authenticated, setAuthenticated] = useState(false)
  const [checkingSession, setCheckingSession] = useState(true)

  // Auth flow states (persisted across refresh while waiting for DM code)
  const [loginMode, setLoginModeState] = useState<'dm' | 'password'>(() => {
    if (sessionStorage.getItem(AUTH_STEP_KEY) === 'otp') return 'dm'
    return sessionStorage.getItem(AUTH_MODE_KEY) === 'password' ? 'password' : 'dm'
  })
  const [step, setStep] = useState<'username' | 'otp'>(() =>
    sessionStorage.getItem(AUTH_STEP_KEY) === 'otp' ? 'otp' : 'username'
  )
  const [igUsername, setIgUsername] = useState(() => sessionStorage.getItem(AUTH_USER_KEY) || '')
  const [password, setPassword] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [otpCode, setOtpCode] = useState('')
  const [authMessage, setAuthMessage] = useState('')
  const [authError, setAuthError] = useState('')
  const [authLoading, setAuthLoading] = useState(false)

  const setLoginMode = (mode: 'dm' | 'password') => {
    setLoginModeState(mode)
    sessionStorage.setItem(AUTH_MODE_KEY, mode)
    setAuthError('')
    setAuthMessage('')
  }

  // Password management modal states
  const [showPasswordModal, setShowPasswordModal] = useState(false)
  const [currentPassword, setCurrentPassword] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [passwordError, setPasswordError] = useState('')
  const [savingPassword, setSavingPassword] = useState(false)

  // Dashboard states
  const [user, setUser] = useState<PortalUser | null>(null)
  const [reels, setReels] = useState<PortalReel[]>([])
  const [reminders, setReminders] = useState<PortalReminder[]>([])
  const [loadingData, setLoadingData] = useState(false)
  const [dataError, setDataError] = useState('')
  const [activeTab, setActiveTabState] = useState<'reels' | 'reminders'>(getPortalTabFromUrl)
  const [searchQuery, setSearchQuery] = useState('')
  const [englishModeMap, setEnglishModeMap] = useState<Record<string, boolean>>({})
  const [translatingIds, setTranslatingIds] = useState<Record<string, boolean>>({})

  const setActiveTab = (tab: 'reels' | 'reminders') => {
    setActiveTabState(tab)
    const targetPath = tab === 'reminders' ? '/portal/reminders' : '/portal/reels'
    if (window.location.pathname !== targetPath) {
      window.history.pushState(null, '', targetPath)
    }
  }

  useEffect(() => {
    const onPopState = () => setActiveTabState(getPortalTabFromUrl())
    window.addEventListener('popstate', onPopState)
    return () => window.removeEventListener('popstate', onPopState)
  }, [])

  // Create Reminder modal / form states
  const [showNewReminder, setShowNewReminder] = useState(false)
  const [remTitle, setRemTitle] = useState('')
  const [remDesc, setRemDesc] = useState('')
  const [remUrl, setRemUrl] = useState('')
  const [remReelId, setRemReelId] = useState<string>('')
  const [remDeadline, setRemDeadline] = useState('')
  const [remRemindAt, setRemRemindAt] = useState(() => toLocalDateTimeInput(new Date(Date.now() + 3600_000)))
  const [savingReminder, setSavingReminder] = useState(false)
  const [remFeedback, setRemFeedback] = useState('')

  const loadPortalData = async () => {
    setLoadingData(true)
    setDataError('')
    try {
      const [meData, reelsData, remindersData] = await Promise.all([
        portalFetch<PortalUser>('/portal/me'),
        portalFetch<PortalReel[]>('/portal/reels'),
        portalFetch<PortalReminder[]>('/portal/reminders'),
      ])
      setUser(meData)
      setReels(reelsData)
      setReminders(remindersData)
      setAuthenticated(true)
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : 'Session expired'
      if (msg.includes('401') || msg.includes('403') || msg.toLowerCase().includes('unauthorized') || msg.toLowerCase().includes('forbidden')) {
        setAuthenticated(false)
      } else {
        setDataError(msg)
      }
    } finally {
      setLoadingData(false)
    }
  }

  useEffect(() => {
    try { localStorage.removeItem('portal_token') } catch { /* ignore */ }
    loadPortalData().finally(() => setCheckingSession(false))
  }, [])

  const handleRequestOtp = async (e: React.FormEvent) => {
    e.preventDefault()
    setAuthError('')
    setAuthMessage('')
    setAuthLoading(true)
    try {
      const res = await portalFetch<{ message: string; username: string }>('/public/portal-auth/request-otp', {
        method: 'POST',
        body: JSON.stringify({ username: igUsername }),
      })
      setIgUsername(res.username)
      setAuthMessage(res.message)
      sessionStorage.setItem(AUTH_USER_KEY, res.username)
      sessionStorage.setItem(AUTH_STEP_KEY, 'otp')
      setStep('otp')
    } catch (err: unknown) {
      setAuthError(err instanceof Error ? err.message : 'Could not send verification code')
    } finally {
      setAuthLoading(false)
    }
  }

  const handleVerifyOtp = async (e: React.FormEvent) => {
    e.preventDefault()
    setAuthError('')
    setAuthLoading(true)
    try {
      await portalFetch<{ authenticated?: boolean }>('/public/portal-auth/verify-otp', {
        method: 'POST',
        body: JSON.stringify({ username: igUsername, code: otpCode }),
      })
      sessionStorage.removeItem(AUTH_STEP_KEY)
      sessionStorage.removeItem(AUTH_USER_KEY)
      setOtpCode('')
      setAuthenticated(true)
      await loadPortalData()
    } catch (err: unknown) {
      setAuthError(err instanceof Error ? err.message : 'Invalid verification code')
    } finally {
      setAuthLoading(false)
    }
  }

  const handlePasswordLogin = async (e: React.FormEvent) => {
    e.preventDefault()
    setAuthError('')
    setAuthMessage('')
    setAuthLoading(true)
    try {
      await portalFetch<{ authenticated?: boolean }>('/public/portal-auth/login', {
        method: 'POST',
        body: JSON.stringify({ username: igUsername, password }),
      })
      sessionStorage.removeItem(AUTH_STEP_KEY)
      sessionStorage.removeItem(AUTH_USER_KEY)
      setPassword('')
      setAuthenticated(true)
      await loadPortalData()
    } catch (err: unknown) {
      setAuthError(err instanceof Error ? err.message : 'Invalid username or password')
    } finally {
      setAuthLoading(false)
    }
  }

  const handleSavePassword = async (e: React.FormEvent) => {
    e.preventDefault()
    setPasswordError('')
    if (newPassword.length < 8) {
      setPasswordError('Password must be at least 8 characters long.')
      return
    }
    if (newPassword !== confirmPassword) {
      setPasswordError('Passwords do not match.')
      return
    }
    setSavingPassword(true)
    try {
      await portalFetch('/portal/password', {
        method: 'POST',
        body: JSON.stringify({
          currentPassword: currentPassword || undefined,
          newPassword,
        }),
      })
      setShowPasswordModal(false)
      setCurrentPassword('')
      setNewPassword('')
      setConfirmPassword('')
      setRemFeedback('Password saved! You can now sign in with your Instagram username and password anytime.')
      await loadPortalData()
    } catch (err: unknown) {
      setPasswordError(err instanceof Error ? err.message : 'Could not update password')
    } finally {
      setSavingPassword(false)
    }
  }

  const handleLogout = async () => {
    try {
      await portalFetch('/public/portal-auth/logout', { method: 'POST' })
    } catch {
      // Ignore network errors while clearing client state
    }
    try { localStorage.removeItem('portal_token') } catch { /* ignore */ }
    sessionStorage.removeItem(AUTH_STEP_KEY)
    sessionStorage.removeItem(AUTH_USER_KEY)
    setAuthenticated(false)
    setUser(null)
    setReels([])
    setReminders([])
    setStep('username')
    setAuthMessage('')
    setAuthError('')
  }

  const openReminderForReel = (reel: PortalReel) => {
    const useEn = Boolean(englishModeMap[reel.reelId] && reel.titleEn)
    const activeTitle = useEn ? reel.titleEn! : reel.title
    const activeActions = useEn && reel.actionItemsEn?.length ? reel.actionItemsEn : reel.actionItems
    const activeSummary = useEn ? (reel.summaryEn || reel.summary) : reel.summary
    setRemReelId(reel.reelId)
    setRemTitle(activeTitle && activeTitle !== 'Processing Reel...' ? `Action: ${activeTitle}` : 'Follow up on Reel')
    setRemDesc(activeActions?.[0] || activeSummary || '')
    setRemUrl(reel.resourceUrl || reel.sourceUrl || '')
    setRemDeadline('')
    setRemRemindAt(toLocalDateTimeInput(new Date(Date.now() + 3600_000 * 3)))
    setShowNewReminder(true)
    setActiveTab('reminders')
  }

  const handleToggleReelLanguage = async (reel: PortalReel, toEnglish: boolean) => {
    if (!toEnglish) {
      setEnglishModeMap(prev => ({ ...prev, [reel.reelId]: false }))
      return
    }
    if (reel.titleEn && reel.summaryEn) {
      setEnglishModeMap(prev => ({ ...prev, [reel.reelId]: true }))
      return
    }
    setTranslatingIds(prev => ({ ...prev, [reel.reelId]: true }))
    setDataError('')
    try {
      const translated = await portalFetch<{
        titleEn: string
        summaryEn: string
        keyPointsEn: string[]
        actionItemsEn: string[]
        toolsEn: string[]
      }>(`/portal/reels/${reel.reelId}/translate-english`, { method: 'POST' })
      setReels(prev =>
        prev.map(r =>
          r.reelId === reel.reelId
            ? {
                ...r,
                titleEn: translated.titleEn,
                summaryEn: translated.summaryEn,
                keyPointsEn: translated.keyPointsEn || [],
                actionItemsEn: translated.actionItemsEn || [],
                toolsEn: translated.toolsEn || [],
              }
            : r
        )
      )
      setEnglishModeMap(prev => ({ ...prev, [reel.reelId]: true }))
    } catch (err: unknown) {
      setDataError(err instanceof Error ? err.message : 'Failed to translate Reel summary')
    } finally {
      setTranslatingIds(prev => ({ ...prev, [reel.reelId]: false }))
    }
  }

  const applyQuickTime = (hoursAhead: number) => {
    setRemRemindAt(toLocalDateTimeInput(new Date(Date.now() + hoursAhead * 3600_000)))
  }

  const handleCreateReminder = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!authenticated) return
    setSavingReminder(true)
    setRemFeedback('')
    try {
      await portalFetch('/portal/reminders', {
        method: 'POST',
        body: JSON.stringify({
          reelId: remReelId || null,
          title: remTitle,
          description: remDesc || null,
          actionUrl: remUrl || null,
          deadlineAt: remDeadline ? new Date(remDeadline).toISOString() : null,
          remindAt: new Date(remRemindAt).toISOString(),
        }),
      })
      setShowNewReminder(false)
      setRemTitle('')
      setRemDesc('')
      setRemUrl('')
      setRemReelId('')
      setRemDeadline('')
      setRemFeedback('Reminder scheduled! You will receive a DM on Instagram at the selected time.')
      await loadPortalData()
    } catch (err: unknown) {
      setDataError(err instanceof Error ? err.message : 'Failed to create reminder')
    } finally {
      setSavingReminder(false)
    }
  }

  const handleToggleReminderDone = async (r: PortalReminder) => {
    if (!authenticated) return
    const nextStatus = r.status === 'COMPLETED' ? 'PENDING' : 'COMPLETED'
    await portalFetch(`/portal/reminders/${r.id}`, {
      method: 'PATCH',
      body: JSON.stringify({ status: nextStatus }),
    })
    await loadPortalData()
  }

  const handleDeleteReminder = async (id: string) => {
    if (!authenticated) return
    await portalFetch(`/portal/reminders/${id}`, { method: 'DELETE' })
    await loadPortalData()
  }

  const handleDeleteReel = async (reelId: string) => {
    if (!authenticated) return
    try {
      await portalFetch(`/portal/reels/${reelId}`, { method: 'DELETE' })
      setReels(prev => prev.filter(r => r.reelId !== reelId))
      setRemFeedback('Removed Reel from your vault.')
    } catch (err: unknown) {
      setDataError(err instanceof Error ? err.message : 'Failed to delete Reel')
    }
  }

  const handleCleanupReels = async (mode: 'stuck' | 'older_than_7d') => {
    if (!authenticated) return
    try {
      const res = await portalFetch<{ deleted: number }>(`/portal/reels/cleanup?mode=${mode}`, { method: 'DELETE' })
      setRemFeedback(res.deleted > 0 ? `Cleaned up ${res.deleted} old/incomplete Reel(s).` : 'No old or incomplete Reels to clean up.')
      await loadPortalData()
    } catch (err: unknown) {
      setDataError(err instanceof Error ? err.message : 'Cleanup failed')
    }
  }

  const filteredReels = useMemo(() => {
    const q = searchQuery.trim().toLowerCase()
    if (!q) return reels
    return reels.filter(r =>
      (r.title || '').toLowerCase().includes(q) ||
      (r.titleEn || '').toLowerCase().includes(q) ||
      (r.summary || '').toLowerCase().includes(q) ||
      (r.summaryEn || '').toLowerCase().includes(q) ||
      (r.creatorUsername || '').toLowerCase().includes(q) ||
      (r.topics || []).some(t => t.toLowerCase().includes(q)) ||
      (r.tools || []).some(t => t.toLowerCase().includes(q))
    )
  }, [reels, searchQuery])

  if (checkingSession) {
    return (
      <div className="min-h-screen bg-gradient-to-br from-slate-950 via-indigo-950 to-fuchsia-950 flex flex-col items-center justify-center p-4">
        <div className="bg-white/95 backdrop-blur rounded-2xl shadow-2xl border border-white/20 px-8 py-4">
          <Loader label="Checking your Reel Vault session..." />
        </div>
      </div>
    )
  }

  // ============================================================================
  // UNAUTHENTICATED VIEW: INSTAGRAM USERNAME + DM OTP LOGIN
  // ============================================================================
  if (!authenticated) {
    return (
      <div className="min-h-screen bg-gradient-to-br from-slate-950 via-indigo-950 to-fuchsia-950 flex flex-col items-center justify-center p-4">
        <div className="max-w-md w-full bg-white/95 backdrop-blur rounded-2xl shadow-2xl border border-white/20 p-8">
          <div className="flex flex-col items-center text-center mb-6">
            <div className="w-14 h-14 rounded-2xl bg-gradient-to-tr from-amber-500 via-pink-600 to-purple-600 flex items-center justify-center text-white shadow-lg mb-4">
              <Instagram className="w-7 h-7" />
            </div>
            <h1 className="text-2xl font-bold text-gray-900">Your Personal Reel Vault</h1>
            <p className="text-sm text-gray-600 mt-1">
              Sign in with your password or verify once via Instagram DM code.
            </p>
          </div>

          <div className="grid grid-cols-2 gap-1.5 p-1 rounded-xl bg-slate-100 mb-5" role="tablist">
            <button
              type="button"
              onClick={() => setLoginMode('password')}
              className={`py-2 px-3 rounded-lg text-xs font-semibold flex items-center justify-center gap-1.5 transition ${
                loginMode === 'password'
                  ? 'bg-white text-slate-900 shadow-sm'
                  : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              <Lock className="w-3.5 h-3.5" />
              Password
            </button>
            <button
              type="button"
              onClick={() => setLoginMode('dm')}
              className={`py-2 px-3 rounded-lg text-xs font-semibold flex items-center justify-center gap-1.5 transition ${
                loginMode === 'dm'
                  ? 'bg-white text-slate-900 shadow-sm'
                  : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              <Send className="w-3.5 h-3.5" />
              Instagram DM Code
            </button>
          </div>

          {authError && (
            <div className="mb-4 p-3.5 rounded-xl bg-red-50 border border-red-200 text-red-700 text-sm space-y-2.5">
              <p>{authError}</p>
              {authError.toLowerCase().includes('dm code') && loginMode === 'password' && (
                <button
                  type="button"
                  onClick={() => setLoginMode('dm')}
                  className="px-3 py-1.5 rounded-lg bg-white border border-red-200 text-red-700 text-xs font-semibold hover:bg-red-100"
                >
                  Sign in with Instagram DM Code →
                </button>
              )}
              {authError.toLowerCase().includes('24 hours') && (
                <div className="flex flex-wrap gap-2 pt-1">
                  <a
                    href="https://ig.me/m/unireelverse.in?text=login"
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-gradient-to-r from-pink-600 to-purple-600 text-white text-xs font-semibold hover:opacity-95"
                  >
                    <Instagram className="w-3.5 h-3.5" />
                    Open DM &amp; Send &quot;login&quot;
                  </a>
                  <button
                    type="button"
                    onClick={() => {
                      if (igUsername.trim()) {
                        sessionStorage.setItem(AUTH_USER_KEY, igUsername.trim().replace(/^@+/, ''))
                        sessionStorage.setItem(AUTH_STEP_KEY, 'otp')
                        setAuthError('')
                        setStep('otp')
                      }
                    }}
                    className="px-3 py-1.5 rounded-lg bg-white border border-red-200 text-red-700 text-xs font-semibold hover:bg-red-100"
                  >
                    I got my code →
                  </button>
                </div>
              )}
            </div>
          )}
          {authMessage && (
            <div className="mb-4 p-3 rounded-xl bg-emerald-50 border border-emerald-200 text-emerald-800 text-sm">
              {authMessage}
            </div>
          )}

          {loginMode === 'password' ? (
            <form onSubmit={handlePasswordLogin} className="space-y-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">
                  Instagram Username
                </label>
                <div className="relative">
                  <span className="absolute left-3.5 top-2.5 text-gray-400 font-medium">@</span>
                  <input
                    type="text"
                    value={igUsername}
                    onChange={e => setIgUsername(e.target.value)}
                    placeholder="your_insta_handle"
                    className="w-full pl-8 pr-4 py-2.5 border border-gray-300 rounded-xl focus:ring-2 focus:ring-pink-500 focus:border-pink-500 outline-none"
                    required
                  />
                </div>
              </div>

              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">
                  Password
                </label>
                <div className="relative">
                  <Lock className="w-4 h-4 text-gray-400 absolute left-3.5 top-3" />
                  <input
                    type={showPassword ? 'text' : 'password'}
                    value={password}
                    onChange={e => setPassword(e.target.value)}
                    placeholder="Enter your password"
                    className="w-full pl-10 pr-10 py-2.5 border border-gray-300 rounded-xl focus:ring-2 focus:ring-pink-500 focus:border-pink-500 outline-none"
                    required
                    minLength={8}
                  />
                  <button
                    type="button"
                    onClick={() => setShowPassword(v => !v)}
                    className="absolute right-3 top-2.5 text-gray-400 hover:text-gray-600"
                    aria-label={showPassword ? 'Hide password' : 'Show password'}
                  >
                    {showPassword ? <EyeOff className="w-4 h-4" /> : <Eye className="w-4 h-4" />}
                  </button>
                </div>
              </div>

              <button
                type="submit"
                disabled={authLoading}
                className="w-full py-2.5 px-4 rounded-xl bg-gradient-to-r from-pink-600 to-purple-600 text-white font-semibold hover:opacity-95 disabled:opacity-50 flex items-center justify-center gap-2 transition"
              >
                {authLoading ? <InlineSpinner className="w-4 h-4" /> : <Lock className="w-4 h-4" />}
                {authLoading ? 'Signing In...' : 'Sign In with Password'}
              </button>

              <button
                type="button"
                onClick={() => setLoginMode('dm')}
                className="w-full text-xs text-gray-500 hover:text-gray-800 py-1"
              >
                First time or forgot password? Sign in with Instagram DM Code →
              </button>
            </form>
          ) : step === 'username' ? (
            <form onSubmit={handleRequestOtp} className="space-y-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">
                  Instagram Username
                </label>
                <div className="relative">
                  <span className="absolute left-3.5 top-2.5 text-gray-400 font-medium">@</span>
                  <input
                    type="text"
                    value={igUsername}
                    onChange={e => setIgUsername(e.target.value)}
                    placeholder="your_insta_handle"
                    className="w-full pl-8 pr-4 py-2.5 border border-gray-300 rounded-xl focus:ring-2 focus:ring-pink-500 focus:border-pink-500 outline-none"
                    required
                  />
                </div>
                <p className="mt-1.5 text-xs text-gray-500">
                  Make sure you&apos;ve sent at least one DM or Reel to our Instagram account first so we can message you.
                </p>
              </div>

              <button
                type="submit"
                disabled={authLoading}
                className="w-full py-2.5 px-4 rounded-xl bg-gradient-to-r from-pink-600 to-purple-600 text-white font-semibold hover:opacity-95 disabled:opacity-50 flex items-center justify-center gap-2 transition"
              >
                {authLoading ? <InlineSpinner className="w-4 h-4" /> : <Send className="w-4 h-4" />}
                {authLoading ? 'Sending DM Code...' : 'Send Code to My Instagram DM'}
              </button>
            </form>
          ) : (
            <form onSubmit={handleVerifyOtp} className="space-y-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">
                  6-Digit Verification Code from DM (@{igUsername})
                </label>
                <div className="relative">
                  <KeyRound className="w-4 h-4 text-gray-400 absolute left-3.5 top-3" />
                  <input
                    type="text"
                    inputMode="numeric"
                    maxLength={6}
                    value={otpCode}
                    onChange={e => setOtpCode(e.target.value.replace(/\D/g, ''))}
                    placeholder="123456"
                    className="w-full pl-10 pr-4 py-2.5 border border-gray-300 rounded-xl tracking-[0.35em] text-center text-lg font-mono focus:ring-2 focus:ring-pink-500 focus:border-pink-500 outline-none"
                    required
                  />
                </div>
              </div>

              <button
                type="submit"
                disabled={authLoading || otpCode.length < 6}
                className="w-full py-2.5 px-4 rounded-xl bg-gradient-to-r from-pink-600 to-purple-600 text-white font-semibold hover:opacity-95 disabled:opacity-50 flex items-center justify-center gap-2 transition"
              >
                {authLoading && <InlineSpinner className="w-4 h-4" />}
                {authLoading ? 'Verifying...' : 'Verify & Open My Vault'}
              </button>

              <button
                type="button"
                onClick={() => {
                  sessionStorage.removeItem(AUTH_STEP_KEY)
                  setStep('username')
                  setAuthError('')
                  setAuthMessage('')
                }}
                className="w-full text-sm text-gray-500 hover:text-gray-800 py-1"
              >
                Use a different username or resend code
              </button>
            </form>
          )}

          <div className="mt-6 pt-5 border-t border-gray-100 text-center space-y-2">
            <p className="text-xs text-gray-500">
              Only your own Reels, saved resources, and DM reminders are visible here.
            </p>
            <Link to="/" className="inline-block text-xs text-indigo-600 hover:underline font-medium">
              Admin Dashboard Login →
            </Link>
          </div>
        </div>
      </div>
    )
  }

  // ============================================================================
  // AUTHENTICATED USER PORTAL
  // ============================================================================
  return (
    <div className="min-h-screen bg-slate-50">
      {/* Top Navbar */}
      <header className="bg-white border-b border-slate-200 sticky top-0 z-20">
        <div className="max-w-6xl mx-auto px-4 sm:px-6 py-3.5 flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-3">
            <div className="w-10 h-10 rounded-xl bg-gradient-to-tr from-amber-500 via-pink-600 to-purple-600 flex items-center justify-center text-white font-bold shadow-sm">
              {user?.profilePicUrl ? (
                <img src={user.profilePicUrl} alt={user.username} className="w-10 h-10 rounded-xl object-cover" />
              ) : (
                <Instagram className="w-5 h-5" />
              )}
            </div>
            <div>
              <h1 className="font-bold text-slate-900 leading-tight">
                @{user?.username || 'instagram_user'}
              </h1>
              <p className="text-xs text-slate-500">
                Personal Reel Vault &amp; DM Reminders
              </p>
            </div>
          </div>

          <div className="flex items-center gap-2.5">
            <button
              onClick={() => { setShowNewReminder(true); setActiveTab('reminders') }}
              className="px-3.5 py-2 rounded-xl bg-indigo-600 text-white text-sm font-medium hover:bg-indigo-700 flex items-center gap-1.5 shadow-sm"
            >
              <Plus className="w-4 h-4" />
              New Reminder
            </button>
            <button
              onClick={() => authenticated && loadPortalData()}
              disabled={loadingData}
              className="p-2 rounded-xl border border-slate-200 text-slate-600 hover:bg-slate-100"
              title="Refresh"
            >
              <RefreshCw className={`w-4 h-4 ${loadingData ? 'animate-spin' : ''}`} />
            </button>
            <button
              onClick={() => {
                setPasswordError('')
                setCurrentPassword('')
                setNewPassword('')
                setConfirmPassword('')
                setShowPasswordModal(true)
              }}
              className="px-3 py-2 rounded-xl border border-slate-200 text-slate-700 text-sm hover:bg-slate-100 flex items-center gap-1.5"
              title={user?.hasPassword ? 'Change Password' : 'Set a Login Password'}
            >
              <Lock className="w-4 h-4" />
              <span className="hidden sm:inline">{user?.hasPassword ? 'Password' : 'Set Password'}</span>
            </button>
            <button
              onClick={handleLogout}
              className="px-3 py-2 rounded-xl border border-slate-200 text-slate-600 text-sm hover:bg-slate-100 flex items-center gap-1.5"
            >
              <LogOut className="w-4 h-4" />
              Sign Out
            </button>
          </div>
        </div>
      </header>

      <main className="max-w-6xl mx-auto px-4 sm:px-6 py-6 space-y-6">
        {dataError && (
          <div className="p-3.5 rounded-xl bg-red-50 border border-red-200 text-red-700 text-sm">
            {dataError}
          </div>
        )}
        {remFeedback && (
          <div className="p-3.5 rounded-xl bg-emerald-50 border border-emerald-200 text-emerald-800 text-sm flex items-center justify-between">
            <span>{remFeedback}</span>
            <button onClick={() => setRemFeedback('')} className="text-xs underline ml-4">Dismiss</button>
          </div>
        )}
        {user && !user.hasPassword && (
          <div className="p-3.5 rounded-xl bg-indigo-50 border border-indigo-200 text-indigo-900 text-sm flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-2">
              <Lock className="w-4 h-4 text-indigo-600 shrink-0" />
              <span>Set a password so you can log in anytime without waiting for a DM verification code.</span>
            </div>
            <button
              onClick={() => {
                setPasswordError('')
                setCurrentPassword('')
                setNewPassword('')
                setConfirmPassword('')
                setShowPasswordModal(true)
              }}
              className="px-3 py-1.5 rounded-lg bg-indigo-600 text-white text-xs font-semibold hover:bg-indigo-700"
            >
              Set Password
            </button>
          </div>
        )}

        {/* Stats Cards */}
        <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
          <div className="bg-white rounded-2xl border border-slate-200 p-4 flex items-center gap-4">
            <div className="w-11 h-11 rounded-xl bg-purple-50 text-purple-600 flex items-center justify-center">
              <BookmarkCheck className="w-5 h-5" />
            </div>
            <div>
              <div className="text-2xl font-bold text-slate-900">{user?.totalReels ?? reels.length}</div>
              <div className="text-xs text-slate-500">My Shared Reels</div>
            </div>
          </div>

          <div className="bg-white rounded-2xl border border-slate-200 p-4 flex items-center gap-4">
            <div className="w-11 h-11 rounded-xl bg-amber-50 text-amber-600 flex items-center justify-center">
              <Clock className="w-5 h-5" />
            </div>
            <div>
              <div className="text-2xl font-bold text-slate-900">{user?.pendingReminders ?? 0}</div>
              <div className="text-xs text-slate-500">Upcoming DM Reminders</div>
            </div>
          </div>

          <div className="bg-white rounded-2xl border border-slate-200 p-4 flex items-center gap-4">
            <div className="w-11 h-11 rounded-xl bg-emerald-50 text-emerald-600 flex items-center justify-center">
              <Bell className="w-5 h-5" />
            </div>
            <div>
              <div className="text-2xl font-bold text-slate-900">{user?.sentReminders ?? 0}</div>
              <div className="text-xs text-slate-500">Reminders Delivered in DM</div>
            </div>
          </div>
        </div>

        {/* Navigation Tabs */}
        <div className="flex items-center justify-between flex-wrap gap-3 border-b border-slate-200 pb-3">
          <div className="flex gap-2">
            <button
              onClick={() => setActiveTab('reels')}
              className={`px-4 py-2 rounded-xl text-sm font-semibold transition ${
                activeTab === 'reels'
                  ? 'bg-slate-900 text-white'
                  : 'bg-white text-slate-600 border border-slate-200 hover:bg-slate-100'
              }`}
            >
              My Reels &amp; Saved Data ({reels.length})
            </button>
            <button
              onClick={() => setActiveTab('reminders')}
              className={`px-4 py-2 rounded-xl text-sm font-semibold transition flex items-center gap-1.5 ${
                activeTab === 'reminders'
                  ? 'bg-slate-900 text-white'
                  : 'bg-white text-slate-600 border border-slate-200 hover:bg-slate-100'
              }`}
            >
              <Bell className="w-4 h-4" />
              My Reminders ({reminders.length})
            </button>
          </div>

          {activeTab === 'reels' && (
            <div className="relative w-full sm:w-72">
              <Search className="w-4 h-4 text-slate-400 absolute left-3 top-2.5" />
              <input
                type="text"
                value={searchQuery}
                onChange={e => setSearchQuery(e.target.value)}
                placeholder="Search your reels, tools, topics..."
                className="w-full pl-9 pr-3 py-2 text-sm bg-white border border-slate-200 rounded-xl focus:ring-2 focus:ring-indigo-500 outline-none"
              />
            </div>
          )}
        </div>

        {/* TAB 1: MY REELS */}
        {activeTab === 'reels' && (
          <div className="space-y-4">
            {reels.some(r => r.processingStatus !== 'COMPLETED') && (
              <div className="flex flex-wrap items-center justify-between gap-2 bg-slate-100 border border-slate-200 rounded-xl px-4 py-2.5 text-xs text-slate-600">
                <span>Have old or incomplete &quot;Processing Reel...&quot; cards cluttering your vault?</span>
                <div className="flex items-center gap-2">
                  <button
                    onClick={() => handleCleanupReels('stuck')}
                    className="px-3 py-1.5 rounded-lg bg-white border border-slate-300 text-slate-700 font-semibold hover:bg-red-50 hover:text-red-700 hover:border-red-200 transition flex items-center gap-1"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                    Clean Up Incomplete
                  </button>
                  <button
                    onClick={() => handleCleanupReels('older_than_7d')}
                    className="px-3 py-1.5 rounded-lg bg-white border border-slate-300 text-slate-700 font-semibold hover:bg-red-50 hover:text-red-700 hover:border-red-200 transition"
                  >
                    Clear &gt;7 Days Old
                  </button>
                </div>
              </div>
            )}
            {loadingData && reels.length === 0 ? (
              <div className="space-y-4">
                <Loader label="Loading your personal Reel Vault..." sublabel="Fetching your saved summaries, links & reminders" />
                <CardSkeletonGrid count={4} />
              </div>
            ) : filteredReels.length === 0 ? (
              <div className="bg-white rounded-2xl border border-slate-200 p-10 text-center">
                <p className="text-slate-600 font-medium">No Reels found in your vault yet.</p>
                <p className="text-sm text-slate-400 mt-1">
                  Share any Instagram Reel, YouTube Short, or TikTok to our Instagram DM and it will appear here automatically.
                </p>
              </div>
            ) : (
              <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                {filteredReels.map(reel => {
                  const useEnglish = Boolean(englishModeMap[reel.reelId] && reel.titleEn)
                  const isTranslating = Boolean(translatingIds[reel.reelId])
                  const displayTitle = useEnglish ? reel.titleEn! : reel.title
                  const displaySummary = useEnglish ? (reel.summaryEn || reel.summary) : reel.summary
                  const displayKeyPoints = useEnglish && reel.keyPointsEn?.length ? reel.keyPointsEn : reel.keyPoints
                  const displayTools = useEnglish && reel.toolsEn?.length ? reel.toolsEn : reel.tools
                  const hasSummaryText = Boolean(reel.summary && reel.processingStatus === 'COMPLETED')
                  return (
                  <div key={reel.reelId} className="bg-white rounded-2xl border border-slate-200 p-5 flex flex-col justify-between shadow-sm">
                    <div className="space-y-3">
                      <div className="flex items-start gap-3.5">
                        <ReelThumbnailPreview reel={reel} />
                        <div className="min-w-0 flex-1 space-y-1.5">
                          <div className="flex items-center justify-between gap-2">
                            <div className="flex flex-wrap items-center gap-1.5 text-xs text-slate-500">
                              <span className="px-2 py-0.5 rounded-full bg-slate-100 font-medium text-slate-700">
                                {reel.platform || 'INSTAGRAM'}
                              </span>
                              {reel.creatorUsername && <span className="truncate">@{reel.creatorUsername}</span>}
                              <span>• {new Date(reel.requestedAt).toLocaleDateString()}</span>
                            </div>
                            <div className="flex items-center gap-1 shrink-0">
                              {hasSummaryText && (
                                <div
                                  className="inline-flex items-center rounded-lg bg-slate-100 p-0.5 text-[11px] font-medium"
                                  title="Switch between Original and English"
                                >
                                  <button
                                    type="button"
                                    disabled={isTranslating}
                                    onClick={() => handleToggleReelLanguage(reel, false)}
                                    className={`px-2 py-0.5 rounded-md transition ${
                                      !useEnglish
                                        ? 'bg-white text-slate-900 shadow-xs'
                                        : 'text-slate-500 hover:text-slate-800'
                                    }`}
                                  >
                                    Original
                                  </button>
                                  <button
                                    type="button"
                                    disabled={isTranslating}
                                    onClick={() => handleToggleReelLanguage(reel, true)}
                                    className={`px-2 py-0.5 rounded-md transition flex items-center gap-1 ${
                                      useEnglish
                                        ? 'bg-indigo-600 text-white shadow-xs'
                                        : 'text-slate-600 hover:text-slate-900'
                                    }`}
                                  >
                                    {isTranslating ? (
                                      <InlineSpinner className="w-3 h-3" />
                                    ) : (
                                      <Languages className="w-3 h-3" />
                                    )}
                                    {isTranslating ? '...' : 'English'}
                                  </button>
                                </div>
                              )}
                              <button
                                onClick={() => handleDeleteReel(reel.reelId)}
                                className="p-1.5 rounded-lg text-slate-400 hover:text-red-600 hover:bg-red-50 shrink-0 transition"
                                title="Delete from my vault"
                              >
                                <Trash2 className="w-4 h-4" />
                              </button>
                            </div>
                          </div>
                          <h3 className="font-bold text-slate-900 text-base leading-snug">{displayTitle}</h3>
                          {displaySummary && (
                            <p className="text-sm text-slate-600 leading-relaxed line-clamp-4">{displaySummary}</p>
                          )}
                        </div>
                      </div>

                      {displayKeyPoints?.length > 0 && (
                        <div>
                          <div className="text-xs font-semibold uppercase tracking-wide text-slate-400 mb-1">
                            Key Points
                          </div>
                          <ul className="space-y-1 text-sm text-slate-700">
                            {displayKeyPoints.slice(0, 4).map((pt, idx) => (
                              <li key={idx} className="flex gap-1.5">
                                <span className="text-indigo-500">•</span>
                                <span>{pt}</span>
                              </li>
                            ))}
                          </ul>
                        </div>
                      )}

                      {displayTools?.length > 0 && (
                        <div className="flex flex-wrap gap-1.5">
                          {displayTools.map((tool, i) => (
                            <span key={i} className="px-2.5 py-0.5 rounded-lg bg-indigo-50 text-indigo-700 text-xs font-medium">
                              {tool}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>

                    <div className="mt-4 pt-3 border-t border-slate-100 flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        {isSafeHttpUrl(reel.resourceUrl) && (
                          <a
                            href={reel.resourceUrl!}
                            target="_blank"
                            rel="noopener noreferrer"
                            className="px-3 py-1.5 rounded-lg bg-emerald-600 text-white text-xs font-semibold hover:bg-emerald-700 flex items-center gap-1"
                          >
                            <ExternalLink className="w-3.5 h-3.5" />
                            Open Resource
                          </a>
                        )}
                        {isSafeHttpUrl(reel.sourceUrl) && (
                          <a
                            href={reel.sourceUrl}
                            target="_blank"
                            rel="noopener noreferrer"
                            className="px-3 py-1.5 rounded-lg border border-slate-200 text-slate-600 text-xs font-medium hover:bg-slate-50 flex items-center gap-1"
                          >
                            <ExternalLink className="w-3.5 h-3.5" />
                            Original Reel
                          </a>
                        )}
                      </div>

                      <button
                        onClick={() => openReminderForReel(reel)}
                        className="px-3 py-1.5 rounded-lg bg-amber-50 text-amber-800 border border-amber-200 text-xs font-semibold hover:bg-amber-100 flex items-center gap-1"
                      >
                        <Bell className="w-3.5 h-3.5" />
                        Set Reminder
                      </button>
                    </div>
                  </div>
                  )
                })}
              </div>
            )}
          </div>
        )}

        {/* TAB 2: MY REMINDERS */}
        {activeTab === 'reminders' && (
          <div className="space-y-5">
            {/* Tip Banner */}
            <div className="bg-indigo-50 border border-indigo-200 rounded-2xl p-4 flex items-start gap-3">
              <Sparkles className="w-5 h-5 text-indigo-600 shrink-0 mt-0.5" />
              <div className="text-sm text-indigo-900">
                <p className="font-semibold">Automatic Deadline Detection &amp; Instagram DM Alerts</p>
                <p className="text-indigo-700 mt-0.5">
                  Whenever you share a job, internship, scholarship, or deadline Reel, our bot offers to set a reminder before the deadline. You can also message{' '}
                  <span className="font-mono bg-white/70 px-1.5 py-0.5 rounded">&quot;remind me tomorrow at 10am&quot;</span>{' '}
                  in Instagram DM anytime, or schedule any task below — reminders are delivered straight to your Instagram DM!
                </p>
              </div>
            </div>

            {/* New Reminder Form */}
            {showNewReminder && (
              <form onSubmit={handleCreateReminder} className="bg-white rounded-2xl border border-slate-200 p-6 space-y-4 shadow-sm">
                <div className="flex items-center justify-between">
                  <h2 className="font-bold text-slate-900 text-lg">Schedule a DM Reminder</h2>
                  <button type="button" onClick={() => setShowNewReminder(false)} className="text-sm text-slate-400 hover:text-slate-700">
                    Cancel
                  </button>
                </div>

                <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                  <div className="md:col-span-2">
                    <label className="block text-sm font-medium text-slate-700 mb-1">Task / Reminder Title *</label>
                    <input
                      type="text"
                      value={remTitle}
                      onChange={e => setRemTitle(e.target.value)}
                      placeholder="e.g. Apply for Google STEP Internship before closing"
                      className="w-full px-3.5 py-2 border border-slate-300 rounded-xl focus:ring-2 focus:ring-indigo-500 outline-none"
                      required
                    />
                  </div>

                  <div>
                    <label className="block text-sm font-medium text-slate-700 mb-1">Remind Me in Instagram DM At *</label>
                    <input
                      type="datetime-local"
                      value={remRemindAt}
                      onChange={e => setRemRemindAt(e.target.value)}
                      className="w-full px-3.5 py-2 border border-slate-300 rounded-xl focus:ring-2 focus:ring-indigo-500 outline-none"
                      required
                    />
                    <div className="flex flex-wrap gap-1.5 mt-2">
                      <button type="button" onClick={() => applyQuickTime(0.25)} className="text-xs px-2 py-1 rounded-lg bg-slate-100 hover:bg-slate-200">+15m</button>
                      <button type="button" onClick={() => applyQuickTime(1)} className="text-xs px-2 py-1 rounded-lg bg-slate-100 hover:bg-slate-200">+1h</button>
                      <button type="button" onClick={() => applyQuickTime(6)} className="text-xs px-2 py-1 rounded-lg bg-slate-100 hover:bg-slate-200">+6h</button>
                      <button type="button" onClick={() => applyQuickTime(24)} className="text-xs px-2 py-1 rounded-lg bg-slate-100 hover:bg-slate-200">+1 Day</button>
                    </div>
                  </div>

                  <div>
                    <label className="block text-sm font-medium text-slate-700 mb-1">Actual Deadline (optional)</label>
                    <input
                      type="datetime-local"
                      value={remDeadline}
                      onChange={e => setRemDeadline(e.target.value)}
                      className="w-full px-3.5 py-2 border border-slate-300 rounded-xl focus:ring-2 focus:ring-indigo-500 outline-none"
                    />
                  </div>

                  <div>
                    <label className="block text-sm font-medium text-slate-700 mb-1">Link to One of Your Reels (optional)</label>
                    <select
                      value={remReelId}
                      onChange={e => setRemReelId(e.target.value)}
                      className="w-full px-3.5 py-2 border border-slate-300 rounded-xl bg-white focus:ring-2 focus:ring-indigo-500 outline-none"
                    >
                      <option value="">Standalone task (no Reel linked)</option>
                      {reels.map(r => (
                        <option key={r.reelId} value={r.reelId}>{r.title}</option>
                      ))}
                    </select>
                  </div>

                  <div>
                    <label className="block text-sm font-medium text-slate-700 mb-1">Action / Application URL (optional)</label>
                    <input
                      type="url"
                      value={remUrl}
                      onChange={e => setRemUrl(e.target.value)}
                      placeholder="https://..."
                      className="w-full px-3.5 py-2 border border-slate-300 rounded-xl focus:ring-2 focus:ring-indigo-500 outline-none"
                    />
                  </div>

                  <div className="md:col-span-2">
                    <label className="block text-sm font-medium text-slate-700 mb-1">Notes (optional)</label>
                    <textarea
                      rows={2}
                      value={remDesc}
                      onChange={e => setRemDesc(e.target.value)}
                      placeholder="Documents needed, referral steps, resume checklist..."
                      className="w-full px-3.5 py-2 border border-slate-300 rounded-xl focus:ring-2 focus:ring-indigo-500 outline-none"
                    />
                  </div>
                </div>

                <div className="flex justify-end gap-2">
                  <button
                    type="submit"
                    disabled={savingReminder}
                    className="px-5 py-2.5 rounded-xl bg-indigo-600 text-white font-semibold hover:bg-indigo-700 disabled:opacity-50"
                  >
                    {savingReminder ? 'Saving...' : 'Schedule DM Reminder'}
                  </button>
                </div>
              </form>
            )}

            {/* Reminders List */}
            {reminders.length === 0 ? (
              <div className="bg-white rounded-2xl border border-slate-200 p-10 text-center">
                <Calendar className="w-10 h-10 text-slate-300 mx-auto mb-3" />
                <p className="text-slate-600 font-medium">No reminders yet</p>
                <p className="text-sm text-slate-400 mt-1">
                  Click &quot;New Reminder&quot; above or tap &quot;Set Reminder&quot; on any of your Reels.
                </p>
              </div>
            ) : (
              <div className="space-y-3">
                {reminders.map(rem => (
                  <div key={rem.id} className="bg-white rounded-2xl border border-slate-200 p-4 flex flex-wrap items-center justify-between gap-4">
                    <div className="space-y-1">
                      <div className="flex items-center gap-2 flex-wrap">
                        <span className={`px-2.5 py-0.5 rounded-full text-xs font-semibold ${
                          rem.status === 'PENDING' ? 'bg-amber-100 text-amber-800' :
                          rem.status === 'SENT' ? 'bg-blue-100 text-blue-800' :
                          rem.status === 'COMPLETED' ? 'bg-emerald-100 text-emerald-800' :
                          'bg-red-100 text-red-700'
                        }`}>
                          {rem.status}
                        </span>
                        <h3 className={`font-bold text-slate-900 ${rem.status === 'COMPLETED' ? 'line-through text-slate-400' : ''}`}>
                          {rem.title}
                        </h3>
                      </div>

                      {rem.description && <p className="text-sm text-slate-600">{rem.description}</p>}

                      <div className="flex flex-wrap items-center gap-3 text-xs text-slate-500">
                        <span className="flex items-center gap-1">
                          <Clock className="w-3.5 h-3.5" />
                          Remind DM: {new Date(rem.remindAt).toLocaleString()}
                        </span>
                        {rem.deadlineAt && (
                          <span className="flex items-center gap-1 text-rose-600 font-medium">
                            <Calendar className="w-3.5 h-3.5" />
                            Deadline: {new Date(rem.deadlineAt).toLocaleString()}
                          </span>
                        )}
                        {isSafeHttpUrl(rem.actionUrl) && (
                          <a href={rem.actionUrl!} target="_blank" rel="noopener noreferrer" className="text-indigo-600 hover:underline flex items-center gap-1">
                            <ExternalLink className="w-3.5 h-3.5" />
                            Action Link
                          </a>
                        )}
                      </div>
                      {rem.lastError && (
                        <p className="text-xs text-red-600">{rem.lastError}</p>
                      )}
                    </div>

                    <div className="flex items-center gap-2">
                      <button
                        onClick={() => handleToggleReminderDone(rem)}
                        className="px-3 py-1.5 rounded-lg border border-slate-200 text-slate-700 text-xs font-medium hover:bg-slate-100 flex items-center gap-1"
                      >
                        <CheckCircle2 className="w-3.5 h-3.5 text-emerald-600" />
                        {rem.status === 'COMPLETED' ? 'Reopen' : 'Done'}
                      </button>
                      <button
                        onClick={() => handleDeleteReminder(rem.id)}
                        className="p-2 rounded-lg border border-slate-200 text-slate-400 hover:text-red-600 hover:bg-red-50"
                        title="Delete Reminder"
                      >
                        <Trash2 className="w-4 h-4" />
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
      </main>

      {showPasswordModal && (
        <div className="fixed inset-0 z-50 bg-slate-900/50 backdrop-blur-xs flex items-center justify-center p-4">
          <div className="max-w-md w-full bg-white rounded-2xl shadow-xl border border-slate-200 p-6 space-y-4">
            <div className="flex items-center justify-between">
              <h2 className="text-lg font-bold text-slate-900 flex items-center gap-2">
                <Lock className="w-5 h-5 text-indigo-600" />
                {user?.hasPassword ? 'Update Login Password' : 'Set Login Password'}
              </h2>
              <button
                type="button"
                onClick={() => setShowPasswordModal(false)}
                className="text-sm text-slate-500 hover:text-slate-800"
              >
                Close
              </button>
            </div>

            {user?.canSetPasswordWithoutCurrent && user?.hasPassword && (
              <div className="p-3 rounded-xl bg-emerald-50 border border-emerald-200 text-emerald-800 text-xs">
                Verified via Instagram DM — you can set a new password directly.
              </div>
            )}

            {passwordError && (
              <div className="p-3 rounded-xl bg-red-50 border border-red-200 text-red-700 text-sm">
                {passwordError}
              </div>
            )}

            <form onSubmit={handleSavePassword} className="space-y-3.5">
              {user?.hasPassword && !user?.canSetPasswordWithoutCurrent && (
                <div>
                  <label className="block text-xs font-semibold text-slate-600 mb-1">
                    Current Password
                  </label>
                  <input
                    type="password"
                    value={currentPassword}
                    onChange={e => setCurrentPassword(e.target.value)}
                    placeholder="Enter current password"
                    className="w-full px-3.5 py-2 border border-slate-300 rounded-xl text-sm focus:ring-2 focus:ring-indigo-500 outline-none"
                    required
                  />
                </div>
              )}

              <div>
                <label className="block text-xs font-semibold text-slate-600 mb-1">
                  New Password (min 8 characters)
                </label>
                <input
                  type="password"
                  value={newPassword}
                  onChange={e => setNewPassword(e.target.value)}
                  placeholder="Create a strong password"
                  className="w-full px-3.5 py-2 border border-slate-300 rounded-xl text-sm focus:ring-2 focus:ring-indigo-500 outline-none"
                  required
                  minLength={8}
                />
              </div>

              <div>
                <label className="block text-xs font-semibold text-slate-600 mb-1">
                  Confirm New Password
                </label>
                <input
                  type="password"
                  value={confirmPassword}
                  onChange={e => setConfirmPassword(e.target.value)}
                  placeholder="Re-enter new password"
                  className="w-full px-3.5 py-2 border border-slate-300 rounded-xl text-sm focus:ring-2 focus:ring-indigo-500 outline-none"
                  required
                  minLength={8}
                />
              </div>

              <div className="flex justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setShowPasswordModal(false)}
                  className="px-4 py-2 rounded-xl border border-slate-200 text-slate-600 text-sm hover:bg-slate-50"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={savingPassword}
                  className="px-4 py-2 rounded-xl bg-indigo-600 text-white text-sm font-semibold hover:bg-indigo-700 disabled:opacity-50 flex items-center gap-2"
                >
                  {savingPassword && <InlineSpinner className="w-4 h-4" />}
                  {savingPassword ? 'Saving...' : 'Save Password'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  )
}
