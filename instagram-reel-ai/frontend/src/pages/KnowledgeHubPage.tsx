import { useState, useMemo } from 'react'
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { Link } from 'react-router-dom'
import { CardSkeletonGrid } from '../components/Loader'
import {
  Search,
  Sparkles,
  ExternalLink,
  Layers,
  Wrench,
  Briefcase,
  GitBranch,
  GraduationCap,
  Lightbulb,
  User,
  Clock,
  RefreshCw,
  Film,
  Filter,
  Download,
  Copy,
  Check,
  Eye,
  X,
  Boxes,
  LayoutGrid,
  AlertTriangle,
  Link2,
  ShieldCheck,
  ShieldAlert,
  Bell,
  Columns,
  Terminal,
  CalendarClock,
  Palette,
  Cpu,
  Building2,
} from 'lucide-react'
import { apiClient } from '../api/client'
import { PageResponse } from '../types'

export interface KnowledgeItem {
  id: string
  reelId: string
  title: string
  category: string
  subCategory?: string
  summary?: string
  keyData?: string
  url?: string
  tags?: string[]
  requesterId?: string
  requesterUsername?: string
  requesterName?: string
  requesterAvatarUrl?: string
  sourceReelUrl?: string
  sourceReelTitle?: string
  linkStatus?: 'LIVE' | 'REDIRECT' | 'RESTRICTED' | 'DEAD' | 'MISSING' | 'UNKNOWN' | string
  linkHttpCode?: number | null
  lastVerifiedAt?: string | null
  collectionTag?: string
  conflictNote?: string | null
  createdAt: string
}

export interface CategoryCount {
  name: string
  count: number
  subCategories: { name: string; count: number }[]
}

export interface KnowledgeStats {
  total: number
  liveLinks: number
  restrictedLinks: number
  deadLinks: number
  missingLinks: number
  uncheckedLinks: number
  conflictsCount: number
  collections: Record<string, number>
}

export interface AggregatedEntity {
  title: string
  category: string
  subCategories: string[]
  count: number
  items: KnowledgeItem[]
  keyDataList: string[]
  urls: string[]
  conflictNote?: string | null
  requesters: { username?: string; name?: string; avatar?: string }[]
}

const SMART_COLLECTIONS = [
  { key: 'ALL', label: 'All Items', icon: Layers },
  { key: 'ACTIONABLE_THIS_WEEK', label: 'Actionable This Week', icon: CalendarClock },
  { key: 'TOOLS_TO_TRY', label: 'Tools to Try', icon: Wrench },
  { key: 'SAVED_PROMPTS', label: 'Saved Prompts', icon: Terminal },
  { key: 'JOB_OPPORTUNITIES', label: 'Job Opportunities', icon: Briefcase },
]

const getCategoryIcon = (category: string) => {
  const cat = category.toLowerCase()
  if (cat.includes('tool') || cat.includes('software')) return Wrench
  if (cat.includes('job') || cat.includes('career') || cat.includes('hiring')) return Briefcase
  if (cat.includes('git') || cat.includes('repo') || cat.includes('code')) return GitBranch
  if (cat.includes('prompt') || cat.includes('workflow')) return Terminal
  if (cat.includes('design') || cat.includes('ux')) return Palette
  if (cat.includes('model')) return Cpu
  if (cat.includes('compan')) return Building2
  if (cat.includes('skill') || cat.includes('guide') || cat.includes('tutorial') || cat.includes('learn')) return GraduationCap
  if (cat.includes('project') || cat.includes('idea')) return Lightbulb
  return Layers
}

// High-contrast WCAG AA (4.5:1+) badge palettes
const getCategoryColor = (category: string) => {
  const cat = category.toLowerCase()
  if (cat.includes('tool')) return 'bg-indigo-100 text-indigo-900 border-indigo-300'
  if (cat.includes('job')) return 'bg-emerald-100 text-emerald-900 border-emerald-300'
  if (cat.includes('git') || cat.includes('code')) return 'bg-sky-100 text-sky-900 border-sky-300'
  if (cat.includes('prompt')) return 'bg-fuchsia-100 text-fuchsia-900 border-fuchsia-300'
  if (cat.includes('design') || cat.includes('ux')) return 'bg-rose-100 text-rose-900 border-rose-300'
  if (cat.includes('model')) return 'bg-violet-100 text-violet-900 border-violet-300'
  if (cat.includes('compan')) return 'bg-slate-200 text-slate-900 border-slate-400'
  if (cat.includes('skill') || cat.includes('guide')) return 'bg-amber-100 text-amber-900 border-amber-300'
  return 'bg-slate-200 text-slate-900 border-slate-300'
}

function LinkHealthBadge({ status, code, verifiedAt }: { status?: string; code?: number | null; verifiedAt?: string | null }) {
  const title = verifiedAt
    ? `Status: ${status || 'UNKNOWN'}${code ? ` (HTTP ${code})` : ''} · Last verified: ${new Date(verifiedAt).toLocaleString()}`
    : `Status: ${status || 'UNKNOWN'}`

  if (status === 'LIVE' || status === 'REDIRECT') {
    return (
      <span title={title} className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-[11px] font-semibold bg-emerald-100 text-emerald-900 border border-emerald-300">
        <ShieldCheck size={12} />
        {status === 'REDIRECT' ? 'Redirect OK' : 'Live'}
      </span>
    )
  }
  if (status === 'RESTRICTED') {
    return (
      <span title={title} className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-[11px] font-semibold bg-amber-100 text-amber-900 border border-amber-300">
        <ShieldAlert size={12} />
        Login Req{code ? ` (${code})` : ''}
      </span>
    )
  }
  if (status === 'DEAD') {
    return (
      <span title={title} className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-[11px] font-semibold bg-red-100 text-red-900 border border-red-300">
        <AlertTriangle size={12} />
        Dead{code ? ` (${code})` : ''}
      </span>
    )
  }
  if (status === 'MISSING') {
    return (
      <span title="No URL extracted for this item" className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-[11px] font-semibold bg-slate-200 text-slate-800 border border-slate-300">
        <Link2 size={12} />
        No URL
      </span>
    )
  }
  return (
    <span title="Run 'Check Links' to verify URL health" className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-[11px] font-semibold bg-slate-100 text-slate-700 border border-slate-300">
      <Link2 size={12} />
      Unchecked
    </span>
  )
}

function ReelThumb({ reelId, title, className = '' }: { reelId: string; title?: string; className?: string }) {
  const [failed, setFailed] = useState(false)
  if (failed) {
    return (
      <div className={`bg-slate-900 flex flex-col items-center justify-center text-slate-300 ${className}`}>
        <Film size={28} className="text-indigo-400 mb-1" />
        <span className="text-[11px] font-medium px-2 text-center line-clamp-2">{title || 'Instagram Reel'}</span>
      </div>
    )
  }
  return (
    <img
      src={`/api/public/thumbnails/${reelId}?v=2`}
      alt={title || 'Reel thumbnail'}
      onError={() => setFailed(true)}
      className={`object-cover bg-slate-900 ${className}`}
    />
  )
}

export default function KnowledgeHubPage() {
  const queryClient = useQueryClient()
  const [searchQuery, setSearchQuery] = useState('')
  const [selectedCategory, setSelectedCategory] = useState<string>('ALL')
  const [selectedSubCategory, setSelectedSubCategory] = useState<string>('ALL')
  const [selectedCollection, setSelectedCollection] = useState<string>('ALL')
  const [selectedLinkStatus, setSelectedLinkStatus] = useState<string>('ALL')
  const [viewMode, setViewMode] = useState<'cards' | 'aggregated'>('cards')
  const [previewItem, setPreviewItem] = useState<KnowledgeItem | null>(null)
  const [compareItems, setCompareItems] = useState<KnowledgeItem[] | null>(null)
  const [compareTitle, setCompareTitle] = useState<string>('')
  const [reminderItem, setReminderItem] = useState<KnowledgeItem | null>(null)
  const [reminderDate, setReminderDate] = useState<string>(() => {
    const d = new Date(Date.now() + 24 * 60 * 60 * 1000)
    return new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 16)
  })
  const [reminderNote, setReminderNote] = useState<string>('')
  const [banner, setBanner] = useState<{ type: 'success' | 'error'; text: string } | null>(null)
  const [copiedNotion, setCopiedNotion] = useState(false)
  const [copiedItemId, setCopiedItemId] = useState<string | null>(null)
  const [page, setPage] = useState(0)

  const showBanner = (type: 'success' | 'error', text: string) => {
    setBanner({ type, text })
    setTimeout(() => setBanner(null), 6000)
  }

  const categoriesQuery = useQuery<CategoryCount[]>({
    queryKey: ['knowledge-categories'],
    queryFn: () => apiClient.getKnowledgeCategories(),
    refetchInterval: 30000,
  })
  const categories: CategoryCount[] = categoriesQuery.data || []

  const statsQuery = useQuery<KnowledgeStats>({
    queryKey: ['knowledge-stats'],
    queryFn: () => apiClient.getKnowledgeStats(),
    refetchInterval: 30000,
  })
  const stats = statsQuery.data

  const { data: pageData, isLoading } = useQuery<PageResponse<KnowledgeItem>>({
    queryKey: ['knowledge-items', searchQuery, selectedCategory, selectedSubCategory, selectedCollection, selectedLinkStatus, page],
    queryFn: () =>
      apiClient.getKnowledgeItems(
        searchQuery || undefined,
        selectedCategory === 'ALL' ? undefined : selectedCategory,
        selectedSubCategory === 'ALL' ? undefined : selectedSubCategory,
        page,
        40,
        selectedCollection === 'ALL' ? undefined : selectedCollection,
        selectedLinkStatus === 'ALL' ? undefined : selectedLinkStatus,
      ),
    placeholderData: (prev) => prev,
  })

  const refreshAll = () => {
    queryClient.invalidateQueries({ queryKey: ['knowledge-items'] })
    queryClient.invalidateQueries({ queryKey: ['knowledge-categories'] })
    queryClient.invalidateQueries({ queryKey: ['knowledge-stats'] })
  }

  const backfillMutation = useMutation({
    mutationFn: () => apiClient.backfillKnowledge(),
    onSuccess: (res: { createdCount?: number }) => {
      refreshAll()
      showBanner('success', `Synced past Reels: extracted ${res.createdCount || 0} new knowledge items.`)
    },
    onError: (err: Error) => showBanner('error', err.message || 'Backfill failed'),
  })

  const normalizeMutation = useMutation({
    mutationFn: () => apiClient.normalizeKnowledge(),
    onSuccess: (res: { updatedCount?: number; categoriesChanged?: number; conflictsFound?: number; missingLinks?: number }) => {
      refreshAll()
      showBanner(
        'success',
        `Normalized ${res.updatedCount || 0} items (${res.categoriesChanged || 0} categories unified, ${res.conflictsFound || 0} conflicting claims detected, ${res.missingLinks || 0} missing URLs flagged).`
      )
    },
    onError: (err: Error) => showBanner('error', err.message || 'Normalization failed'),
  })

  const checkLinksMutation = useMutation({
    mutationFn: () => apiClient.checkKnowledgeLinks(),
    onSuccess: (res: { checked?: number; live?: number; redirect?: number; restricted?: number; dead?: number; missing?: number }) => {
      refreshAll()
      showBanner(
        'success',
        `Checked ${res.checked || 0} URLs: ${(res.live || 0) + (res.redirect || 0)} live, ${res.restricted || 0} login-required, ${res.dead || 0} dead, ${res.missing || 0} missing.`
      )
    },
    onError: (err: Error) => showBanner('error', err.message || 'Link health check failed'),
  })

  const reminderMutation = useMutation({
    mutationFn: ({ id, remindAt, title }: { id: string; remindAt: string; title?: string }) =>
      apiClient.createKnowledgeReminder(id, { remindAt, title }),
    onSuccess: (res: { recipientUsername?: string; remindAt?: string }) => {
      setReminderItem(null)
      setReminderNote('')
      showBanner(
        'success',
        `DM reminder scheduled for @${res.recipientUsername || 'user'} on ${new Date(res.remindAt || '').toLocaleString()}.`
      )
    },
    onError: (err: Error) => showBanner('error', err.message || 'Could not schedule reminder'),
  })

  const totalItemsCount = useMemo(() => categories.reduce((sum, c) => sum + (c.count || 0), 0), [categories])

  const currentSubCategories = useMemo(() => {
    if (selectedCategory === 'ALL') return []
    const match = categories.find(c => c.name.toLowerCase() === selectedCategory.toLowerCase())
    return match ? match.subCategories : []
  }, [categories, selectedCategory])

  const items: KnowledgeItem[] = pageData?.content || []

  // Group items by subCategory for Side-by-Side Tool Compare
  const comparableGroups = useMemo(() => {
    const groups = new Map<string, KnowledgeItem[]>()
    for (const item of items) {
      const sub = (item.subCategory || 'General').trim()
      if (sub.toLowerCase() === 'general') continue
      const key = `${item.category} → ${sub}`
      const arr = groups.get(key) || []
      arr.push(item)
      groups.set(key, arr)
    }
    return Array.from(groups.entries())
      .filter(([, list]) => list.length >= 2)
      .sort((a, b) => b[1].length - a[1].length)
  }, [items])

  const aggregatedEntities: AggregatedEntity[] = useMemo(() => {
    const map = new Map<string, AggregatedEntity>()
    for (const item of items) {
      const key = item.title.trim().toLowerCase()
      let entity = map.get(key)
      if (!entity) {
        entity = {
          title: item.title,
          category: item.category,
          subCategories: [],
          count: 0,
          items: [],
          keyDataList: [],
          urls: [],
          conflictNote: item.conflictNote || null,
          requesters: [],
        }
        map.set(key, entity)
      }
      entity.count += 1
      entity.items.push(item)
      if (!entity.conflictNote && item.conflictNote) entity.conflictNote = item.conflictNote
      if (item.subCategory && !entity.subCategories.includes(item.subCategory)) {
        entity.subCategories.push(item.subCategory)
      }
      if (item.keyData && !entity.keyDataList.includes(item.keyData)) {
        entity.keyDataList.push(item.keyData)
      }
      if (item.url && !entity.urls.includes(item.url)) {
        entity.urls.push(item.url)
      }
      if (item.requesterUsername || item.requesterName) {
        if (!entity.requesters.find(r => r.username === item.requesterUsername)) {
          entity.requesters.push({
            username: item.requesterUsername,
            name: item.requesterName,
            avatar: item.requesterAvatarUrl,
          })
        }
      }
    }
    return Array.from(map.values()).sort((a, b) => b.count - a.count)
  }, [items])

  const itemToMarkdown = (item: KnowledgeItem) => `### [${item.category}] ${item.title}${item.subCategory ? ` (${item.subCategory})` : ''}
${item.summary ? `> ${item.summary}\n` : ''}- **Key Data:** ${item.keyData || 'N/A'}
- **URL:** ${item.url || 'N/A'} (${item.linkStatus || 'UNKNOWN'})
${item.conflictNote ? `- **Conflict Warning:** ${item.conflictNote}\n` : ''}- **Source:** [${item.sourceReelTitle || 'Instagram Reel'}](${item.sourceReelUrl || '#'})
- **Asked By:** ${item.requesterUsername ? '@' + item.requesterUsername : 'Follower'}
---`

  const handleCopyText = (id: string, text: string) => {
    navigator.clipboard.writeText(text)
    setCopiedItemId(id)
    setTimeout(() => setCopiedItemId(null), 2000)
  }

  const handleExportCsv = () => {
    if (items.length === 0) return
    const headers = ['Title', 'Category', 'SubCategory', 'Collection', 'Summary', 'Key Data', 'URL', 'Link Status', 'Conflict Note', 'Tags', 'Requester', 'Source Reel', 'Created At']
    const rows = items.map(item => [
      `"${(item.title || '').replace(/"/g, '""')}"`,
      `"${(item.category || '').replace(/"/g, '""')}"`,
      `"${(item.subCategory || '').replace(/"/g, '""')}"`,
      `"${(item.collectionTag || '').replace(/"/g, '""')}"`,
      `"${(item.summary || '').replace(/"/g, '""')}"`,
      `"${(item.keyData || '').replace(/"/g, '""')}"`,
      `"${(item.url || '').replace(/"/g, '""')}"`,
      `"${(item.linkStatus || '').replace(/"/g, '""')}"`,
      `"${(item.conflictNote || '').replace(/"/g, '""')}"`,
      `"${(item.tags ? item.tags.join(', ') : '').replace(/"/g, '""')}"`,
      `"${(item.requesterUsername ? '@' + item.requesterUsername : item.requesterName || '').replace(/"/g, '""')}"`,
      `"${(item.sourceReelTitle || '').replace(/"/g, '""')}"`,
      `"${item.createdAt}"`,
    ])
    const csvContent = 'data:text/csv;charset=utf-8,' + [headers.join(','), ...rows.map(e => e.join(','))].join('\n')
    const link = document.createElement('a')
    link.setAttribute('href', encodeURI(csvContent))
    link.setAttribute('download', `reels_knowledge_${new Date().toISOString().slice(0, 10)}.csv`)
    document.body.appendChild(link)
    link.click()
    document.body.removeChild(link)
  }

  const handleCopyNotion = () => {
    if (items.length === 0) return
    navigator.clipboard.writeText(items.map(itemToMarkdown).join('\n\n'))
    setCopiedNotion(true)
    setTimeout(() => setCopiedNotion(false), 2500)
  }

  const openCompareForSub = (subName?: string) => {
    if (!subName) return
    const matching = items.filter(
      i => (i.subCategory || '').toLowerCase() === subName.toLowerCase()
    )
    if (matching.length >= 2) {
      setCompareTitle(`${matching[0].category} → ${subName}`)
      setCompareItems(matching.slice(0, 4))
    }
  }

  return (
    <div className="space-y-5">
      {/* Header & Actions */}
      <div className="flex flex-col lg:flex-row lg:items-center justify-between gap-4">
        <div>
          <h2 className="text-2xl font-bold text-slate-900 flex items-center gap-2">
            <Sparkles className="text-indigo-700" size={26} />
            Knowledge Hub & Insights Directory
          </h2>
          <p className="text-sm text-slate-700 mt-1">
            Canonical taxonomy, cross-Reel conflict detection, link health verification, and smart collections with one-click workflows.
          </p>
        </div>

        <div className="flex items-center gap-2 flex-wrap">
          <button
            onClick={handleExportCsv}
            disabled={items.length === 0}
            className="inline-flex items-center gap-1.5 px-3 py-2 bg-white hover:bg-slate-100 text-slate-800 border border-slate-300 rounded-lg text-xs font-semibold transition shadow-sm disabled:opacity-50"
          >
            <Download size={14} /> Export CSV
          </button>

          <button
            onClick={handleCopyNotion}
            disabled={items.length === 0}
            className="inline-flex items-center gap-1.5 px-3 py-2 bg-white hover:bg-slate-100 text-slate-800 border border-slate-300 rounded-lg text-xs font-semibold transition shadow-sm disabled:opacity-50"
          >
            {copiedNotion ? <Check size={14} className="text-emerald-700" /> : <Copy size={14} />}
            {copiedNotion ? 'Copied Markdown!' : 'Copy for Notion'}
          </button>

          <button
            onClick={() => checkLinksMutation.mutate()}
            disabled={checkLinksMutation.isPending}
            className="inline-flex items-center gap-1.5 px-3 py-2 bg-emerald-700 hover:bg-emerald-800 text-white rounded-lg text-xs font-semibold transition shadow-sm disabled:opacity-50"
          >
            <ShieldCheck size={14} className={checkLinksMutation.isPending ? 'animate-pulse' : ''} />
            {checkLinksMutation.isPending ? 'Checking...' : 'Check Links'}
          </button>

          <button
            onClick={() => normalizeMutation.mutate()}
            disabled={normalizeMutation.isPending}
            className="inline-flex items-center gap-1.5 px-3 py-2 bg-slate-900 hover:bg-slate-800 text-white rounded-lg text-xs font-semibold transition shadow-sm disabled:opacity-50"
          >
            <Sparkles size={14} className={normalizeMutation.isPending ? 'animate-spin' : ''} />
            {normalizeMutation.isPending ? 'Normalizing...' : 'Normalize & Detect Conflicts'}
          </button>

          <button
            onClick={() => backfillMutation.mutate()}
            disabled={backfillMutation.isPending}
            className="inline-flex items-center gap-1.5 px-3 py-2 bg-indigo-700 hover:bg-indigo-800 text-white rounded-lg text-xs font-semibold transition shadow-sm disabled:opacity-50"
          >
            <RefreshCw size={14} className={backfillMutation.isPending ? 'animate-spin' : ''} />
            {backfillMutation.isPending ? 'Syncing...' : 'Sync Past Reels'}
          </button>
        </div>
      </div>

      {/* Status Banner */}
      {banner && (
        <div
          className={`flex items-center justify-between gap-3 px-4 py-3 rounded-xl border text-sm font-medium ${
            banner.type === 'success'
              ? 'bg-emerald-50 border-emerald-300 text-emerald-900'
              : 'bg-red-50 border-red-300 text-red-900'
          }`}
        >
          <span>{banner.text}</span>
          <button onClick={() => setBanner(null)} className="p-1 hover:opacity-70"><X size={15} /></button>
        </div>
      )}

      {/* Intelligence & Link Health Strip */}
      {stats && (
        <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-6 gap-3">
          <button
            onClick={() => { setSelectedLinkStatus('ALL'); setPage(0) }}
            className={`text-left p-3 rounded-xl border transition ${
              selectedLinkStatus === 'ALL' ? 'bg-slate-900 text-white border-slate-900' : 'bg-white border-slate-300 text-slate-900 hover:border-slate-400'
            }`}
          >
            <div className={`text-[11px] font-semibold uppercase tracking-wide ${selectedLinkStatus === 'ALL' ? 'text-slate-300' : 'text-slate-600'}`}>Total Items</div>
            <div className="text-xl font-bold mt-0.5">{stats.total}</div>
          </button>
          <button
            onClick={() => { setSelectedLinkStatus(selectedLinkStatus === 'LIVE' ? 'ALL' : 'LIVE'); setPage(0) }}
            className={`text-left p-3 rounded-xl border transition ${
              selectedLinkStatus === 'LIVE' ? 'bg-emerald-700 text-white border-emerald-700' : 'bg-white border-slate-300 text-slate-900 hover:border-emerald-400'
            }`}
          >
            <div className={`text-[11px] font-semibold uppercase tracking-wide ${selectedLinkStatus === 'LIVE' ? 'text-emerald-100' : 'text-emerald-800'}`}>Live Links</div>
            <div className="text-xl font-bold mt-0.5">{stats.liveLinks}</div>
          </button>
          <button
            onClick={() => { setSelectedLinkStatus(selectedLinkStatus === 'RESTRICTED' ? 'ALL' : 'RESTRICTED'); setPage(0) }}
            className={`text-left p-3 rounded-xl border transition ${
              selectedLinkStatus === 'RESTRICTED' ? 'bg-amber-600 text-white border-amber-600' : 'bg-white border-slate-300 text-slate-900 hover:border-amber-400'
            }`}
          >
            <div className={`text-[11px] font-semibold uppercase tracking-wide ${selectedLinkStatus === 'RESTRICTED' ? 'text-amber-100' : 'text-amber-800'}`}>Login Req</div>
            <div className="text-xl font-bold mt-0.5">{stats.restrictedLinks}</div>
          </button>
          <button
            onClick={() => { setSelectedLinkStatus(selectedLinkStatus === 'DEAD' ? 'ALL' : 'DEAD'); setPage(0) }}
            className={`text-left p-3 rounded-xl border transition ${
              selectedLinkStatus === 'DEAD' ? 'bg-red-700 text-white border-red-700' : 'bg-white border-slate-300 text-slate-900 hover:border-red-400'
            }`}
          >
            <div className={`text-[11px] font-semibold uppercase tracking-wide ${selectedLinkStatus === 'DEAD' ? 'text-red-100' : 'text-red-800'}`}>Dead Links</div>
            <div className="text-xl font-bold mt-0.5">{stats.deadLinks}</div>
          </button>
          <button
            onClick={() => { setSelectedLinkStatus(selectedLinkStatus === 'MISSING' ? 'ALL' : 'MISSING'); setPage(0) }}
            className={`text-left p-3 rounded-xl border transition ${
              selectedLinkStatus === 'MISSING' ? 'bg-slate-700 text-white border-slate-700' : 'bg-white border-slate-300 text-slate-900 hover:border-slate-400'
            }`}
          >
            <div className={`text-[11px] font-semibold uppercase tracking-wide ${selectedLinkStatus === 'MISSING' ? 'text-slate-200' : 'text-slate-600'}`}>Missing URL</div>
            <div className="text-xl font-bold mt-0.5">{stats.missingLinks}</div>
          </button>
          <div className={`text-left p-3 rounded-xl border ${stats.conflictsCount > 0 ? 'bg-amber-50 border-amber-400 text-amber-950' : 'bg-white border-slate-300 text-slate-900'}`}>
            <div className="text-[11px] font-semibold uppercase tracking-wide text-amber-900 flex items-center gap-1">
              <AlertTriangle size={12} /> Conflicts
            </div>
            <div className="text-xl font-bold mt-0.5">{stats.conflictsCount}</div>
          </div>
        </div>
      )}

      {/* Smart Collection Tabs */}
      <div className="bg-white p-2 rounded-2xl border border-slate-300 flex items-center gap-2 overflow-x-auto">
        <span className="text-[11px] font-bold text-slate-600 uppercase tracking-wider px-2 shrink-0">Collections:</span>
        {SMART_COLLECTIONS.map(({ key, label, icon: Icon }) => {
          const isSelected = selectedCollection === key
          const count = key === 'ALL' ? (stats?.total ?? totalItemsCount) : (stats?.collections?.[key] ?? 0)
          return (
            <button
              key={key}
              onClick={() => {
                setSelectedCollection(key)
                setPage(0)
              }}
              className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-xs font-semibold transition whitespace-nowrap ${
                isSelected
                  ? 'bg-indigo-700 text-white shadow-sm'
                  : 'text-slate-800 hover:bg-slate-100 border border-transparent hover:border-slate-300'
              }`}
            >
              <Icon size={14} />
              {label}
              <span className={`px-1.5 py-0.5 rounded-full text-[11px] font-bold ${isSelected ? 'bg-indigo-900 text-white' : 'bg-slate-200 text-slate-800'}`}>
                {count}
              </span>
            </button>
          )
        })}
      </div>

      {/* Global Search Bar */}
      <div className="relative">
        <Search className="absolute left-4 top-1/2 -translate-y-1/2 text-slate-500" size={18} />
        <input
          type="text"
          value={searchQuery}
          onChange={(e) => {
            setSearchQuery(e.target.value)
            setPage(0)
          }}
          placeholder="Search tools, jobs, prompts, pricing, URLs, or @username..."
          className="w-full pl-11 pr-16 py-3 bg-white border border-slate-300 rounded-xl text-slate-900 placeholder-slate-500 focus:outline-none focus:ring-2 focus:ring-indigo-600 focus:border-indigo-600 shadow-sm text-sm"
        />
        {searchQuery && (
          <button
            onClick={() => setSearchQuery('')}
            className="absolute right-4 top-1/2 -translate-y-1/2 text-xs font-semibold text-slate-600 hover:text-slate-900"
          >
            Clear
          </button>
        )}
      </div>

      {/* Category Filter Tabs & View Mode Toggle */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3">
        <div className="flex items-center gap-2 overflow-x-auto pb-1">
          <button
            onClick={() => {
              setSelectedCategory('ALL')
              setSelectedSubCategory('ALL')
              setPage(0)
            }}
            className={`flex items-center gap-2 px-3 py-1.5 rounded-xl text-xs font-semibold transition whitespace-nowrap ${
              selectedCategory === 'ALL'
                ? 'bg-slate-900 text-white shadow-sm'
                : 'bg-white text-slate-800 hover:bg-slate-100 border border-slate-300'
            }`}
          >
            <Layers size={14} />
            All
            <span className={`px-1.5 py-0.5 rounded-full text-[11px] font-bold ${
              selectedCategory === 'ALL' ? 'bg-slate-700 text-white' : 'bg-slate-200 text-slate-800'
            }`}>
              {totalItemsCount}
            </span>
          </button>

          {categories.map((cat) => {
            const Icon = getCategoryIcon(cat.name)
            const isSelected = selectedCategory.toLowerCase() === cat.name.toLowerCase()
            return (
              <button
                key={cat.name}
                onClick={() => {
                  setSelectedCategory(cat.name)
                  setSelectedSubCategory('ALL')
                  setPage(0)
                }}
                className={`flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-xs font-semibold transition whitespace-nowrap ${
                  isSelected
                    ? 'bg-indigo-700 text-white shadow-sm'
                    : 'bg-white text-slate-800 hover:bg-slate-100 border border-slate-300'
                }`}
              >
                <Icon size={14} />
                {cat.name}
                <span className={`px-1.5 py-0.5 rounded-full text-[11px] font-bold ${
                  isSelected ? 'bg-indigo-900 text-white' : 'bg-slate-200 text-slate-800'
                }`}>
                  {cat.count}
                </span>
              </button>
            )
          })}
        </div>

        <div className="inline-flex items-center bg-slate-200 p-1 rounded-xl border border-slate-300 shrink-0 self-start sm:self-auto">
          <button
            onClick={() => setViewMode('cards')}
            className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-semibold transition ${
              viewMode === 'cards' ? 'bg-white text-slate-900 shadow-sm' : 'text-slate-700 hover:text-slate-900'
            }`}
          >
            <LayoutGrid size={14} /> Cards
          </button>
          <button
            onClick={() => setViewMode('aggregated')}
            className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-semibold transition ${
              viewMode === 'aggregated' ? 'bg-white text-indigo-800 shadow-sm' : 'text-slate-700 hover:text-slate-900'
            }`}
          >
            <Boxes size={14} /> Group by Entity ({aggregatedEntities.length})
          </button>
        </div>
      </div>

      {/* Subcategory Filter Pills + Quick Compare Bar */}
      {(currentSubCategories.length > 0 || comparableGroups.length > 0) && (
        <div className="bg-white p-3 rounded-xl border border-slate-300 space-y-2.5">
          {currentSubCategories.length > 0 && (
            <div className="flex items-center gap-2 flex-wrap">
              <span className="text-[11px] font-bold text-slate-700 uppercase tracking-wider flex items-center gap-1 mr-1">
                <Filter size={12} /> Subcategories:
              </span>
              <button
                onClick={() => { setSelectedSubCategory('ALL'); setPage(0) }}
                className={`px-2.5 py-1 rounded-lg text-xs font-semibold transition ${
                  selectedSubCategory === 'ALL' ? 'bg-indigo-100 text-indigo-900 border border-indigo-300' : 'text-slate-700 hover:bg-slate-100'
                }`}
              >
                All
              </button>
              {currentSubCategories.map((sub) => (
                <button
                  key={sub.name}
                  onClick={() => { setSelectedSubCategory(sub.name); setPage(0) }}
                  className={`px-2.5 py-1 rounded-lg text-xs font-semibold transition flex items-center gap-1 ${
                    selectedSubCategory.toLowerCase() === sub.name.toLowerCase()
                      ? 'bg-indigo-700 text-white shadow-sm'
                      : 'bg-slate-100 text-slate-800 hover:bg-slate-200 border border-slate-300'
                  }`}
                >
                  {sub.name} <span className="opacity-80">({sub.count})</span>
                </button>
              ))}
            </div>
          )}

          {comparableGroups.length > 0 && (
            <div className="flex items-center gap-2 flex-wrap pt-1 border-t border-slate-200">
              <span className="text-[11px] font-bold text-indigo-900 uppercase tracking-wider flex items-center gap-1 mr-1">
                <Columns size={12} /> Compare Side-by-Side:
              </span>
              {comparableGroups.slice(0, 6).map(([label, list]) => (
                <button
                  key={label}
                  onClick={() => {
                    setCompareTitle(label)
                    setCompareItems(list.slice(0, 4))
                  }}
                  className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg text-xs font-semibold bg-indigo-50 hover:bg-indigo-100 text-indigo-900 border border-indigo-300 transition"
                >
                  <Columns size={12} />
                  {label} ({list.length})
                </button>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Main Content */}
      {isLoading ? (
        <CardSkeletonGrid count={4} />
      ) : items.length === 0 ? (
        <div className="bg-white rounded-2xl border border-slate-300 p-12 text-center">
          <div className="w-16 h-16 bg-indigo-100 text-indigo-700 rounded-full flex items-center justify-center mx-auto mb-4">
            <Sparkles size={32} />
          </div>
          <h3 className="text-lg font-bold text-slate-900">No Knowledge Items Found</h3>
          <p className="text-sm text-slate-600 max-w-md mx-auto mt-2">
            {searchQuery
              ? `No items matched "${searchQuery}". Try another keyword or reset filters.`
              : 'Knowledge items are extracted automatically whenever a Reel is processed.'}
          </p>
        </div>
      ) : viewMode === 'aggregated' ? (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-5">
          {aggregatedEntities.map((entity, idx) => {
            const Icon = getCategoryIcon(entity.category)
            const colorClass = getCategoryColor(entity.category)

            return (
              <div
                key={idx}
                className="bg-white rounded-2xl border border-slate-300 hover:border-indigo-500 p-5 shadow-sm hover:shadow-md transition flex flex-col justify-between space-y-4"
              >
                <div className="space-y-3">
                  <div className="flex items-center justify-between gap-2 flex-wrap">
                    <span className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-md text-xs font-bold border ${colorClass}`}>
                      <Icon size={13} /> {entity.category}
                    </span>
                    <span className="inline-flex items-center gap-1 px-2.5 py-1 rounded-full text-xs font-bold bg-indigo-100 text-indigo-900 border border-indigo-300">
                      <Film size={12} /> {entity.count} {entity.count === 1 ? 'Reel' : 'Reels'}
                    </span>
                  </div>

                  <h4 className="text-lg font-bold text-slate-900 flex items-center justify-between gap-2">
                    <span>{entity.title}</span>
                    {entity.urls[0] && (
                      <a href={entity.urls[0]} target="_blank" rel="noopener noreferrer" className="text-slate-600 hover:text-indigo-700 p-1">
                        <ExternalLink size={16} />
                      </a>
                    )}
                  </h4>

                  {entity.conflictNote && (
                    <div className="p-2.5 bg-amber-100 border border-amber-400 rounded-xl text-xs font-semibold text-amber-950 flex items-start gap-2">
                      <AlertTriangle size={14} className="shrink-0 mt-0.5 text-amber-800" />
                      <span>{entity.conflictNote}</span>
                    </div>
                  )}

                  {entity.subCategories.length > 0 && (
                    <div className="flex flex-wrap gap-1.5">
                      {entity.subCategories.map((sub, i) => (
                        <span key={i} className="text-xs px-2 py-0.5 bg-slate-100 text-slate-800 rounded-md font-semibold border border-slate-300">
                          {sub}
                        </span>
                      ))}
                    </div>
                  )}

                  {entity.items[0]?.summary && (
                    <p className="text-xs text-slate-700 line-clamp-3 leading-relaxed">{entity.items[0].summary}</p>
                  )}

                  {entity.keyDataList.length > 0 && (
                    <div className="p-3 bg-amber-50 border border-amber-300 rounded-xl text-xs space-y-1">
                      <span className="font-bold text-amber-900">Combined Key Data:</span>
                      <ul className="space-y-1 text-amber-950 font-medium leading-snug list-disc pl-4">
                        {entity.keyDataList.slice(0, 3).map((kd, i) => (
                          <li key={i}>{kd}</li>
                        ))}
                      </ul>
                    </div>
                  )}
                </div>

                <div className="pt-3 border-t border-slate-200 text-xs flex items-center justify-between gap-2">
                  <div className="flex items-center gap-1.5 text-slate-700 truncate">
                    <User size={13} className="text-slate-500 shrink-0" />
                    <span className="font-semibold text-slate-900 truncate">
                      {entity.requesters.map(r => r.username ? '@' + r.username : r.name).filter(Boolean).slice(0, 2).join(', ') || 'Community'}
                      {entity.requesters.length > 2 ? ` +${entity.requesters.length - 2}` : ''}
                    </span>
                  </div>

                  <div className="flex items-center gap-2 shrink-0">
                    {entity.items.length >= 2 && (
                      <button
                        onClick={() => {
                          setCompareTitle(entity.title)
                          setCompareItems(entity.items.slice(0, 4))
                        }}
                        className="inline-flex items-center gap-1 text-indigo-800 hover:text-indigo-950 font-bold"
                      >
                        <Columns size={13} /> Compare
                      </button>
                    )}
                    <button
                      onClick={() => setPreviewItem(entity.items[0])}
                      className="inline-flex items-center gap-1 text-slate-800 hover:text-indigo-700 font-bold"
                    >
                      <Eye size={13} /> Preview
                    </button>
                  </div>
                </div>
              </div>
            )
          })}
        </div>
      ) : (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-5">
          {items.map((item) => {
            const Icon = getCategoryIcon(item.category)
            const colorClass = getCategoryColor(item.category)
            const subCount = items.filter(i => i.subCategory && item.subCategory && i.subCategory.toLowerCase() === item.subCategory.toLowerCase() && i.subCategory.toLowerCase() !== 'general').length

            return (
              <div
                key={item.id}
                className="bg-white rounded-2xl border border-slate-300 hover:border-indigo-500 shadow-sm hover:shadow-md transition flex flex-col justify-between overflow-hidden group"
              >
                <div className="p-5 space-y-3">
                  {/* Category, Subcategory & Link Health */}
                  <div className="flex items-center justify-between gap-2 flex-wrap">
                    <span className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-md text-xs font-bold border ${colorClass}`}>
                      <Icon size={13} /> {item.category}
                    </span>
                    <LinkHealthBadge status={item.linkStatus} code={item.linkHttpCode} verifiedAt={item.lastVerifiedAt} />
                  </div>

                  {/* Title & Actions */}
                  <div className="flex items-start justify-between gap-2">
                    <div className="min-w-0">
                      <h4 className="text-base font-bold text-slate-900 group-hover:text-indigo-800 transition truncate">
                        {item.title}
                      </h4>
                      {item.subCategory && (
                        <div className="flex items-center gap-1.5 mt-1">
                          <span className="text-[11px] px-2 py-0.5 bg-slate-100 text-slate-800 rounded-md font-semibold border border-slate-300">
                            {item.subCategory}
                          </span>
                          {subCount >= 2 && (
                            <button
                              onClick={() => openCompareForSub(item.subCategory)}
                              className="text-[11px] font-bold text-indigo-700 hover:underline inline-flex items-center gap-0.5"
                              title="Compare items in this subcategory side-by-side"
                            >
                              <Columns size={11} /> Compare ({subCount})
                            </button>
                          )}
                        </div>
                      )}
                    </div>
                    <div className="flex items-center gap-1 shrink-0">
                      <button
                        onClick={() => setPreviewItem(item)}
                        className="text-slate-600 hover:text-indigo-700 p-1 rounded hover:bg-slate-100"
                        title="Preview Reel & Data"
                      >
                        <Eye size={15} />
                      </button>
                      {item.url && (
                        <a
                          href={item.url}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="text-slate-600 hover:text-indigo-700 p-1 rounded hover:bg-slate-100"
                          title="Open Resource URL"
                        >
                          <ExternalLink size={15} />
                        </a>
                      )}
                    </div>
                  </div>

                  {/* Conflict Warning */}
                  {item.conflictNote && (
                    <div className="p-2.5 bg-amber-100 border border-amber-400 rounded-xl text-xs font-semibold text-amber-950 flex items-start gap-2">
                      <AlertTriangle size={14} className="shrink-0 mt-0.5 text-amber-800" />
                      <span>{item.conflictNote}</span>
                    </div>
                  )}

                  {item.summary && (
                    <p className="text-xs text-slate-700 line-clamp-3 leading-relaxed">{item.summary}</p>
                  )}

                  {item.keyData && (
                    <div className="p-3 bg-amber-50 border border-amber-300 rounded-xl text-xs space-y-1">
                      <span className="font-bold text-amber-900">Key Data:</span>
                      <p className="text-amber-950 font-medium leading-snug">{item.keyData}</p>
                    </div>
                  )}

                  {item.tags && item.tags.length > 0 && (
                    <div className="flex flex-wrap gap-1 pt-0.5">
                      {item.tags.slice(0, 4).map((t, i) => (
                        <span key={i} className="text-[11px] font-medium px-2 py-0.5 bg-slate-100 text-slate-700 rounded-md border border-slate-200">
                          #{t}
                        </span>
                      ))}
                    </div>
                  )}

                  {/* One-click Workflow Buttons */}
                  <div className="flex items-center gap-1.5 pt-1 flex-wrap">
                    <button
                      onClick={() => handleCopyText(item.id, item.url || item.keyData || item.summary || item.title)}
                      className="inline-flex items-center gap-1 px-2 py-1 rounded-md text-[11px] font-semibold bg-slate-100 hover:bg-slate-200 text-slate-800 border border-slate-300 transition"
                    >
                      {copiedItemId === item.id ? <Check size={12} className="text-emerald-700" /> : <Copy size={12} />}
                      {copiedItemId === item.id ? 'Copied' : item.url ? 'Copy URL' : 'Copy Data'}
                    </button>
                    <button
                      onClick={() => handleCopyText(`md-${item.id}`, itemToMarkdown(item))}
                      className="inline-flex items-center gap-1 px-2 py-1 rounded-md text-[11px] font-semibold bg-slate-100 hover:bg-slate-200 text-slate-800 border border-slate-300 transition"
                    >
                      {copiedItemId === `md-${item.id}` ? <Check size={12} className="text-emerald-700" /> : <Copy size={12} />}
                      {copiedItemId === `md-${item.id}` ? 'Copied MD' : 'Markdown'}
                    </button>
                    <button
                      onClick={() => {
                        setReminderItem(item)
                        setReminderNote(`Follow up: ${item.title}`)
                      }}
                      className="inline-flex items-center gap-1 px-2 py-1 rounded-md text-[11px] font-semibold bg-amber-100 hover:bg-amber-200 text-amber-950 border border-amber-300 transition"
                      title={item.requesterUsername ? `Schedule DM reminder to @${item.requesterUsername}` : 'Schedule DM reminder'}
                    >
                      <Bell size={12} /> Remind
                    </button>
                  </div>
                </div>

                {/* Provenance Footer */}
                <div className="p-3.5 bg-slate-100 border-t border-slate-200 text-xs text-slate-700 space-y-1.5">
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-1.5 truncate">
                      <Film size={13} className="text-slate-600 shrink-0" />
                      <Link
                        to={`/reels/${item.reelId}`}
                        className="font-semibold text-indigo-800 hover:underline truncate"
                        title={item.sourceReelTitle || 'View Source Reel'}
                      >
                        {item.sourceReelTitle || 'Source Reel'}
                      </Link>
                    </div>
                    {item.sourceReelUrl && (
                      <a href={item.sourceReelUrl} target="_blank" rel="noopener noreferrer" className="text-slate-600 hover:text-indigo-700 shrink-0">
                        <ExternalLink size={12} />
                      </a>
                    )}
                  </div>

                  <div className="flex items-center justify-between gap-2 pt-1 border-t border-slate-300/60">
                    <div className="flex items-center gap-1.5 truncate">
                      {item.requesterAvatarUrl ? (
                        <img src={item.requesterAvatarUrl} alt="Avatar" className="w-4 h-4 rounded-full object-cover" />
                      ) : (
                        <User size={13} className="text-slate-600 shrink-0" />
                      )}
                      <span className="font-semibold text-slate-900 truncate">
                        {item.requesterUsername
                          ? `@${item.requesterUsername}`
                          : item.requesterName || (item.requesterId ? `User ${item.requesterId.substring(0, 6)}` : 'DM Webhook')}
                      </span>
                    </div>
                    <span className="flex items-center gap-1 text-[11px] font-medium text-slate-600 shrink-0">
                      <Clock size={11} />
                      {new Date(item.createdAt).toLocaleDateString()}
                    </span>
                  </div>
                </div>
              </div>
            )
          })}
        </div>
      )}

      {/* Pagination */}
      {pageData && pageData.totalPages > 1 && (
        <div className="flex justify-between items-center p-4 bg-white rounded-xl border border-slate-300">
          <button
            onClick={() => setPage((p) => Math.max(0, p - 1))}
            disabled={page === 0}
            className="px-4 py-2 text-xs font-semibold border border-slate-300 rounded-lg text-slate-800 disabled:opacity-50 hover:bg-slate-100"
          >
            Previous
          </button>
          <span className="text-xs font-semibold text-slate-700">
            Page {page + 1} of {pageData.totalPages} ({pageData.totalElements} total items)
          </span>
          <button
            onClick={() => setPage((p) => p + 1)}
            disabled={page >= pageData.totalPages - 1}
            className="px-4 py-2 text-xs font-semibold border border-slate-300 rounded-lg text-slate-800 disabled:opacity-50 hover:bg-slate-100"
          >
            Next
          </button>
        </div>
      )}

      {/* ── SIDE-BY-SIDE REEL THUMBNAIL & DATA PREVIEW MODAL ── */}
      {previewItem && (
        <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/65 backdrop-blur-sm">
          <div className="bg-white rounded-2xl shadow-2xl max-w-4xl w-full max-h-[90vh] flex flex-col overflow-hidden border border-slate-300">
            <div className="p-4 border-b border-slate-200 flex items-center justify-between bg-slate-100">
              <div className="flex items-center gap-2 min-w-0">
                <Film className="text-indigo-700 shrink-0" size={20} />
                <h3 className="text-base font-bold text-slate-900 truncate">{previewItem.title}</h3>
              </div>
              <button onClick={() => setPreviewItem(null)} className="p-1.5 text-slate-600 hover:text-slate-900 rounded-lg hover:bg-slate-200">
                <X size={18} />
              </button>
            </div>

            <div className="p-6 overflow-y-auto grid grid-cols-1 md:grid-cols-2 gap-6">
              <div className="space-y-3">
                <div className="relative aspect-[9/16] max-h-[460px] mx-auto bg-slate-950 rounded-xl overflow-hidden shadow-inner border border-slate-300">
                  <ReelThumb reelId={previewItem.reelId} title={previewItem.sourceReelTitle} className="w-full h-full" />
                  <div className="absolute inset-x-0 bottom-0 p-4 bg-gradient-to-t from-black/85 via-black/40 to-transparent text-white space-y-2">
                    <p className="text-xs font-semibold line-clamp-2">{previewItem.sourceReelTitle || 'Instagram Reel'}</p>
                    {previewItem.sourceReelUrl && (
                      <a
                        href={previewItem.sourceReelUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        className="inline-flex items-center gap-1.5 px-3 py-1.5 bg-gradient-to-r from-purple-600 to-pink-600 text-white font-semibold text-xs rounded-lg shadow hover:opacity-90"
                      >
                        <ExternalLink size={13} /> Watch on Instagram
                      </a>
                    )}
                  </div>
                </div>
                <div className="flex items-center justify-between text-xs p-3 bg-slate-100 rounded-xl border border-slate-200">
                  <span className="text-slate-700 font-medium">Source Reel Breakdown:</span>
                  <Link to={`/reels/${previewItem.reelId}`} className="text-indigo-800 font-bold hover:underline">
                    Open Full Detail →
                  </Link>
                </div>
              </div>

              <div className="space-y-4">
                <div className="space-y-2">
                  <div className="flex items-center gap-2 flex-wrap">
                    <span className={`px-2.5 py-1 rounded-md text-xs font-bold border ${getCategoryColor(previewItem.category)}`}>
                      {previewItem.category}
                    </span>
                    {previewItem.subCategory && (
                      <span className="text-xs px-2 py-0.5 bg-slate-100 text-slate-800 rounded-md font-semibold border border-slate-300">
                        {previewItem.subCategory}
                      </span>
                    )}
                    <LinkHealthBadge status={previewItem.linkStatus} code={previewItem.linkHttpCode} verifiedAt={previewItem.lastVerifiedAt} />
                  </div>
                  <h2 className="text-2xl font-bold text-slate-900">{previewItem.title}</h2>
                </div>

                {previewItem.conflictNote && (
                  <div className="p-3 bg-amber-100 border border-amber-400 rounded-xl text-xs font-semibold text-amber-950 flex items-start gap-2">
                    <AlertTriangle size={15} className="shrink-0 mt-0.5 text-amber-800" />
                    <span>{previewItem.conflictNote}</span>
                  </div>
                )}

                {previewItem.summary && (
                  <div>
                    <h5 className="text-xs font-bold text-slate-700 uppercase tracking-wider mb-1">Summary</h5>
                    <p className="text-sm text-slate-800 leading-relaxed bg-slate-50 p-3 rounded-xl border border-slate-200">
                      {previewItem.summary}
                    </p>
                  </div>
                )}

                {previewItem.keyData && (
                  <div className="p-4 bg-amber-50 border border-amber-300 rounded-xl space-y-1.5">
                    <span className="text-xs font-bold text-amber-900">Key Data & Pricing</span>
                    <p className="text-sm text-amber-950 font-medium leading-relaxed">{previewItem.keyData}</p>
                  </div>
                )}

                {previewItem.url && (
                  <div>
                    <h5 className="text-xs font-bold text-slate-700 uppercase tracking-wider mb-1">Resource Link</h5>
                    <div className="flex items-center gap-2">
                      <a href={previewItem.url} target="_blank" rel="noopener noreferrer" className="text-sm text-indigo-800 hover:underline font-semibold break-all">
                        {previewItem.url}
                      </a>
                      <button
                        onClick={() => handleCopyText(`prev-${previewItem.id}`, previewItem.url!)}
                        className="p-1.5 rounded-lg border border-slate-300 text-slate-700 hover:bg-slate-100 shrink-0"
                      >
                        {copiedItemId === `prev-${previewItem.id}` ? <Check size={14} className="text-emerald-700" /> : <Copy size={14} />}
                      </button>
                    </div>
                  </div>
                )}

                <div className="p-4 bg-slate-100 rounded-xl border border-slate-300 space-y-2 text-xs">
                  <div className="flex items-center justify-between text-slate-700">
                    <span className="font-semibold">Requested By:</span>
                    <span className="font-bold text-slate-900">{previewItem.requesterUsername ? `@${previewItem.requesterUsername}` : previewItem.requesterName || 'Follower'}</span>
                  </div>
                  <div className="flex items-center justify-between text-slate-700">
                    <span className="font-semibold">Extracted At:</span>
                    <span className="font-medium text-slate-900">{new Date(previewItem.createdAt).toLocaleString()}</span>
                  </div>
                  {previewItem.lastVerifiedAt && (
                    <div className="flex items-center justify-between text-slate-700">
                      <span className="font-semibold">Link Verified:</span>
                      <span className="font-medium text-slate-900">{new Date(previewItem.lastVerifiedAt).toLocaleString()}</span>
                    </div>
                  )}
                </div>
              </div>
            </div>

            <div className="p-4 border-t border-slate-200 bg-slate-100 flex justify-end gap-2">
              <button
                onClick={() => {
                  const target = previewItem
                  setPreviewItem(null)
                  setReminderItem(target)
                  setReminderNote(`Follow up: ${target.title}`)
                }}
                className="inline-flex items-center gap-1.5 px-4 py-2 bg-amber-500 hover:bg-amber-600 text-slate-950 rounded-lg text-xs font-bold transition"
              >
                <Bell size={14} /> Set DM Reminder
              </button>
              <button
                onClick={() => setPreviewItem(null)}
                className="px-4 py-2 bg-slate-900 text-white rounded-lg text-xs font-semibold hover:bg-slate-800 transition"
              >
                Close
              </button>
            </div>
          </div>
        </div>
      )}

      {/* ── SIDE-BY-SIDE TOOL COMPARISON MODAL ── */}
      {compareItems && compareItems.length >= 2 && (
        <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/65 backdrop-blur-sm">
          <div className="bg-white rounded-2xl shadow-2xl max-w-6xl w-full max-h-[90vh] flex flex-col overflow-hidden border border-slate-300">
            <div className="p-4 border-b border-slate-200 flex items-center justify-between bg-slate-900 text-white">
              <div className="flex items-center gap-2">
                <Columns size={18} className="text-indigo-300" />
                <h3 className="text-base font-bold">Side-by-Side Comparison: {compareTitle}</h3>
              </div>
              <button onClick={() => setCompareItems(null)} className="p-1.5 hover:bg-slate-800 rounded-lg">
                <X size={18} />
              </button>
            </div>

            <div className="p-5 overflow-x-auto overflow-y-auto">
              <div className="grid gap-4" style={{ gridTemplateColumns: `repeat(${compareItems.length}, minmax(230px, 1fr))` }}>
                {compareItems.map((it) => (
                  <div key={it.id} className="border border-slate-300 rounded-xl bg-slate-50 flex flex-col overflow-hidden">
                    <div className="h-36 bg-slate-900 relative overflow-hidden">
                      <ReelThumb reelId={it.reelId} title={it.sourceReelTitle} className="w-full h-full" />
                    </div>
                    <div className="p-4 space-y-3 flex-1 text-xs">
                      <div>
                        <h4 className="text-base font-bold text-slate-900">{it.title}</h4>
                        <div className="mt-1 flex items-center gap-1.5 flex-wrap">
                          <LinkHealthBadge status={it.linkStatus} code={it.linkHttpCode} verifiedAt={it.lastVerifiedAt} />
                        </div>
                      </div>

                      {it.conflictNote && (
                        <div className="p-2 bg-amber-100 border border-amber-400 rounded-lg text-amber-950 font-semibold flex items-start gap-1.5">
                          <AlertTriangle size={12} className="shrink-0 mt-0.5" />
                          <span>{it.conflictNote}</span>
                        </div>
                      )}

                      <div>
                        <div className="text-[11px] font-bold uppercase text-slate-600 mb-0.5">Summary</div>
                        <p className="text-slate-800 leading-relaxed">{it.summary || '—'}</p>
                      </div>

                      <div className="p-2.5 bg-amber-50 border border-amber-300 rounded-lg">
                        <div className="text-[11px] font-bold uppercase text-amber-900 mb-0.5">Key Data / Pricing</div>
                        <p className="text-amber-950 font-medium">{it.keyData || 'Not specified'}</p>
                      </div>

                      <div>
                        <div className="text-[11px] font-bold uppercase text-slate-600 mb-0.5">URL</div>
                        {it.url ? (
                          <a href={it.url} target="_blank" rel="noopener noreferrer" className="text-indigo-800 font-semibold hover:underline break-all">
                            {it.url}
                          </a>
                        ) : (
                          <span className="text-slate-600 italic">No URL extracted</span>
                        )}
                      </div>

                      <div>
                        <div className="text-[11px] font-bold uppercase text-slate-600 mb-0.5">Source Reel</div>
                        <Link to={`/reels/${it.reelId}`} className="text-indigo-800 font-semibold hover:underline">
                          {it.sourceReelTitle || 'View Reel'}
                        </Link>
                      </div>
                    </div>
                  </div>
                ))}
              </div>
            </div>

            <div className="p-3.5 border-t border-slate-200 bg-slate-100 flex justify-end">
              <button onClick={() => setCompareItems(null)} className="px-4 py-2 bg-slate-900 text-white rounded-lg text-xs font-semibold hover:bg-slate-800">
                Close Comparison
              </button>
            </div>
          </div>
        </div>
      )}

      {/* ── SET DEADLINE REMINDER MODAL ── */}
      {reminderItem && (
        <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/60 backdrop-blur-sm">
          <div className="bg-white rounded-2xl shadow-2xl max-w-md w-full border border-slate-300 overflow-hidden">
            <div className="p-4 border-b border-slate-200 flex items-center justify-between bg-amber-50">
              <h3 className="text-sm font-bold text-amber-950 flex items-center gap-2">
                <Bell size={16} className="text-amber-700" /> Schedule Instagram DM Reminder
              </h3>
              <button onClick={() => setReminderItem(null)} className="p-1 text-slate-600 hover:text-slate-900"><X size={16} /></button>
            </div>
            <div className="p-5 space-y-4 text-sm">
              <div className="p-3 bg-slate-100 rounded-xl border border-slate-200 text-xs space-y-1">
                <div className="font-bold text-slate-900">{reminderItem.title}</div>
                <div className="text-slate-700">
                  Recipient:{' '}
                  <span className="font-semibold text-slate-900">
                    {reminderItem.requesterUsername ? `@${reminderItem.requesterUsername}` : reminderItem.requesterId || 'Not linked'}
                  </span>
                </div>
              </div>

              <div>
                <label className="block text-xs font-bold text-slate-800 mb-1">Reminder Message</label>
                <input
                  type="text"
                  value={reminderNote}
                  onChange={(e) => setReminderNote(e.target.value)}
                  className="w-full px-3 py-2 border border-slate-300 rounded-lg text-sm text-slate-900 focus:ring-2 focus:ring-indigo-600"
                />
              </div>

              <div>
                <label className="block text-xs font-bold text-slate-800 mb-1">Send DM On (Local Time)</label>
                <input
                  type="datetime-local"
                  value={reminderDate}
                  onChange={(e) => setReminderDate(e.target.value)}
                  className="w-full px-3 py-2 border border-slate-300 rounded-lg text-sm text-slate-900 focus:ring-2 focus:ring-indigo-600"
                />
              </div>
            </div>
            <div className="p-4 border-t border-slate-200 bg-slate-50 flex justify-end gap-2">
              <button onClick={() => setReminderItem(null)} className="px-3 py-2 text-xs font-semibold text-slate-700 hover:bg-slate-200 rounded-lg">
                Cancel
              </button>
              <button
                disabled={reminderMutation.isPending || !reminderItem.requesterId}
                onClick={() => {
                  const iso = new Date(reminderDate).toISOString()
                  reminderMutation.mutate({ id: reminderItem.id, remindAt: iso, title: reminderNote })
                }}
                className="px-4 py-2 text-xs font-bold bg-indigo-700 hover:bg-indigo-800 text-white rounded-lg disabled:opacity-50"
              >
                {reminderMutation.isPending ? 'Scheduling...' : 'Schedule DM Reminder'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
