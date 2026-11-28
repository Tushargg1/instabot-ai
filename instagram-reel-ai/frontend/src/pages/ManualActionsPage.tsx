import { useState } from 'react'
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../api/client'
import type { ManualAction } from '../types'
import { RefreshCw } from 'lucide-react'

export default function ManualActionsPage() {
  const [page, setPage] = useState(0)
  const [filter, setFilter] = useState('')
  const [activeActionForLink, setActiveActionForLink] = useState<ManualAction | null>(null)
  const [manualLinkInput, setManualLinkInput] = useState('')
  const [copyNotice, setCopyNotice] = useState<string | null>(null)
  const queryClient = useQueryClient()

  const { data, isLoading } = useQuery({
    queryKey: ['manual-actions', page, filter],
    queryFn: () => apiClient.getManualActions(page, 20, filter || undefined),
    refetchInterval: 5000,
  })

  const { data: workerLive } = useQuery({
    queryKey: ['worker-live-status'],
    queryFn: () => apiClient.getWorkerLiveStatus(),
    refetchInterval: 4000,
  })

  const claimMutation = useMutation({
    mutationFn: (id: string) => apiClient.claimAction(id, 600),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['manual-actions'] }),
  })

  const autoExecuteMutation = useMutation({
    mutationFn: (id: string) => apiClient.autoExecuteAction(id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['manual-actions'] })
      setCopyNotice('🤖 Background worker dispatched! Commenting on Reel and awaiting ManyChat DM...')
      setTimeout(() => setCopyNotice(null), 4000)
    },
  })

  const recaptureMutation = useMutation({
    mutationFn: (id: string) => apiClient.recaptureAction(id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['manual-actions'] })
      setCopyNotice('🤖 Recapture triggered! Worker will re-check Reel and creator DMs to extract link.')
      setTimeout(() => setCopyNotice(null), 4000)
    },
  })

  const saveLinkMutation = useMutation({
    mutationFn: ({ id, link }: { id: string; link: string }) => apiClient.saveActionLink(id, link),
    onSuccess: () => {
      setActiveActionForLink(null)
      setManualLinkInput('')
      queryClient.invalidateQueries({ queryKey: ['manual-actions'] })
    },
  })

  const handleCopyAndOpen = (action: ManualAction) => {
    const keyword = action.actionPayload || ''
    if (keyword) {
      navigator.clipboard.writeText(keyword)
      setCopyNotice(`Copied "${keyword}" to clipboard! Opening Reel...`)
      setTimeout(() => setCopyNotice(null), 3000)
    }
    if (action.reelUrl) {
      window.open(action.reelUrl, '_blank')
    }
  }

  const statusColor = (status: string) => {
    switch (status) {
      case 'PENDING': return 'bg-amber-100 text-amber-800 border-amber-200'
      case 'CLAIMED': return 'bg-blue-100 text-blue-800 border-blue-200'
      case 'COMPLETED': return 'bg-emerald-100 text-emerald-800 border-emerald-200'
      case 'FAILED': return 'bg-rose-100 text-rose-800 border-rose-200'
      case 'CANCELLED': return 'bg-gray-100 text-gray-700 border-gray-200'
      default: return 'bg-gray-100 text-gray-700 border-gray-200'
    }
  }

  return (
    <div className="space-y-6">
      {/* Header & Worker Info */}
      <div className="bg-gradient-to-r from-blue-900 via-indigo-900 to-purple-900 rounded-2xl p-6 text-white shadow-lg">
        <div className="flex flex-col md:flex-row md:items-center justify-between gap-4">
          <div>
            <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-blue-500/20 text-blue-200 text-xs font-semibold uppercase tracking-wider mb-2">
              <span className="w-2 h-2 rounded-full bg-emerald-400 animate-pulse" />
              Automated Link Extraction Engine
            </div>
            <h2 className="text-2xl font-bold tracking-tight">Comment-to-Link Extraction & Creator Actions</h2>
            <p className="text-blue-200 text-sm mt-1 max-w-2xl">
              When creators require comments (e.g. <i>"Comment CERTIFIED for links"</i>), our workers follow the creator,
              post the comment keyword, and our AI automatically captures the resource link from their incoming DM and fans it out to your followers!
            </p>
          </div>
          <div className="flex items-center gap-3 flex-wrap">
            <span className="text-xs bg-white/10 px-3 py-1.5 rounded-lg border border-white/15">
              Live Link Harvester: <strong className="text-emerald-300">ACTIVE</strong>
            </span>
            {workerLive?.online ? (
              <span className="text-xs bg-emerald-500/20 px-3 py-1.5 rounded-lg border border-emerald-400/40 text-emerald-200 flex items-center gap-1.5" title="Worker is online and connected">
                <span className="w-2 h-2 rounded-full bg-emerald-400 animate-pulse" />
                Comment Worker: <strong className="text-white">ACTIVE</strong> ({workerLive.status})
              </span>
            ) : (
              <span className="text-xs bg-rose-500/20 px-3 py-1.5 rounded-lg border border-rose-400/40 text-rose-200 flex items-center gap-1.5" title="Worker is offline. Double-click 2_START_AUTO_COMMENTER.bat on your PC to connect.">
                <span className="w-2 h-2 rounded-full bg-rose-400" />
                Comment Worker: <strong className="text-rose-300">NOT RESPONDING</strong>
              </span>
            )}
          </div>
        </div>
      </div>

      {copyNotice && (
        <div className="p-3 bg-emerald-50 border border-emerald-200 text-emerald-800 text-sm rounded-xl flex items-center justify-between shadow-sm">
          <span>✨ {copyNotice}</span>
          <button onClick={() => setCopyNotice(null)} className="text-emerald-600 font-bold ml-4">✕</button>
        </div>
      )}

      {/* Filter and stats */}
      <div className="flex items-center justify-between bg-white p-4 rounded-xl border border-gray-200 shadow-sm">
        <div className="flex items-center gap-2">
          <span className="text-sm font-semibold text-gray-700">Filter by Status:</span>
          <select
            value={filter}
            onChange={(e) => { setFilter(e.target.value); setPage(0) }}
            className="border border-gray-300 rounded-lg px-3 py-1.5 text-sm bg-white text-gray-800 focus:outline-none focus:ring-2 focus:ring-blue-500"
          >
            <option value="">All Actions</option>
            <option value="PENDING">Pending (Action Required)</option>
            <option value="CLAIMED">Claimed (Worker In-Progress)</option>
            <option value="COMPLETED">Completed (Link Harvested)</option>
            <option value="FAILED">Failed</option>
          </select>
        </div>
        <div className="text-sm text-gray-500">
          Total detected: <strong>{data?.totalElements || 0}</strong> actions
        </div>
      </div>

      {/* Main Table */}
      {isLoading ? (
        <div className="text-center py-16 bg-white rounded-2xl border border-gray-200">
          <div className="inline-block animate-spin rounded-full h-8 w-8 border-b-2 border-blue-600 mb-2" />
          <div className="text-gray-500 text-sm">Checking actions & worker status...</div>
        </div>
      ) : data?.content?.length ? (
        <div className="bg-white rounded-2xl border border-gray-200 overflow-hidden shadow-sm">
          <div className="overflow-x-auto">
            <table className="w-full text-left">
              <thead className="bg-gray-50 border-b border-gray-200 text-xs uppercase font-semibold text-gray-500">
                <tr>
                  <th className="px-6 py-4">Target Reel</th>
                  <th className="px-6 py-4">Required Action</th>
                  <th className="px-6 py-4">Status & Worker</th>
                  <th className="px-6 py-4">Harvested Link / Result</th>
                  <th className="px-6 py-4 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-gray-100 text-sm">
                {data.content.map((action) => (
                  <tr key={action.id} className="hover:bg-gray-50/75 transition-colors">
                    {/* Target Reel */}
                    <td className="px-6 py-4">
                      <div className="font-medium text-gray-900 max-w-[240px] truncate" title={action.reelTitle || 'Reel'}>
                        {action.reelTitle || 'Instagram Reel'}
                      </div>
                      {action.reelUrl ? (
                        <a
                          href={action.reelUrl}
                          target="_blank"
                          rel="noreferrer"
                          className="text-xs text-blue-600 hover:underline flex items-center gap-1 mt-0.5"
                        >
                          View Reel on Instagram ↗
                        </a>
                      ) : (
                        <span className="text-xs text-gray-400">Reel ID: {action.reelId?.substring(0, 8)}...</span>
                      )}
                    </td>

                    {/* Required Action & Keyword */}
                    <td className="px-6 py-4">
                      <div className="flex items-center gap-2">
                        <span className="px-2.5 py-1 rounded-md text-xs font-semibold bg-indigo-50 text-indigo-700 border border-indigo-200">
                          {action.actionType}
                        </span>
                        {action.actionPayload && (
                          <span className="px-2 py-0.5 rounded font-mono text-xs bg-gray-100 text-gray-800 font-bold border border-gray-200">
                            "{action.actionPayload}"
                          </span>
                        )}
                      </div>
                      <div className="text-xs text-gray-500 mt-1">
                        Comment keyword on Reel to trigger creator's DM bot
                      </div>
                    </td>

                    {/* Status & Worker */}
                    <td className="px-6 py-4">
                      <span className={`inline-flex items-center gap-1.5 px-2.5 py-1 text-xs rounded-full font-medium border ${statusColor(action.status)}`}>
                        {action.status === 'CLAIMED' && <span className="w-1.5 h-1.5 rounded-full bg-blue-500 animate-pulse" />}
                        {action.status}
                      </span>
                      {action.claimedByUsername && (
                        <div className="text-xs text-gray-500 mt-1">Worker: @{action.claimedByUsername}</div>
                      )}
                      <div className="text-[11px] text-gray-400 mt-0.5">{new Date(action.createdAt).toLocaleTimeString()}</div>
                    </td>

                    {/* Harvested Link / Result */}
                    <td className="px-6 py-4">
                      {action.result && (action.result.startsWith('http://') || action.result.startsWith('https://')) ? (
                        <div className="flex items-center gap-2 max-w-[280px]">
                          <a
                            href={action.result}
                            target="_blank"
                            rel="noreferrer"
                            className="text-xs font-semibold text-emerald-700 bg-emerald-50 px-2.5 py-1.5 rounded-lg border border-emerald-200 hover:bg-emerald-100 truncate block flex-1"
                            title={action.result}
                          >
                            🔗 {action.result}
                          </a>
                        </div>
                      ) : action.result ? (
                        <div className="text-xs text-blue-800 bg-blue-50/80 p-2 rounded-lg border border-blue-200 max-w-[280px]" title={action.result}>
                          <p className="line-clamp-2 leading-relaxed">{action.result}</p>
                          <span className="text-[10px] text-blue-500 font-medium mt-0.5 block">⏳ Waiting for creator DM link</span>
                        </div>
                      ) : (
                        <span className="text-xs text-gray-400 italic flex items-center gap-1">
                          <span className="w-1.5 h-1.5 rounded-full bg-amber-400 animate-pulse" />
                          Awaiting comment / DM reply...
                        </span>
                      )}
                    </td>

                    {/* Action buttons */}
                    <td className="px-6 py-4 text-right space-x-2 whitespace-nowrap">
                      {/* Copy & Open Reel Shortcut */}
                      <button
                        onClick={() => handleCopyAndOpen(action)}
                        className="px-3 py-1.5 text-xs font-medium bg-gray-100 text-gray-700 rounded-lg hover:bg-gray-200 border border-gray-300 inline-flex items-center gap-1"
                        title="Copy keyword and open Reel"
                      >
                        📋 Copy & Open
                      </button>

                      {/* Claim / Auto-execute */}
                      {action.status === 'PENDING' && (
                        <>
                          <button
                            onClick={() => autoExecuteMutation.mutate(action.id)}
                            disabled={autoExecuteMutation.isPending}
                            className="px-3 py-1.5 text-xs font-semibold bg-gradient-to-r from-purple-600 to-indigo-600 text-white rounded-lg hover:from-purple-700 hover:to-indigo-700 shadow-sm inline-flex items-center gap-1"
                            title="Trigger automated worker to comment"
                          >
                            🤖 Auto-Comment
                          </button>
                          <button
                            onClick={() => claimMutation.mutate(action.id)}
                            className="px-3 py-1.5 text-xs font-medium bg-blue-600 text-white rounded-lg hover:bg-blue-700 shadow-sm"
                          >
                            Claim Task
                          </button>
                        </>
                      )}

                      {/* Submit / Paste Link */}
                      {action.status !== 'COMPLETED' && (
                        <button
                          onClick={() => {
                            setActiveActionForLink(action)
                            setManualLinkInput('')
                          }}
                          className="px-3 py-1.5 text-xs font-medium bg-emerald-600 text-white rounded-lg hover:bg-emerald-700 shadow-sm inline-flex items-center gap-1"
                        >
                          📥 Submit Link
                        </button>
                      )}

                      {/* Recapture via Worker Auto */}
                      <button
                        onClick={() => recaptureMutation.mutate(action.id)}
                        disabled={recaptureMutation.isPending}
                        className="px-3 py-1.5 text-xs font-semibold bg-gradient-to-r from-purple-600 via-indigo-600 to-blue-600 text-white rounded-lg hover:from-purple-700 hover:to-blue-700 shadow-sm inline-flex items-center gap-1.5 transition-all"
                        title="Re-run worker: opens Reel/DMs, auto-comments, clicks ManyChat buttons and recaptures link"
                      >
                        <RefreshCw size={12} className={recaptureMutation.isPending ? "animate-spin" : ""} />
                        Recapture via Worker Auto
                      </button>

                      {action.status === 'COMPLETED' && action.result && (
                        <a
                          href={action.result}
                          target="_blank"
                          rel="noreferrer"
                          className="px-3 py-1.5 text-xs font-medium bg-emerald-100 text-emerald-800 rounded-lg hover:bg-emerald-200 border border-emerald-300 inline-flex items-center gap-1"
                        >
                          View Resource ↗
                        </a>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>

          {/* Pagination */}
          <div className="flex justify-between items-center p-4 border-t border-gray-200 bg-gray-50/50">
            <button
              onClick={() => setPage(p => Math.max(0, p - 1))}
              disabled={page === 0}
              className="px-4 py-1.5 text-xs font-medium border border-gray-300 rounded-lg bg-white disabled:opacity-50 hover:bg-gray-50"
            >
              Previous
            </button>
            <span className="text-xs text-gray-500">Page {page + 1}</span>
            <button
              onClick={() => setPage(p => p + 1)}
              disabled={!data?.content?.length || data.content.length < 20}
              className="px-4 py-1.5 text-xs font-medium border border-gray-300 rounded-lg bg-white disabled:opacity-50 hover:bg-gray-50"
            >
              Next
            </button>
          </div>
        </div>
      ) : (
        <div className="text-center py-16 bg-white rounded-2xl border border-gray-200 shadow-sm">
          <div className="text-3xl mb-2">🎉</div>
          <div className="text-gray-900 font-semibold">No pending manual actions!</div>
          <div className="text-gray-500 text-xs mt-1">
            When followers send Reels requiring a keyword comment, they will appear here and links will be auto-harvested.
          </div>
        </div>
      )}

      {/* Manual Link Submission Modal */}
      {activeActionForLink && (
        <div className="fixed inset-0 bg-black/50 z-50 flex items-center justify-center p-4">
          <div className="bg-white rounded-2xl p-6 max-w-md w-full shadow-2xl border border-gray-100">
            <h3 className="text-lg font-bold text-gray-900 mb-1">Submit Harvested Link</h3>
            <p className="text-xs text-gray-500 mb-4">
              Paste the resource link received from the creator's DM (e.g. Google Drive, Notion, Website).
              It will be saved and immediately fanned out to all followers who requested this Reel!
            </p>

            <div className="space-y-3">
              <div>
                <label className="block text-xs font-semibold text-gray-700 mb-1">Target Reel</label>
                <div className="text-xs text-gray-600 bg-gray-50 p-2 rounded-lg border border-gray-200 truncate">
                  {activeActionForLink.reelTitle || activeActionForLink.reelUrl || 'Instagram Reel'}
                </div>
              </div>

              <div>
                <label className="block text-xs font-semibold text-gray-700 mb-1">Resource URL *</label>
                <input
                  type="url"
                  placeholder="https://docs.google.com/... or https://notion.so/..."
                  value={manualLinkInput}
                  onChange={(e) => setManualLinkInput(e.target.value)}
                  className="w-full px-3 py-2 text-sm border border-gray-300 rounded-lg focus:outline-none focus:ring-2 focus:ring-emerald-500"
                  autoFocus
                />
              </div>
            </div>

            <div className="flex justify-end gap-2 mt-6">
              <button
                onClick={() => setActiveActionForLink(null)}
                className="px-4 py-2 text-xs font-medium text-gray-600 hover:bg-gray-100 rounded-lg"
              >
                Cancel
              </button>
              <button
                onClick={() => {
                  if (manualLinkInput.trim()) {
                    saveLinkMutation.mutate({ id: activeActionForLink.id, link: manualLinkInput.trim() })
                  }
                }}
                disabled={!manualLinkInput.trim() || saveLinkMutation.isPending}
                className="px-4 py-2 text-xs font-medium bg-emerald-600 text-white rounded-lg hover:bg-emerald-700 disabled:opacity-50 shadow-sm"
              >
                {saveLinkMutation.isPending ? 'Saving & Fanning Out...' : 'Save & Fan Out Link'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
