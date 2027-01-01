import type {
  AuthResponse,
  DashboardMetrics,
  InstagramStatus,
  ManualAction,
  PageResponse,
  ProcessingJob,
  ReelDetail,
  ReelListItem,
  ReelResource,
  SubmissionMetadata,
  SubmissionToken,
  WorkerInstance,
} from '../types'

const API_BASE = '/api'

class ApiClient {
  constructor() {
    // Purge legacy localStorage JWT if present (auth now uses HttpOnly cookies)
    try { localStorage.removeItem('token') } catch { /* ignore */ }
  }

  setToken(_token: string | null) {
    try { localStorage.removeItem('token') } catch { /* ignore */ }
  }

  getToken(): string | null {
    return null
  }

  private async execute<T>(path: string, options: RequestInit, authenticated: boolean): Promise<T> {
    const headers: Record<string, string> = {
      ...((options.headers as Record<string, string>) || {}),
    }
    if (!(options.body instanceof FormData) && !headers['Content-Type']) {
      headers['Content-Type'] = 'application/json'
    }

    const response = await fetch(`${API_BASE}${path}`, {
      ...options,
      headers,
      credentials: 'include',
    })
    if (authenticated && response.status === 401) {
      window.dispatchEvent(new Event('auth:expired'))
      throw new Error('Unauthorized or session expired')
    }
    if (!response.ok) {
      let message = `Request failed (${response.status})`
      try {
        const body = await response.json() as { message?: string; error?: string }
        message = body.message || body.error || message
      } catch { /* Use the status fallback for non-JSON errors. */ }
      throw new Error(message)
    }
    if (response.status === 204) return undefined as T
    return response.json() as Promise<T>
  }

  private request<T>(path: string, options: RequestInit = {}): Promise<T> {
    return this.execute<T>(path, options, true)
  }

  private publicRequest<T>(path: string, options: RequestInit = {}): Promise<T> {
    return this.execute<T>(path, options, false)
  }

  // Auth
  login(username: string, password: string) {
    return this.publicRequest<AuthResponse>('/auth/login', {
      method: 'POST', body: JSON.stringify({ username, password }),
    })
  }

  getSession() {
    return this.publicRequest<{ authenticated: boolean; username: string; role: string }>('/auth/me')
  }

  logoutSession() {
    return this.publicRequest<void>('/auth/logout', { method: 'POST' })
  }

  demoLogin() {
    return this.publicRequest<AuthResponse>('/auth/demo-login', { method: 'POST' })
  }

  register(username: string, password: string, email?: string, displayName?: string) {
    return this.publicRequest<AuthResponse>('/auth/register', {
      method: 'POST', body: JSON.stringify({ username, password, email, displayName }),
    })
  }

  // Settings / Profile
  getProfile() {
    return this.request<Record<string, unknown>>('/settings/profile')
  }

  updateProfile(data: { email?: string; displayName?: string }) {
    return this.request<Record<string, unknown>>('/settings/profile', {
      method: 'PUT', body: JSON.stringify(data),
    })
  }

  getSettings() {
    return this.request<Record<string, string>>('/settings')
  }

  saveSettings(settings: Record<string, string>) {
    return this.request<Record<string, string>>('/settings', {
      method: 'PUT', body: JSON.stringify(settings),
    })
  }

  deleteSetting(key: string) {
    return this.request<void>(`/settings/${encodeURIComponent(key)}`, { method: 'DELETE' })
  }

  // Health
  health() {
    return this.request<{ status: string; timestamp: string }>('/health')
  }

  // Dashboard metrics
  getMetrics() {
    return this.request<DashboardMetrics>('/dashboard/metrics')
  }

  // Reels
  getReels(page = 0, size = 20, status?: string) {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    if (status) params.set('status', status)
    return this.request<PageResponse<ReelListItem>>(`/reels?${params}`)
  }

  getReel(id: string) {
    return this.request<ReelDetail>(`/reels/${id}`)
  }

  deleteReel(id: string) {
    return this.request<void>(`/reels/${id}`, { method: 'DELETE' })
  }

  translateReelToEnglish(id: string) {
    return this.request<{
      titleEn: string
      summaryEn: string
      keyPointsEn: string[]
      actionItemsEn: string[]
      toolsEn: string[]
    }>(`/reels/${id}/translate-english`, { method: 'POST' })
  }

  searchReels(query: string, page = 0, size = 20) {
    const params = new URLSearchParams({ q: query, page: String(page), size: String(size) })
    return this.request<PageResponse<ReelListItem>>(`/reels/search?${params}`)
  }

  // Jobs
  getJobs(page = 0, size = 20, status?: string) {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    if (status) params.set('status', status)
    return this.request<PageResponse<ProcessingJob>>(`/jobs?${params}`)
  }

  getJob(id: string) {
    return this.request<ProcessingJob>(`/jobs/${id}`)
  }

  retryJob(id: string) {
    return this.request<ProcessingJob>(`/jobs/${id}/retry`, { method: 'POST' })
  }

  // Resources
  getResources(page = 0, size = 20) {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    return this.request<PageResponse<ReelResource>>(`/resources?${params}`)
  }

  refreshResource(id: string) {
    return this.request<ReelResource>(`/resources/${id}/refresh`, { method: 'POST' })
  }

  // Manual Actions
  getManualActions(page = 0, size = 20, status?: string) {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    if (status) params.set('status', status)
    return this.request<PageResponse<ManualAction>>(`/manual-actions?${params}`)
  }

  claimAction(id: string, leaseSeconds = 300) {
    return this.request<ManualAction>(`/manual-actions/${id}/claim`, {
      method: 'POST',
      body: JSON.stringify({ leaseSeconds }),
    })
  }

  completeAction(id: string, result?: string) {
    return this.request<ManualAction>(`/manual-actions/${id}/complete`, {
      method: 'POST',
      body: JSON.stringify({ result }),
    })
  }

  saveActionLink(id: string, link: string) {
    return this.request<ManualAction>(`/manual-actions/${id}/save-link`, {
      method: 'POST',
      body: JSON.stringify({ link }),
    })
  }

  autoExecuteAction(id: string) {
    return this.request<ManualAction>(`/manual-actions/${id}/auto-execute`, {
      method: 'POST',
    })
  }

  recaptureAction(id: string) {
    return this.request<ManualAction>(`/manual-actions/${id}/recapture`, {
      method: 'POST',
    })
  }

  failAction(id: string, reason: string) {
    return this.request<ManualAction>(`/manual-actions/${id}/fail`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    })
  }

  // Workers
  getActiveWorkers() {
    return this.request<WorkerInstance[]>('/workers/active')
  }

  getStaleWorkers() {
    return this.request<WorkerInstance[]>('/workers/stale')
  }

  getPendingCommentTasks() {
    return this.request<any[]>('/workers/tasks/pending-comments')
  }

  reportCommentTask(actionId: string, workerName?: string, commentText?: string) {
    return this.request<{ status: string; actionId: string }>(`/workers/tasks/${actionId}/report-comment`, {
      method: 'POST',
      body: JSON.stringify({ workerName, commentText }),
    })
  }

  getWorkerLiveStatus() {
    return this.request<{ online: boolean; status: string; account: string; lastHeartbeat: string | null }>('/workers/status')
  }

  // Submission Tokens
  createSubmissionToken(expiresInSeconds?: number, publicLabel?: string) {
    return this.request<SubmissionToken>('/public-submission-tokens', {
      method: 'POST',
      body: JSON.stringify({ expiresInSeconds, publicLabel }),
    })
  }

  // Public (no auth) methods
  getSubmissionMetadata(token: string) {
    return this.publicRequest<SubmissionMetadata>(`/public/submissions/${token}`)
  }

  submitReelPublic(token: string, reelUrl: string) {
    return this.publicRequest<{ status: string; reelId: string; canonicalKey: string }>(
      `/public/submissions/${token}/submit`,
      { method: 'POST', body: JSON.stringify({ reelUrl }) }
    )
  }

  // Instagram
  getInstagramStatus() {
    return this.request<InstagramStatus>('/instagram/status')
  }

  startInstagramOAuth() {
    return this.request<{ authorizationUrl: string }>('/instagram/oauth/start', { method: 'POST' })
  }

  disconnectInstagram() {
    return this.request<void>('/instagram/connection', { method: 'DELETE' })
  }

  testWebhook() {
    return this.request<Record<string, unknown>>('/instagram/test', { method: 'POST' })
  }

  // DM Auto-Reply Rules
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getDmRules(): Promise<any[]> {
    return this.request<any[]>('/dm-rules')
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  createDmRule(data: any): Promise<any> {
    return this.request<Record<string, unknown>>('/dm-rules', {
      method: 'POST', body: JSON.stringify(data),
    })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  updateDmRule(id: string, data: any): Promise<any> {
    return this.request<Record<string, unknown>>(`/dm-rules/${id}`, {
      method: 'PUT', body: JSON.stringify(data),
    })
  }

  deleteDmRule(id: string) {
    return this.request<void>(`/dm-rules/${id}`, { method: 'DELETE' })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  toggleDmRule(id: string, enabled: boolean): Promise<any> {
    return this.request<Record<string, unknown>>(`/dm-rules/${id}/toggle`, {
      method: 'PATCH', body: JSON.stringify({ enabled }),
    })
  }

  // DM Inbox
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getDmInbox(page = 0, size = 100, senderId?: string): Promise<any> {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    if (senderId) params.set('senderId', senderId)
    return this.request<Record<string, unknown>>(`/dm-inbox?${params}`)
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  sendDmMessage(recipientId: string, message: string): Promise<any> {
    return this.request<Record<string, unknown>>('/dm-inbox/send', {
      method: 'POST',
      body: JSON.stringify({ recipientId, message }),
    })
  }

  // Knowledge Hub
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getKnowledgeItems(
    query?: string,
    category?: string,
    subCategory?: string,
    page = 0,
    size = 20,
    collection?: string,
    linkStatus?: string,
  ): Promise<any> {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    if (query) params.set('query', query)
    if (category) params.set('category', category)
    if (subCategory) params.set('subCategory', subCategory)
    if (collection) params.set('collection', collection)
    if (linkStatus) params.set('linkStatus', linkStatus)
    return this.request<any>(`/knowledge?${params}`)
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getKnowledgeCategories(): Promise<any> {
    return this.request<any>('/knowledge/categories')
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getKnowledgeStats(): Promise<any> {
    return this.request<any>('/knowledge/stats')
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  backfillKnowledge(): Promise<any> {
    return this.request<any>('/knowledge/backfill', { method: 'POST' })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  normalizeKnowledge(): Promise<any> {
    return this.request<any>('/knowledge/normalize', { method: 'POST' })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  checkKnowledgeLinks(): Promise<any> {
    return this.request<any>('/knowledge/check-links', { method: 'POST' })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  createKnowledgeReminder(id: string, data: { title?: string; remindAt: string; deadlineAt?: string }): Promise<any> {
    return this.request<any>(`/knowledge/${id}/reminder`, {
      method: 'POST',
      body: JSON.stringify(data),
    })
  }

  // Analytics & Audience Intelligence
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getAnalytics(): Promise<any> {
    return this.request<any>('/analytics')
  }

  // Captured Leads
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getLeads(query?: string, page = 0, size = 20): Promise<any> {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    if (query) params.set('query', query)
    return this.request<any>(`/leads?${params}`)
  }

  // Marketing & Outreach Campaigns
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getMarketingLeads(query?: string, status?: string, tag?: string, page = 0, size = 20): Promise<any> {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    if (query) params.set('query', query)
    if (status) params.set('status', status)
    if (tag) params.set('tag', tag)
    return this.request<any>(`/marketing/leads?${params}`)
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getMarketingLead(id: string): Promise<any> {
    return this.request<any>(`/marketing/leads/${id}`)
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  createMarketingLead(data: any): Promise<any> {
    return this.request<any>('/marketing/leads', {
      method: 'POST',
      body: JSON.stringify(data),
    })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  updateMarketingLead(id: string, data: any): Promise<any> {
    return this.request<any>(`/marketing/leads/${id}`, {
      method: 'PUT',
      body: JSON.stringify(data),
    })
  }

  deleteMarketingLead(id: string): Promise<void> {
    return this.request<void>(`/marketing/leads/${id}`, { method: 'DELETE' })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getMarketingStats(): Promise<any> {
    return this.request<any>('/marketing/stats')
  }

  getMarketingTags(): Promise<string[]> {
    return this.request<string[]>('/marketing/tags')
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  generateFirstMessage(data: any): Promise<{ message: string }> {
    return this.request<{ message: string }>('/marketing/leads/generate-first-message', {
      method: 'POST',
      body: JSON.stringify(data),
    })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  sendMarketingOutreach(id: string): Promise<any> {
    return this.request<any>(`/marketing/leads/${id}/send-outreach`, { method: 'POST' })
  }

  simulateMarketingChat(id: string, message: string): Promise<{ reply: string }> {
    return this.request<{ reply: string }>(`/marketing/leads/${id}/simulate`, {
      method: 'POST',
      body: JSON.stringify({ message }),
    })
  }

  // Playbooks & Knowledge
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getMarketingPlaybooks(): Promise<any[]> {
    return this.request<any[]>('/marketing/playbooks')
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  createMarketingPlaybook(data: any): Promise<any> {
    return this.request<any>('/marketing/playbooks', {
      method: 'POST',
      body: JSON.stringify(data),
    })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  updateMarketingPlaybook(id: string, data: any): Promise<any> {
    return this.request<any>(`/marketing/playbooks/${id}`, {
      method: 'PUT',
      body: JSON.stringify(data),
    })
  }

  deleteMarketingPlaybook(id: string): Promise<void> {
    return this.request<void>(`/marketing/playbooks/${id}`, { method: 'DELETE' })
  }

  uploadMarketingPlaybookPdf(file: File): Promise<{ filename: string; extractedText: string }> {
    const formData = new FormData()
    formData.append('file', file)
    return this.request<{ filename: string; extractedText: string }>('/marketing/playbooks/upload-pdf', {
      method: 'POST',
      body: formData,
    })
  }

  // AI Prospecting Agent
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getDiscoveredProspects(status?: string, flowTag?: string): Promise<any[]> {
    const params = new URLSearchParams()
    if (status) params.append('status', status)
    if (flowTag) params.append('flowTag', flowTag)
    const qs = params.toString() ? `?${params.toString()}` : ''
    return this.request<any[]>(`/marketing/prospects${qs}`)
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  discoverProspects(data: { flowTag?: string; criteria?: string; count?: number }): Promise<any[]> {
    return this.request<any[]>('/marketing/prospects/discover', {
      method: 'POST',
      body: JSON.stringify(data),
    })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  sendProspectIntro(id: string, introText?: string): Promise<any> {
    return this.request<any>(`/marketing/prospects/${id}/send-intro`, {
      method: 'POST',
      body: JSON.stringify({ introText }),
    })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  bulkSendProspectIntro(ids: string[]): Promise<any[]> {
    return this.request<any[]>('/marketing/prospects/bulk-send-intro', {
      method: 'POST',
      body: JSON.stringify(ids),
    })
  }

  rejectProspect(id: string): Promise<void> {
    return this.request<void>(`/marketing/prospects/${id}/reject`, {
      method: 'POST',
    })
  }

  // Auto-Reply Pausing (Per User / Lead)
  getPausedUsers(): Promise<string[]> {
    return this.request<string[]>('/dm-inbox/paused-users')
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  pauseUserAutoReply(data: { userIdentifier: string; username?: string; senderId?: string; reason?: string }): Promise<any> {
    return this.request<any>('/dm-inbox/pause-user', {
      method: 'POST',
      body: JSON.stringify(data),
    })
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  resumeUserAutoReply(userIdentifier: string): Promise<any> {
    return this.request<any>('/dm-inbox/resume-user', {
      method: 'POST',
      body: JSON.stringify({ userIdentifier }),
    })
  }

  toggleLeadAutoReplyPause(leadId: string): Promise<{ id: string; autoReplyPaused: boolean }> {
    return this.request<{ id: string; autoReplyPaused: boolean }>(`/marketing/leads/${leadId}/toggle-pause`, {
      method: 'POST',
    })
  }
}

export const apiClient = new ApiClient()
