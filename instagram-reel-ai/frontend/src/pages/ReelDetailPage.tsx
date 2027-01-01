import { useMemo, useState } from 'react'
import { useParams, Link } from 'react-router-dom'
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import {
  ArrowLeft,
  ExternalLink,
  Copy,
  Check,
  Film,
  Languages,
  Mic,
  FileText,
  Sparkles,
  AlertTriangle,
  Clock,
  CheckCircle2,
  Loader2,
} from 'lucide-react'
import { apiClient } from '../api/client'
import { Loader } from '../components/Loader'

const STAT_PATTERNS = [
  /(?:\$|₹)\s?\d+(?:[.,]\d+)?(?:\s?(?:\/mo|\/month|per month|\/yr|k|L|lakh|cr))?/gi,
  /\b\d+\s?(?:L|lakh|Lakhs|cr|crore)\s*(?:deal|salary|package|LPA)?\b/gi,
  /\b\d{1,2}(?::\d{2})?\s?(?:am|pm)\s*[-–to]+\s*\d{1,2}(?::\d{2})?\s?(?:am|pm)\b/gi,
  /\b(?:100%\s*free|free\s*tier|free\s*plan|free\s*trial|free\s*to\s*use)\b/gi,
  /\b(?:apply|register|closes?|deadline|last\s*date|expires?)\s*(?:by|before|on|:)?\s*[A-Za-z0-9, ]{3,20}\b/gi,
  /\b\d+(?:\.\d+)?%\b/g,
  /\b\d+[-\s]?(?:second|sec|minute|min|hour|hr|day)s?\b/gi,
]

function extractStatChips(texts: (string | null | undefined)[]): string[] {
  const joined = texts.filter(Boolean).join(' • ')
  if (!joined) return []
  const seen = new Set<string>()
  const chips: string[] = []
  for (const pattern of STAT_PATTERNS) {
    pattern.lastIndex = 0
    let match: RegExpExecArray | null
    while ((match = pattern.exec(joined)) !== null) {
      const val = match[0].trim().replace(/\s+/g, ' ')
      const key = val.toLowerCase()
      if (val.length >= 3 && val.length <= 36 && !seen.has(key)) {
        seen.add(key)
        chips.push(val)
      }
      if (chips.length >= 8) return chips
    }
  }
  return chips
}

function TextWithLinks({ text }: { text: string }) {
  const urlRegex = /(https?:\/\/[^\s)]+)/g
  const parts = text.split(urlRegex)
  return (
    <>
      {parts.map((part, i) =>
        urlRegex.test(part) ? (
          <a
            key={i}
            href={part}
            target="_blank"
            rel="noopener noreferrer"
            className="text-indigo-800 font-semibold underline decoration-indigo-400 hover:text-indigo-950 break-all"
          >
            {part}
          </a>
        ) : (
          <span key={i}>{part}</span>
        )
      )}
    </>
  )
}

export default function ReelDetailPage() {
  const { id } = useParams<{ id: string }>()
  const queryClient = useQueryClient()
  const [langMode, setLangMode] = useState<'original' | 'english'>('original')
  const [thumbFailed, setThumbFailed] = useState(false)
  const [copiedKey, setCopiedKey] = useState<string | null>(null)
  const [translateError, setTranslateError] = useState<string | null>(null)

  const { data: reel, isLoading } = useQuery({
    queryKey: ['reel', id],
    queryFn: () => apiClient.getReel(id!),
    enabled: !!id,
  })

  const translateMutation = useMutation({
    mutationFn: () => apiClient.translateReelToEnglish(id!),
    onSuccess: (data) => {
      setTranslateError(null)
      queryClient.setQueryData(['reel', id], (old: any) =>
        old
          ? {
              ...old,
              titleEn: data.titleEn,
              summaryEn: data.summaryEn,
              keyPointsEn: data.keyPointsEn,
              actionItemsEn: data.actionItemsEn,
              toolsEn: data.toolsEn,
            }
          : old
      )
      setLangMode('english')
    },
    onError: (err: Error) => {
      setTranslateError(err.message || 'Could not translate this Reel right now.')
    },
  })

  const copyText = (key: string, text: string) => {
    navigator.clipboard.writeText(text)
    setCopiedKey(key)
    setTimeout(() => setCopiedKey(null), 2000)
  }

  const useEnglish = langMode === 'english' && !!(reel?.summaryEn || reel?.titleEn)
  const displayTitle = useEnglish ? (reel?.titleEn || reel?.title) : reel?.title
  const displaySummary = useEnglish ? (reel?.summaryEn || reel?.summaryText) : reel?.summaryText
  const displayKeyPoints = useEnglish && reel?.keyPointsEn?.length ? reel.keyPointsEn : (reel?.keyPoints || [])
  const displayActionItems = useEnglish && reel?.actionItemsEn?.length ? reel.actionItemsEn : (reel?.actionItems || [])
  const displayTools = useEnglish && reel?.toolsEn?.length ? reel.toolsEn : (reel?.toolsOrProducts || [])

  const statChips = useMemo(
    () => extractStatChips([displaySummary, ...displayKeyPoints, ...displayActionItems]),
    [displaySummary, displayKeyPoints, displayActionItems]
  )

  if (isLoading) return <Loader label="Loading Reel breakdown..." />
  if (!reel) return <div className="text-center py-12 text-slate-700 font-medium">Reel not found</div>

  const handleSelectEnglish = () => {
    if (reel.summaryEn || reel.titleEn) {
      setLangMode('english')
      return
    }
    translateMutation.mutate()
  }

  const handleCopyMarkdown = () => {
    const md = `# ${displayTitle || 'Untitled Reel'}
${reel.creatorUsername ? `Creator: @${reel.creatorUsername}\n` : ''}${reel.sourceUrl ? `Source: ${reel.sourceUrl}\n` : ''}
## Summary
${displaySummary || ''}

${displayKeyPoints.length ? `## Key Points\n${displayKeyPoints.map(p => `- ${p}`).join('\n')}\n` : ''}
${displayActionItems.length ? `## Action Items\n${displayActionItems.map(a => `- [ ] ${a}`).join('\n')}\n` : ''}
${displayTools.length ? `## Tools\n${displayTools.map(t => `- ${t}`).join('\n')}\n` : ''}`
    copyText('full-md', md)
  }

  const sourceBadge =
    reel.extractionSource === 'AUDIO_TRANSCRIPT'
      ? { label: 'Source: Audio Transcript', icon: Mic, cls: 'bg-emerald-100 text-emerald-900 border-emerald-300' }
      : reel.extractionSource === 'CAPTION_FALLBACK'
      ? { label: 'Source: Caption Fallback', icon: FileText, cls: 'bg-amber-100 text-amber-900 border-amber-300' }
      : { label: 'Source: Metadata Only', icon: Film, cls: 'bg-slate-200 text-slate-900 border-slate-300' }
  const SourceIcon = sourceBadge.icon

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between gap-3 flex-wrap">
        <Link to="/reels" className="inline-flex items-center gap-2 text-indigo-800 hover:text-indigo-950 font-semibold text-sm">
          <ArrowLeft size={16} /> Back to Reels
        </Link>

        <div className="flex items-center gap-2 flex-wrap">
          {/* Original | English Switcher */}
          <div className="inline-flex items-center bg-slate-200 p-1 rounded-xl border border-slate-300">
            <button
              onClick={() => setLangMode('original')}
              className={`px-3 py-1 rounded-lg text-xs font-bold transition ${
                langMode === 'original' ? 'bg-white text-slate-900 shadow-sm' : 'text-slate-700 hover:text-slate-900'
              }`}
            >
              Original
            </button>
            <button
              onClick={handleSelectEnglish}
              disabled={translateMutation.isPending}
              className={`inline-flex items-center gap-1 px-3 py-1 rounded-lg text-xs font-bold transition ${
                langMode === 'english' ? 'bg-indigo-700 text-white shadow-sm' : 'text-slate-700 hover:text-slate-900'
              }`}
            >
              {translateMutation.isPending ? <Loader2 size={12} className="animate-spin" /> : <Languages size={12} />}
              English
            </button>
          </div>

          <button
            onClick={handleCopyMarkdown}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 bg-white hover:bg-slate-100 text-slate-900 border border-slate-300 rounded-xl text-xs font-semibold shadow-sm transition"
          >
            {copiedKey === 'full-md' ? <Check size={14} className="text-emerald-700" /> : <Copy size={14} />}
            {copiedKey === 'full-md' ? 'Copied Markdown!' : 'Copy for Notion'}
          </button>
        </div>
      </div>

      {translateError && (
        <div className="p-3 rounded-xl bg-red-50 border border-red-300 text-xs font-semibold text-red-900">
          {translateError}
        </div>
      )}

      {/* Hero Header Card with Thumbnail Preview */}
      <div className="bg-white rounded-2xl border border-slate-300 p-6 shadow-sm">
        <div className="flex flex-col md:flex-row gap-6">
          {/* Thumbnail */}
          <div className="w-full md:w-44 shrink-0">
            <a
              href={reel.sourceUrl || '#'}
              target="_blank"
              rel="noopener noreferrer"
              className="block relative aspect-[9/16] max-h-64 md:max-h-72 mx-auto rounded-xl overflow-hidden bg-slate-950 border border-slate-300 shadow-sm group"
            >
              {thumbFailed ? (
                <div className="w-full h-full flex flex-col items-center justify-center text-slate-300 p-3 text-center">
                  <Film size={32} className="text-indigo-400 mb-2" />
                  <span className="text-[11px] font-medium">Preview unavailable</span>
                </div>
              ) : (
                <img
                  src={`/api/public/thumbnails/${reel.id}?v=2`}
                  alt={displayTitle || 'Reel thumbnail'}
                  onError={() => setThumbFailed(true)}
                  className="w-full h-full object-cover group-hover:scale-105 transition duration-200"
                />
              )}
              {reel.sourceUrl && (
                <span className="absolute bottom-2 right-2 px-2 py-1 rounded-md bg-black/75 text-white text-[10px] font-semibold inline-flex items-center gap-1">
                  <ExternalLink size={10} /> Open
                </span>
              )}
            </a>
          </div>

          {/* Metadata & Key Stat Chips */}
          <div className="flex-1 min-w-0 space-y-4">
            <div className="flex items-start justify-between gap-3 flex-wrap">
              <div className="space-y-1">
                <div className="flex items-center gap-2 flex-wrap">
                  <span className={`px-2.5 py-0.5 text-xs rounded-full font-bold border ${
                    reel.processingStatus === 'COMPLETED' ? 'bg-emerald-100 text-emerald-900 border-emerald-300' :
                    reel.processingStatus === 'FAILED' ? 'bg-red-100 text-red-900 border-red-300' :
                    'bg-amber-100 text-amber-900 border-amber-300'
                  }`}>
                    {reel.processingStatus}
                  </span>
                  <span className={`inline-flex items-center gap-1 px-2.5 py-0.5 text-xs rounded-full font-bold border ${sourceBadge.cls}`}>
                    <SourceIcon size={12} /> {sourceBadge.label}
                  </span>
                  {reel.durationSeconds != null && (
                    <span className="inline-flex items-center gap-1 px-2.5 py-0.5 text-xs rounded-full font-semibold bg-slate-100 text-slate-800 border border-slate-300">
                      <Clock size={12} /> {Math.round(reel.durationSeconds)}s
                    </span>
                  )}
                  {reel.confidence != null && (
                    <span className="inline-flex items-center gap-1 px-2.5 py-0.5 text-xs rounded-full font-semibold bg-indigo-100 text-indigo-900 border border-indigo-300">
                      <Sparkles size={12} /> {(reel.confidence * 100).toFixed(0)}% Confidence
                    </span>
                  )}
                </div>

                <h2 className="text-2xl font-bold text-slate-900 leading-tight pt-1">
                  {displayTitle || 'Untitled Reel'}
                </h2>
                {reel.creatorUsername && (
                  <p className="text-sm font-medium text-slate-700">by @{reel.creatorUsername}</p>
                )}
              </div>
            </div>

            {statChips.length > 0 && (
              <div className="space-y-1.5">
                <div className="text-[11px] font-bold uppercase tracking-wider text-slate-600">Key Numbers & Highlights</div>
                <div className="flex flex-wrap gap-2">
                  {statChips.map((chip, idx) => (
                    <span
                      key={idx}
                      className="px-3 py-1 rounded-lg text-xs font-bold bg-indigo-50 text-indigo-950 border border-indigo-300 shadow-sm"
                    >
                      {chip}
                    </span>
                  ))}
                </div>
              </div>
            )}

            <div className="flex items-center gap-3 flex-wrap pt-1">
              {reel.sourceUrl && (
                <a
                  href={reel.sourceUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="inline-flex items-center gap-1.5 px-3.5 py-2 bg-slate-900 hover:bg-slate-800 text-white rounded-xl text-xs font-semibold transition"
                >
                  <ExternalLink size={13} /> Open Original Reel
                </a>
              )}
              {reel.sourceUrl && (
                <button
                  onClick={() => copyText('src-url', reel.sourceUrl!)}
                  className="inline-flex items-center gap-1.5 px-3 py-2 bg-white hover:bg-slate-100 text-slate-800 border border-slate-300 rounded-xl text-xs font-semibold transition"
                >
                  {copiedKey === 'src-url' ? <Check size={13} className="text-emerald-700" /> : <Copy size={13} />}
                  {copiedKey === 'src-url' ? 'Copied URL' : 'Copy Reel URL'}
                </button>
              )}
            </div>
          </div>
        </div>
      </div>

      {/* Summary */}
      {displaySummary && (
        <div className="bg-white rounded-2xl border border-slate-300 p-6 shadow-sm">
          <div className="flex items-center justify-between mb-3">
            <h3 className="text-lg font-bold text-slate-900">Summary</h3>
            <button
              onClick={() => copyText('summary', displaySummary)}
              className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg text-xs font-semibold bg-slate-100 hover:bg-slate-200 text-slate-800 border border-slate-300"
            >
              {copiedKey === 'summary' ? <Check size={12} className="text-emerald-700" /> : <Copy size={12} />}
              {copiedKey === 'summary' ? 'Copied' : 'Copy'}
            </button>
          </div>
          <p className="text-slate-800 text-sm leading-relaxed"><TextWithLinks text={displaySummary} /></p>
        </div>
      )}

      {/* Key Points & Action Items */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
        {displayKeyPoints.length > 0 && (
          <div className="bg-white rounded-2xl border border-slate-300 p-6 shadow-sm">
            <h3 className="text-lg font-bold text-slate-900 mb-3">Key Points</h3>
            <ul className="space-y-2.5">
              {displayKeyPoints.map((point: string, i: number) => (
                <li key={i} className="text-slate-800 text-sm flex items-start justify-between gap-2 p-2.5 bg-slate-50 rounded-xl border border-slate-200">
                  <span className="flex gap-2">
                    <span className="text-indigo-700 font-bold">•</span>
                    <span><TextWithLinks text={point} /></span>
                  </span>
                  <button
                    onClick={() => copyText(`kp-${i}`, point)}
                    className="p-1 text-slate-500 hover:text-slate-900 shrink-0"
                    title="Copy point"
                  >
                    {copiedKey === `kp-${i}` ? <Check size={13} className="text-emerald-700" /> : <Copy size={13} />}
                  </button>
                </li>
              ))}
            </ul>
          </div>
        )}

        {displayActionItems.length > 0 && (
          <div className="bg-white rounded-2xl border border-slate-300 p-6 shadow-sm">
            <h3 className="text-lg font-bold text-slate-900 mb-3 flex items-center gap-2">
              <CheckCircle2 size={18} className="text-emerald-700" /> Action Items & Prompts
            </h3>
            <ul className="space-y-2.5">
              {displayActionItems.map((item: string, i: number) => (
                <li key={i} className="text-slate-800 text-sm flex items-start justify-between gap-2 p-2.5 bg-emerald-50/70 rounded-xl border border-emerald-200">
                  <span className="flex gap-2">
                    <span className="text-emerald-700 font-bold">•</span>
                    <span><TextWithLinks text={item} /></span>
                  </span>
                  <button
                    onClick={() => copyText(`act-${i}`, item)}
                    className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md bg-white border border-emerald-300 text-[11px] font-semibold text-emerald-900 hover:bg-emerald-100 shrink-0"
                    title="Copy action item / prompt"
                  >
                    {copiedKey === `act-${i}` ? <Check size={11} /> : <Copy size={11} />}
                    {copiedKey === `act-${i}` ? 'Copied' : 'Copy'}
                  </button>
                </li>
              ))}
            </ul>
          </div>
        )}
      </div>

      {/* Entities Grid */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
        {reel.topics?.length > 0 && (
          <div className="bg-white rounded-2xl border border-slate-300 p-5 shadow-sm">
            <h3 className="font-bold text-slate-900 text-sm mb-3">Topics</h3>
            <div className="flex flex-wrap gap-2">
              {reel.topics.map((t: string) => (
                <span key={t} className="px-2.5 py-1 bg-sky-100 text-sky-900 border border-sky-300 text-xs font-semibold rounded-full">{t}</span>
              ))}
            </div>
          </div>
        )}

        {displayTools.length > 0 && (
          <div className="bg-white rounded-2xl border border-slate-300 p-5 shadow-sm">
            <h3 className="font-bold text-slate-900 text-sm mb-3">Tools & Products</h3>
            <div className="flex flex-wrap gap-2">
              {displayTools.map((t: string) => (
                <span key={t} className="px-2.5 py-1 bg-indigo-100 text-indigo-900 border border-indigo-300 text-xs font-semibold rounded-full">{t}</span>
              ))}
            </div>
          </div>
        )}

        {reel.peopleOrCompanies?.length > 0 && (
          <div className="bg-white rounded-2xl border border-slate-300 p-5 shadow-sm">
            <h3 className="font-bold text-slate-900 text-sm mb-3">People & Companies</h3>
            <div className="flex flex-wrap gap-2">
              {reel.peopleOrCompanies.map((t: string) => (
                <span key={t} className="px-2.5 py-1 bg-amber-100 text-amber-900 border border-amber-300 text-xs font-semibold rounded-full">{t}</span>
              ))}
            </div>
          </div>
        )}
      </div>

      {/* Claims to Verify */}
      {reel.claimsToVerify?.length > 0 && (
        <div className="bg-amber-50 rounded-2xl border border-amber-400 p-6 shadow-sm">
          <h3 className="font-bold text-amber-950 mb-2 flex items-center gap-2">
            <AlertTriangle size={18} className="text-amber-800" /> Claims to Verify
          </h3>
          <ul className="space-y-1.5">
            {reel.claimsToVerify.map((claim: string, i: number) => (
              <li key={i} className="text-amber-950 text-sm font-medium">• {claim}</li>
            ))}
          </ul>
        </div>
      )}

      {/* Transcript */}
      {reel.transcript && (
        <div className="bg-white rounded-2xl border border-slate-300 p-6 shadow-sm">
          <div className="flex items-center justify-between mb-3 gap-2 flex-wrap">
            <h3 className="text-lg font-bold text-slate-900 flex items-center gap-2">
              <FileText size={18} className="text-slate-700" /> Transcript
              {reel.durationSeconds != null && (
                <span className="text-xs font-semibold text-slate-600">({Math.round(reel.durationSeconds)}s)</span>
              )}
            </h3>
            <button
              onClick={() => copyText('transcript', reel.transcript!)}
              className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg text-xs font-semibold bg-slate-100 hover:bg-slate-200 text-slate-800 border border-slate-300"
            >
              {copiedKey === 'transcript' ? <Check size={12} className="text-emerald-700" /> : <Copy size={12} />}
              {copiedKey === 'transcript' ? 'Copied' : 'Copy Transcript'}
            </button>
          </div>
          <p className="text-slate-800 text-sm leading-relaxed whitespace-pre-wrap bg-slate-50 p-4 rounded-xl border border-slate-200">
            {reel.transcript}
          </p>
        </div>
      )}
    </div>
  )
}
