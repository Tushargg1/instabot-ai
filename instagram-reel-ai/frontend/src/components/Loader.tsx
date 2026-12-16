export function InlineSpinner({ className = 'w-4 h-4' }: { className?: string }) {
  return (
    <svg
      className={`animate-spin ${className}`}
      viewBox="0 0 24 24"
      fill="none"
      aria-hidden="true"
    >
      <circle
        className="opacity-25"
        cx="12"
        cy="12"
        r="10"
        stroke="currentColor"
        strokeWidth="3"
      />
      <path
        className="opacity-90"
        fill="currentColor"
        d="M4 12a8 8 0 018-8v3a5 5 0 00-5 5H4z"
      />
    </svg>
  )
}

export function Loader({
  label = 'Syncing data...',
  sublabel,
  compact = false,
}: {
  label?: string
  sublabel?: string
  compact?: boolean
}) {
  return (
    <div
      className={`flex flex-col items-center justify-center ${compact ? 'py-8' : 'py-16'} px-4 select-none`}
      role="status"
      aria-live="polite"
    >
      <div className="relative flex items-center justify-center w-14 h-14 mb-4">
        <div className="absolute inset-0 rounded-full bg-gradient-to-tr from-amber-500 via-pink-600 to-purple-600 opacity-20 blur-md animate-pulse" />
        <div className="absolute inset-0 rounded-full border-[3px] border-slate-200" />
        <div className="absolute inset-0 rounded-full border-[3px] border-transparent border-t-pink-600 border-r-purple-600 animate-spin" />
        <div
          className="w-7 h-7 rounded-full border-[2.5px] border-transparent border-b-amber-500 border-l-indigo-500 animate-spin"
          style={{ animationDirection: 'reverse', animationDuration: '0.9s' }}
        />
        <span className="absolute w-2 h-2 rounded-full bg-gradient-to-r from-pink-600 to-purple-600 animate-ping" />
      </div>

      <p className="text-sm font-semibold text-gray-800 tracking-tight">{label}</p>
      {sublabel && <p className="text-xs text-gray-500 mt-1">{sublabel}</p>}

      <div className="flex items-center gap-1.5 mt-3">
        <span className="w-1.5 h-1.5 rounded-full bg-pink-500 animate-bounce" style={{ animationDelay: '0ms' }} />
        <span className="w-1.5 h-1.5 rounded-full bg-purple-500 animate-bounce" style={{ animationDelay: '150ms' }} />
        <span className="w-1.5 h-1.5 rounded-full bg-indigo-500 animate-bounce" style={{ animationDelay: '300ms' }} />
      </div>
    </div>
  )
}

export function CardSkeletonGrid({ count = 4 }: { count?: number }) {
  return (
    <div className="grid grid-cols-1 md:grid-cols-2 gap-4 animate-pulse">
      {Array.from({ length: count }).map((_, i) => (
        <div key={i} className="bg-white rounded-2xl border border-gray-200 p-5 space-y-3">
          <div className="flex items-center gap-2">
            <div className="h-5 w-20 bg-gray-200 rounded-full" />
            <div className="h-4 w-24 bg-gray-100 rounded" />
          </div>
          <div className="h-5 w-3/4 bg-gray-200 rounded-lg" />
          <div className="space-y-2 pt-1">
            <div className="h-3.5 w-full bg-gray-100 rounded" />
            <div className="h-3.5 w-5/6 bg-gray-100 rounded" />
          </div>
          <div className="pt-3 border-t border-gray-100 flex justify-between">
            <div className="h-7 w-24 bg-gray-200 rounded-lg" />
            <div className="h-7 w-24 bg-gray-100 rounded-lg" />
          </div>
        </div>
      ))}
    </div>
  )
}
