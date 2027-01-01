import { Link } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../api/client'

function summarizeJobError(message?: string | null, code?: string | null): string {
  if (!message) return code || 'Processing failed (no error details recorded)'
  const lower = message.toLowerCase()
  if (lower.includes('empty media response') || lower.includes('not granting access')) {
    return 'Instagram denied access to this Reel (private, deleted, or login-required).'
  }
  if (lower.includes('429') || lower.includes('too many requests')) {
    return 'Instagram rate-limited the download request (HTTP 429). Retry shortly.'
  }
  if (lower.includes('timed out')) {
    return 'Download or processing timed out.'
  }
  if (lower.includes('login') || lower.includes('checkpoint') || lower.includes('challenge_required')) {
    return 'Instagram required authentication/checkpoint to access this Reel.'
  }
  const errLine = message.split('\n').find(l => l.includes('ERROR:'))
  if (errLine) return errLine.replace(/^ERROR:\s*/, '').trim()
  return message.length > 180 ? message.slice(0, 180) + '…' : message
}

export default function OverviewPage() {
  const queryClient = useQueryClient()

  const { data: metrics } = useQuery({
    queryKey: ['dashboard-metrics'],
    queryFn: () => apiClient.getMetrics(),
    refetchInterval: 30000,
  })

  const { data: reelsData } = useQuery({
    queryKey: ['reels', 0],
    queryFn: () => apiClient.getReels(0, 5),
  })

  const { data: failedJobsData } = useQuery({
    queryKey: ['jobs', 'FAILED'],
    queryFn: () => apiClient.getJobs(0, 50, 'FAILED'),
    refetchInterval: 30000,
  })

  const { data: health } = useQuery({
    queryKey: ['health'],
    queryFn: () => apiClient.health(),
  })

  const retryMutation = useMutation({
    mutationFn: (jobId: string) => apiClient.retryJob(jobId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['jobs'] })
      queryClient.invalidateQueries({ queryKey: ['reels'] })
      queryClient.invalidateQueries({ queryKey: ['dashboard-metrics'] })
    },
  })

  const failedJobByReelId = new Map<string, any>()
  for (const job of failedJobsData?.content ?? []) {
    if (job.reelId && !failedJobByReelId.has(job.reelId)) {
      failedJobByReelId.set(job.reelId, job)
    }
  }

  return (
    <div>
      <h2 className="text-2xl font-bold text-gray-900 mb-6">Overview</h2>

      <div className="grid grid-cols-1 md:grid-cols-4 gap-4 mb-8">
        <div className="bg-white rounded-xl border border-gray-200 p-5">
          <p className="text-sm text-gray-500">Canonical Reels</p>
          <p className="text-3xl font-bold text-gray-900 mt-1">{metrics?.totalReels ?? '—'}</p>
        </div>
        <div className="bg-white rounded-xl border border-gray-200 p-5">
          <p className="text-sm text-gray-500">Resources Found</p>
          <p className="text-3xl font-bold text-gray-900 mt-1">{metrics?.totalResources ?? '—'}</p>
          <p className="text-xs text-green-600 mt-1">{metrics?.availableResources ?? 0} available</p>
        </div>
        <div className="bg-white rounded-xl border border-gray-200 p-5">
          <p className="text-sm text-gray-500">Total Requests</p>
          <p className="text-3xl font-bold text-gray-900 mt-1">{metrics?.totalRequests ?? '—'}</p>
        </div>
        <div className="bg-white rounded-xl border border-gray-200 p-5">
          <p className="text-sm text-gray-500">System</p>
          <p className="text-xl font-bold text-green-600 mt-1">
            {health?.status === 'UP' ? '✓ Healthy' : '⚠ Unknown'}
          </p>
        </div>
      </div>

      <div className="grid grid-cols-1 md:grid-cols-3 gap-4 mb-8">
        <Link to="/jobs" className="bg-white rounded-xl border border-gray-200 p-5 hover:border-yellow-300 transition">
          <p className="text-sm text-gray-500">Pending Jobs</p>
          <p className="text-2xl font-bold text-yellow-600 mt-1">{metrics?.pendingJobs ?? 0}</p>
        </Link>
        <Link to="/jobs" className="bg-white rounded-xl border border-gray-200 p-5 hover:border-red-300 transition">
          <p className="text-sm text-gray-500">Failed Jobs</p>
          <p className="text-2xl font-bold text-red-600 mt-1">{metrics?.failedJobs ?? 0}</p>
          {(metrics?.failedJobs ?? 0) > 0 && (
            <p className="text-xs text-red-600 mt-1">Click to view errors &amp; retry →</p>
          )}
        </Link>
        <Link to="/manual-actions" className="bg-white rounded-xl border border-gray-200 p-5 hover:border-orange-300 transition">
          <p className="text-sm text-gray-500">Pending Actions</p>
          <p className="text-2xl font-bold text-orange-600 mt-1">{metrics?.pendingActions ?? 0}</p>
        </Link>
      </div>

      <div className="bg-white rounded-xl border border-gray-200 p-6">
        <h3 className="text-lg font-semibold text-gray-900 mb-4">Recent Reels</h3>
        {reelsData?.content?.length ? (
          <div className="space-y-3">
            {reelsData.content.map((reel) => {
              const failedJob = failedJobByReelId.get(reel.id)
              const isFailed = reel.processingStatus === 'FAILED' || reel.processingStatus === 'MEDIA_UNAVAILABLE'
              return (
                <div key={reel.id} className="py-2.5 border-b border-gray-100 last:border-0 space-y-2">
                  <div className="flex items-center justify-between gap-3">
                    <div className="min-w-0">
                      <Link
                        to={`/reels/${reel.id}`}
                        className="font-medium text-gray-900 hover:text-indigo-600 transition block truncate"
                      >
                        {reel.title || 'Untitled Reel'}
                      </Link>
                      <p className="text-sm text-gray-500">{reel.creatorUsername || 'Unknown'}</p>
                    </div>
                    <div className="flex items-center gap-2 shrink-0">
                      {isFailed && failedJob && (
                        <button
                          onClick={() => retryMutation.mutate(failedJob.id)}
                          disabled={retryMutation.isPending}
                          className="px-2.5 py-1 text-xs font-medium bg-indigo-600 text-white rounded-lg hover:bg-indigo-700 disabled:opacity-50"
                        >
                          Retry
                        </button>
                      )}
                      <span className={`px-2 py-1 text-xs rounded-full font-medium ${
                        reel.processingStatus === 'COMPLETED' ? 'bg-green-100 text-green-700' :
                        isFailed ? 'bg-red-100 text-red-700' :
                        'bg-yellow-100 text-yellow-700'
                      }`}>
                        {reel.processingStatus}
                      </span>
                    </div>
                  </div>
                  {isFailed && (
                    <div className="rounded-lg bg-red-50 border border-red-200 px-3 py-2 text-xs text-red-800 flex flex-wrap items-center justify-between gap-2">
                      <span>
                        <span className="font-semibold">Reason:</span>{' '}
                        {summarizeJobError(failedJob?.lastErrorMessage, failedJob?.lastErrorCode)}
                      </span>
                      <Link to="/jobs" className="text-red-700 font-semibold underline hover:text-red-900 shrink-0">
                        View details
                      </Link>
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        ) : (
          <p className="text-gray-500">No reels yet. Send a Reel to your connected Instagram account or use a submission link.</p>
        )}
      </div>
    </div>
  )
}
