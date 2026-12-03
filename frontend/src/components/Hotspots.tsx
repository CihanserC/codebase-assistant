import { useEffect, useState } from 'react'
import { hotspots, type HotspotView, type RepoSource } from '../api'
import { timeAgo } from '../format'
import { FileRef } from './FileRef'
import { ChatIcon, FlameIcon } from './icons'

const PERIODS = [
  { months: 0, label: 'Whole history' },
  { months: 12, label: 'Last 12 months' },
  { months: 3, label: 'Last 3 months' },
]

const date = (iso: string | null) => (iso ? new Date(iso).toLocaleDateString('en', { year: 'numeric', month: 'short', day: 'numeric' }) : '')

/**
 * Hotspots: files that are both complex and often changed, read from the Git history. Complex code nobody touches
 * costs little, and simple code that changes often is cheap to change; where both meet is where a refactoring pays off
 * first. The history is read when asked for, since a Git URL has to be cloned with all of it.
 */
export function Hotspots({ source, onAsk }: { source: RepoSource; onAsk: (q: string) => void }) {
  const [view, setView] = useState<{ id: number; value: HotspotView } | null>(null)
  const [months, setMonths] = useState(0)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    hotspots
      .get(source.id)
      .then((value) => {
        if (cancelled) return
        setView({ id: source.id, value })
        if (value.report) setMonths(value.report.months)
      })
      .catch((e: Error) => !cancelled && setError(e.message))
    return () => {
      cancelled = true
    }
  }, [source.id])

  const current = view?.id === source.id ? view.value : null
  const report = current?.report ?? null

  async function analyze() {
    setBusy(true)
    setError(null)
    try {
      setView({ id: source.id, value: await hotspots.analyze(source.id, months) })
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const shown = report?.hotspots.filter((h) => h.score > 0 || h.commits > 1).slice(0, 15) ?? []

  return (
    <section className="overview-section">
      <div className="section-head">
        <h3>Hotspots</h3>
        <div className="section-actions">
          <select value={months} onChange={(event) => setMonths(Number(event.target.value))} aria-label="Period">
            {PERIODS.map((p) => (
              <option key={p.months} value={p.months}>
                {p.label}
              </option>
            ))}
          </select>
          <button className={`ghost-button${report ? '' : ' primary'}`} disabled={busy} onClick={analyze}>
            <FlameIcon /> {busy ? 'Reading the history…' : report ? 'Read again' : 'Read the history'}
          </button>
        </div>
      </div>
      <p className="muted-note">
        Files that change often and are complex: complexity counts the decision points (if, loops, case, catch, &&, ||)
        outside comments and strings. Where both are high, bugs and slow changes collect, so that is where a refactoring
        pays off first.
        {!report && ' Reading the history of a Git URL clones it with all its commits once, then only fetches.'}
      </p>
      {error && <p className="error">{error}</p>}
      {report && (
        <>
          <p className="hotspot-summary">
            <strong>{report.commits}</strong> commit{report.commits === 1 ? '' : 's'} by <strong>{report.authors}</strong>{' '}
            author{report.authors === 1 ? '' : 's'} on <span className="mono">{report.branch}</span>
            {report.from && ` from ${date(report.from)} to ${date(report.to)}`}, touching{' '}
            <strong>{report.filesChanged}</strong> of today's files.
            {report.truncated && ' The oldest commits were left out (commit limit).'}
            {current?.builtAt && <span className="muted-note"> Read {timeAgo(current.builtAt)}.</span>}
          </p>
          {shown.length === 0 ? (
            <p className="muted-note">No code changed more than once in this period.</p>
          ) : (
            <ol className="hotspot-list">
              {shown.map((h, index) => (
                <li key={h.path}>
                  <span className="hotspot-rank">{index + 1}</span>
                  <div className="hotspot-main">
                    <div className="hotspot-file">
                      <FileRef source={source} path={h.path} sha={report.headSha} />
                      {h.test && <span className="match-badge">test</span>}
                    </div>
                    <div className="hotspot-bar" aria-hidden="true">
                      <span style={{ width: `${Math.max(2, h.score * 100)}%` }} />
                    </div>
                    <div className="hotspot-facts">
                      <span>
                        <strong>{h.commits}</strong> commits
                      </span>
                      <span>
                        complexity <strong>{h.complexity}</strong>
                      </span>
                      <span>{h.lines} lines</span>
                      <span>
                        {h.authors} author{h.authors === 1 ? '' : 's'}
                      </span>
                      {h.lastChange && <span>changed {timeAgo(h.lastChange)}</span>}
                    </div>
                    {h.worstMethod && h.worstMethod.complexity > 1 && (
                      <div className="hotspot-method">
                        Most complex: <span className="mono">{h.worstMethod.name}</span>{' '}
                        <span className="muted-note">({h.worstMethod.complexity})</span>
                      </div>
                    )}
                  </div>
                  <button
                    className="icon-button"
                    title="Ask how to simplify it"
                    aria-label={`Ask how to simplify ${h.path}`}
                    onClick={() =>
                      onAsk(`${h.path} changes often and is complex. What does it do, and how could it be split up or simplified?`)
                    }
                  >
                    <ChatIcon />
                  </button>
                </li>
              ))}
            </ol>
          )}
        </>
      )}
    </section>
  )
}
