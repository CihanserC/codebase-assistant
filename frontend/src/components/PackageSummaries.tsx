import { useCallback, useEffect, useState } from 'react'
import { summaries, type PackageSummary, type RepoSource, type SummaryView } from '../api'
import { timeAgo } from '../format'
import { ChatIcon, RefreshIcon } from './icons'

/** The part of a package's name below its parent: "owner" under "org.shop" for "org.shop.owner" */
function shortName(pkg: PackageSummary) {
  if (!pkg.name) return '(root)'
  if (pkg.parent === null || pkg.parent === '') return pkg.name
  return pkg.name.slice(pkg.parent.length + 1)
}

/** How deep a package sits under the summarized ones above it */
function depthOf(pkg: PackageSummary, byName: Map<string, PackageSummary>) {
  let depth = 0
  let parent = pkg.parent
  while (parent !== null && byName.has(parent) && depth < 8) {
    depth++
    parent = byName.get(parent)!.parent
  }
  return depth
}

/**
 * What each package is for, in the chat model's words: written from the package's types, its methods, the packages
 * it uses and those that use it, from the deepest packages up, so a package's summary builds on its subpackages'.
 * Summaries are kept; writing them again only asks the model about the packages that changed.
 */
export function PackageSummaries({ source, onAsk }: { source: RepoSource; onAsk: (q: string) => void }) {
  const [view, setView] = useState<SummaryView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const key = `${source.id}|${source.graphBuiltAt}`

  const load = useCallback(
    () =>
      summaries
        .get(source.id)
        .then((v) => {
          setView(v)
          setError(null)
        })
        .catch((e: Error) => setError(e.message)),
    [source.id],
  )

  useEffect(() => {
    load()
    // key: a rebuilt graph can make summaries stale
  }, [load, key])

  const running = view?.progress.running ?? false
  // While the model writes, the list fills in as it goes
  useEffect(() => {
    if (!running) return
    const timer = setInterval(load, 2000)
    return () => clearInterval(timer)
  }, [running, load])

  if (!view || view.packages.length === 0) return error ? <p className="error">{error}</p> : null

  const byName = new Map(view.packages.map((p) => [p.name, p]))
  const missing = view.packages.filter((p) => p.summary === null).length
  const stale = view.packages.filter((p) => p.stale).length + (view.repository?.stale ? 1 : 0)
  const complete = missing === 0 && stale === 0 && view.repository !== null
  const model = view.model.replace(/^[a-z]+:/, '')
  const { progress } = view

  async function start() {
    setError(null)
    try {
      setView(await summaries.start(source.id))
    } catch (e) {
      setError((e as Error).message)
    }
  }

  return (
    <section className="overview-section">
      <div className="section-head">
        <h3>Packages</h3>
        <button className={`ghost-button${complete ? '' : ' primary'}`} disabled={running} onClick={start}>
          <RefreshIcon />
          {running
            ? `Writing ${Math.min(progress.done + 1, progress.total)} of ${progress.total}…`
            : view.repository === null && missing === view.packages.length
              ? 'Summarize the packages'
              : complete
                ? 'Summarize again'
                : `Update ${missing + stale} summar${missing + stale === 1 ? 'y' : 'ies'}`}
        </button>
      </div>
      <p className="muted-note">
        Written by {model || 'the chat model'} from each package's types, methods and relations, the deepest packages
        first, so each one builds on what its subpackages do. A package is only summarized again when it changes
        {view.packages.length >= 40 ? '; the 40 largest packages are summarized' : ''}.
      </p>
      {running && (
        <div className="progress-bar" role="progressbar" aria-valuemin={0} aria-valuemax={progress.total} aria-valuenow={progress.done}>
          <span style={{ width: `${progress.total ? (progress.done / progress.total) * 100 : 0}%` }} />
        </div>
      )}
      {progress.error && <p className="error">The model stopped: {progress.error}</p>}
      {error && <p className="error">{error}</p>}

      {view.repository?.summary && (
        <blockquote className={`repo-summary${view.repository.stale ? ' stale' : ''}`}>
          <span className="section-label">The repository</span>
          <p>{view.repository.summary}</p>
        </blockquote>
      )}

      <ul className="package-tree">
        {view.packages.map((pkg) => (
          <li key={pkg.name} style={{ paddingLeft: `${depthOf(pkg, byName) * 20}px` }} className={pkg.stale ? 'stale' : ''}>
            <div className="package-head">
              <span className="mono package-name" title={pkg.name || '(root)'}>
                {shortName(pkg)}
              </span>
              <span className="muted-note">
                {pkg.types} type{pkg.types === 1 ? '' : 's'}
              </span>
              {pkg.stale && <span className="match-badge" title="The package changed since this was written">changed</span>}
              <button
                className="icon-button"
                title={`Ask about ${pkg.name || 'the root package'}`}
                aria-label={`Ask about ${pkg.name || 'the root package'}`}
                onClick={() => onAsk(`What is the package ${pkg.name || '(root)'} responsible for, and how is it used?`)}
              >
                <ChatIcon />
              </button>
            </div>
            {pkg.summary ? (
              <p className="package-summary">{pkg.summary}</p>
            ) : (
              <p className="muted-note">{running ? 'Waiting for the model…' : 'Not summarized yet.'}</p>
            )}
          </li>
        ))}
      </ul>
      {view.repository?.createdAt && (
        <span className="muted-note">Last written {timeAgo(view.repository.createdAt)}</span>
      )}
    </section>
  )
}
