import { useState } from 'react'
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../api/client'
import { Loader } from '../components/Loader'

function summarizeError(message?: string | null, code?: string | null): string {
  if (!message) return code || '—'
  const lower = message.toLowerCase()
  if (lower.includes('empty media response') || lower.includes('not granting access')) {
    return 'Instagram denied access (private, deleted, or login-required Reel).'
  }
  if (lower.includes('429') || lower.includes('too many requests')) {
    return 'Instagram rate-limited the request (HTTP 429).'
  }
  if (lower.includes('timed out')) {
    return 'Download or processing timed out.'
  }
  const errLine = message.split('\n').find(l => l.includes('ERROR:'))
  if (errLine) return errLine.replace(/^ERROR:\s*/, '').trim()
  return message
}

export default function JobsPage() {
  const [page] = useState(0)
  const [expandedJobId, setExpandedJobId] = useState<string | null>(null)
  const queryClient = useQueryClient()

  const { data, isLoading } = useQuery({
    queryKey: ['jobs', page],
    queryFn: () => apiClient.getJobs(page, 20),
  })

  const retryMutation = useMutation({
    mutationFn: (id: string) => apiClient.retryJob(id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['jobs'] })
      queryClient.invalidateQueries({ queryKey: ['dashboard-metrics'] })
      queryClient.invalidateQueries({ queryKey: ['reels'] })
    },
  })

  return (
    <div>
      <h2 className="text-2xl font-bold text-gray-900 mb-6">Processing Jobs</h2>

      {isLoading ? (
        <Loader label="Fetching processing jobs..." />
      ) : data?.content?.length ? (
        <div className="bg-white rounded-xl border border-gray-200 overflow-x-auto">
          <table className="w-full">
            <thead className="bg-gray-50 border-b border-gray-200">
              <tr>
                <th className="px-4 py-3 text-left text-sm font-medium text-gray-500">Job ID</th>
                <th className="px-4 py-3 text-left text-sm font-medium text-gray-500">Status</th>
                <th className="px-4 py-3 text-left text-sm font-medium text-gray-500">Stage</th>
                <th className="px-4 py-3 text-left text-sm font-medium text-gray-500">Attempts</th>
                <th className="px-4 py-3 text-left text-sm font-medium text-gray-500">Failure Reason</th>
                <th className="px-4 py-3 text-left text-sm font-medium text-gray-500">Created</th>
                <th className="px-4 py-3 text-left text-sm font-medium text-gray-500">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-100">
              {data.content.map((job: any) => {
                const isExpanded = expandedJobId === job.id
                const hasError = Boolean(job.lastErrorMessage || job.lastErrorCode)
                return (
                  <tr key={job.id} className="hover:bg-gray-50 align-top">
                    <td className="px-4 py-3 text-sm font-mono text-gray-600 whitespace-nowrap">
                      {job.id.substring(0, 8)}...
                    </td>
                    <td className="px-4 py-3 whitespace-nowrap">
                      <span className={`px-2 py-1 text-xs rounded-full font-medium ${
                        job.status === 'COMPLETED' ? 'bg-green-100 text-green-700' :
                        job.status === 'FAILED' || job.status === 'MEDIA_UNAVAILABLE' ? 'bg-red-100 text-red-700' :
                        job.status === 'QUEUED' ? 'bg-blue-100 text-blue-700' :
                        'bg-yellow-100 text-yellow-700'
                      }`}>
                        {job.status}
                      </span>
                    </td>
                    <td className="px-4 py-3 text-sm text-gray-600 whitespace-nowrap">{job.stage || '—'}</td>
                    <td className="px-4 py-3 text-sm text-gray-600 whitespace-nowrap">{job.attempts}/{job.maxAttempts}</td>
                    <td className="px-4 py-3 text-sm text-red-700 max-w-md">
                      {hasError ? (
                        <div className="space-y-1">
                          <p className="font-medium leading-snug">
                            {summarizeError(job.lastErrorMessage, job.lastErrorCode)}
                          </p>
                          {job.lastErrorMessage && job.lastErrorMessage.length > 80 && (
                            <button
                              type="button"
                              onClick={() => setExpandedJobId(isExpanded ? null : job.id)}
                              className="text-xs text-indigo-600 hover:underline font-medium"
                            >
                              {isExpanded ? 'Hide full log' : 'Show full log'}
                            </button>
                          )}
                          {isExpanded && job.lastErrorMessage && (
                            <pre className="mt-1 p-2 rounded-lg bg-red-50 border border-red-200 text-[11px] text-red-900 whitespace-pre-wrap break-words max-h-48 overflow-y-auto">
                              {job.lastErrorMessage}
                            </pre>
                          )}
                        </div>
                      ) : (
                        <span className="text-gray-400">—</span>
                      )}
                    </td>
                    <td className="px-4 py-3 text-sm text-gray-500 whitespace-nowrap">
                      {new Date(job.createdAt).toLocaleString()}
                    </td>
                    <td className="px-4 py-3 whitespace-nowrap">
                      {(job.status === 'FAILED' || job.status === 'MEDIA_UNAVAILABLE' ||
                        job.status === 'REPLY_FAILED') && (
                        <button
                          onClick={() => retryMutation.mutate(job.id)}
                          disabled={retryMutation.isPending}
                          className="px-3 py-1 text-xs bg-blue-600 text-white rounded hover:bg-blue-700 disabled:opacity-50"
                        >
                          Retry
                        </button>
                      )}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      ) : (
        <div className="text-center py-12 text-gray-500">No processing jobs yet.</div>
      )}
    </div>
  )
}
