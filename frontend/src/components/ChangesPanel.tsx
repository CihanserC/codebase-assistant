import { useEffect, useState, type FormEvent } from 'react'
import { changes, type ChangeReport, type RepoSource, type RuleViolation } from '../api'
import { timeAgo } from '../format'
import { FileRef } from './FileRef'
import { BranchIcon, ChatIcon } from './icons'

interface Props {
  source: RepoSource | undefined
  onAsk: (question: string) => void
}

type Refs = { defaultBranch: string; branches: string[] }

const CHANGE_LABEL = { added: 'new', modified: 'changed', removed: 'removed' } as const

const short = (sha: string | null) => (sha ? sha.slice(0, 8) : '')

/**
 * What a branch, tag, commit or pull request changes, compared with where it branched off: the methods it adds,
 * changes and removes, the endpoints and tests those reach, the packages that depend on them, and the architecture
 * rules it breaks or repairs. Both sides are read from the Git history, so the branch needs no indexing.
 */
export default function ChangesPanel({ source, onAsk }: Props) {
  const [refs, setRefs] = useState<{ id: number; value: Refs | null; error: string | null } | null>(null)
  const [base, setBase] = useState('')
  const [head, setHead] = useState('')
  const [busy, setBusy] = useState(false)
  const [report, setReport] = useState<{ id: number; value: ChangeReport | null; error: string | null } | null>(null)

  // By id: the source object is new on every poll of the repository list
  const sourceId = source?.id
  useEffect(() => {
    if (sourceId === undefined) return
    let cancelled = false
    changes
      .refs(sourceId)
      .then((value) => {
        if (cancelled) return
        setRefs({ id: sourceId, value, error: null })
        // Only a suggestion: what was typed while the branches were read stays
        setBase((typed) => typed || value.defaultBranch)
        setHead((typed) => typed || (value.branches.find((b) => b !== value.defaultBranch) ?? ''))
      })
      .catch((e: Error) => !cancelled && setRefs({ id: sourceId, value: null, error: e.message }))
    return () => {
      cancelled = true
    }
  }, [sourceId])

  if (!source) return <Message title="Pick a repository" text="Changes are compared within one repository." />
  const currentRefs = refs?.id === source.id ? refs : null
  const current = report?.id === source.id ? report : null

  async function compare(event: FormEvent) {
    event.preventDefault()
    if (!source || !head.trim()) return
    setBusy(true)
    try {
      const value = await changes.compare(source.id, head.trim(), base)
      setReport({ id: source.id, value, error: null })
    } catch (e) {
      setReport({ id: source.id, value: null, error: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }

  return (
    <main className="overview changes">
      <header className="overview-head">
        <div>
          <span className="section-label">Changes</span>
          <h2>{source.name}</h2>
          <span className="muted-note">What a branch or pull request changes, and what that reaches</span>
        </div>
      </header>

      <form className="compare-form" onSubmit={compare}>
        <label>
          <span className="section-label">Compare</span>
          <input
            list="branches"
            value={head}
            onChange={(event) => setHead(event.target.value)}
            placeholder="branch, tag, commit or #12"
            aria-label="Branch, tag, commit or pull request to compare"
          />
        </label>
        <label>
          <span className="section-label">With</span>
          <select value={base} onChange={(event) => setBase(event.target.value)} aria-label="Base branch">
            {(currentRefs?.value?.branches ?? []).map((b) => (
              <option key={b} value={b}>
                {b}
              </option>
            ))}
          </select>
        </label>
        <datalist id="branches">
          {(currentRefs?.value?.branches ?? []).map((b) => (
            <option key={b} value={b} />
          ))}
        </datalist>
        <button className="ghost-button primary" disabled={busy || !head.trim() || !currentRefs?.value}>
          <BranchIcon /> {busy ? 'Reading both sides…' : 'Compare'}
        </button>
      </form>
      {!currentRefs && <p className="muted-note">Reading the branches (a Git URL is cloned with its history once)…</p>}
      {currentRefs?.error && <p className="error">{currentRefs.error}</p>}
      {currentRefs?.value && currentRefs.value.branches.length < 2 && !current && (
        <p className="muted-note">
          The repository has one branch. Name a tag, a commit or a pull request (#12) of a GitHub repository to compare
          it with {currentRefs.value.defaultBranch}.
        </p>
      )}
      {current?.error && <p className="error">{current.error}</p>}
      {current?.value && <Report report={current.value} source={source} onAsk={onAsk} />}
    </main>
  )
}

function Report({ report, source, onAsk }: { report: ChangeReport; source: RepoSource; onAsk: (q: string) => void }) {
  const { analysis } = report
  const added = analysis.files.reduce((sum, f) => sum + f.added, 0)
  const removed = analysis.files.reduce((sum, f) => sum + f.removed, 0)
  const hotFiles = analysis.files.filter((f) => f.hotspot)
  const codeMethods = analysis.methods.filter((m) => !m.method.test)
  const baseSha = report.mergeBase ?? report.base.sha

  if (analysis.files.length === 0) {
    return (
      <section className="overview-section">
        <h3>No changes</h3>
        <p className="muted-note">
          {report.head.ref} adds nothing to {report.base.ref}: it has no commits since they parted.
        </p>
      </section>
    )
  }

  return (
    <>
      <section className="overview-section">
        <p className="muted-note">
          <span className="mono">{report.head.ref}</span> ({short(report.head.sha)}) since it branched off{' '}
          <span className="mono">{report.base.ref}</span> at {short(report.mergeBase)}
        </p>
        <div className="stat-row">
          <Stat value={report.commitCount} label={report.commitCount === 1 ? 'commit' : 'commits'} />
          <Stat value={analysis.files.length} label={analysis.files.length === 1 ? 'file' : 'files'} note={`+${added} −${removed}`} />
          <Stat value={codeMethods.length} label="methods" note={analysis.truncated ? 'more not followed' : undefined} />
          <Stat value={analysis.endpoints.length} label="endpoints reached" />
          <Stat value={analysis.tests.length} label="tests reached" />
        </div>
        <ul className="signals">
          {analysis.newViolations.length > 0 && (
            <li className="signal bad">
              <span className="stamp">Rules</span> Breaks {analysis.newViolations.length} architecture rule
              {analysis.newViolations.length === 1 ? '' : 's'}
            </li>
          )}
          {analysis.newCycles.length > 0 && (
            <li className="signal bad">
              <span className="stamp">Cycle</span> Closes a package cycle: {analysis.newCycles[0].join(' ⇄ ')}
            </li>
          )}
          {hotFiles.length > 0 && (
            <li className="signal warn">
              <span className="stamp">Hotspot</span> Touches {hotFiles.length} hotspot{hotFiles.length === 1 ? '' : 's'}:{' '}
              {hotFiles.map((f) => f.path.split('/').pop()).join(', ')}
            </li>
          )}
          {analysis.fixedViolations.length > 0 && (
            <li className="signal good">
              <span className="stamp">Fixed</span> Repairs {analysis.fixedViolations.length} rule violation
              {analysis.fixedViolations.length === 1 ? '' : 's'}
            </li>
          )}
          {codeMethods.length > 0 && analysis.tests.length === 0 && (
            <li className="signal warn">
              <span className="stamp">Tests</span> No test calls the changed code
            </li>
          )}
        </ul>
        {codeMethods.length > 0 && (
          <button
            className="ghost-button ask-change"
            onClick={() =>
              onAsk(
                `What do ${codeMethods
                  .slice(0, 3)
                  .map((m) => `${m.method.type}.${m.method.name}`)
                  .join(', ')} do, and what depends on them?`,
              )
            }
          >
            <ChatIcon /> Ask about the changed code
          </button>
        )}
      </section>

      {(analysis.newViolations.length > 0 || analysis.fixedViolations.length > 0) && (
        <section className="overview-section">
          <h3>Architecture rules</h3>
          <Violations title="Broken by the change" items={analysis.newViolations} source={source} sha={report.head.sha} />
          <Violations title="Repaired by the change" items={analysis.fixedViolations} source={source} sha={baseSha} />
        </section>
      )}

      {analysis.endpoints.length > 0 && (
        <section className="overview-section">
          <h3>Endpoints reached</h3>
          <ul className="plain-list change-list">
            {analysis.endpoints.map((e) => (
              <li key={`${e.method} ${e.path}`}>
                <span className={`method method-${e.method.toLowerCase()}`}>{e.method}</span>
                <span className="mono">{e.path}</span>
                <span className="muted-note">through {e.via.join(', ')}</span>
              </li>
            ))}
          </ul>
        </section>
      )}

      {analysis.methods.length > 0 && (
        <section className="overview-section">
          <h3>Methods</h3>
          <ul className="plain-list change-list">
            {analysis.methods.map((m) => (
              <li key={m.method.id}>
                <span className={`change-badge change-${m.change}`}>{CHANGE_LABEL[m.change]}</span>
                <span className="mono change-name">
                  {m.method.name.startsWith('new ') ? m.method.signature : `${m.method.type}.${m.method.signature}`}
                </span>
                {m.method.test && <span className="match-badge">test</span>}
                <span className="muted-note">
                  {m.callers} caller{m.callers === 1 ? '' : 's'}
                  {m.endpoints > 0 && ` · ${m.endpoints} endpoint${m.endpoints === 1 ? '' : 's'}`}
                  {m.tests > 0 && ` · ${m.tests} test${m.tests === 1 ? '' : 's'}`}
                </span>
                <FileRef
                  source={source}
                  path={m.method.path}
                  line={m.method.line || undefined}
                  sha={m.change === 'removed' ? baseSha : report.head.sha}
                />
              </li>
            ))}
          </ul>
        </section>
      )}

      {analysis.packages.length > 0 && (
        <section className="overview-section">
          <h3>Packages</h3>
          <div className="table-scroll">
            <table className="ov-table">
              <thead>
                <tr>
                  <th>Package</th>
                  <th>Changed types</th>
                  <th>Used by</th>
                </tr>
              </thead>
              <tbody>
                {analysis.packages.map((p) => (
                  <tr key={p.name}>
                    <td className="mono">{p.name || '(root)'}</td>
                    <td>{p.changedTypes.join(', ')}</td>
                    <td>
                      {p.dependents === 0
                        ? '—'
                        : `${p.dependents} type${p.dependents === 1 ? '' : 's'} in ${p.dependentPackages.join(', ')}`}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      <section className="overview-section">
        <h3>Files</h3>
        <ul className="plain-list change-list">
          {analysis.files.map((f) => (
            <li key={f.path}>
              <span className={`change-badge change-${f.change}`}>{f.change}</span>
              <FileRef source={source} path={f.path} sha={f.change === 'deleted' ? baseSha : report.head.sha} />
              <span className="diffstat">
                <span className="plus">+{f.added}</span> <span className="minus">−{f.removed}</span>
              </span>
              {f.hotspot && <span className="match-badge hot">hotspot</span>}
              {f.oldPath && <span className="muted-note">from {f.oldPath}</span>}
            </li>
          ))}
        </ul>
      </section>

      <section className="overview-section">
        <h3>Commits</h3>
        <ul className="plain-list change-list">
          {report.commits.map((c) => (
            <li key={c.sha}>
              <span className="mono muted-note">{short(c.sha)}</span>
              <span>{c.message}</span>
              <span className="muted-note">
                {c.author}, {timeAgo(c.when)}
              </span>
            </li>
          ))}
          {report.commitCount > report.commits.length && (
            <li className="muted-note">and {report.commitCount - report.commits.length} more</li>
          )}
        </ul>
      </section>
    </>
  )
}

function Stat({ value, label, note }: { value: number; label: string; note?: string }) {
  return (
    <div className="stat">
      <strong>{value}</strong>
      <span>{label}</span>
      {note && <span className="muted-note">{note}</span>}
    </div>
  )
}

function Violations({ title, items, source, sha }: { title: string; items: RuleViolation[]; source: RepoSource; sha: string }) {
  if (items.length === 0) return null
  return (
    <div>
      <span className="section-label">{title}</span>
      <ul className="violations change-violations">
        {items.map((v) => (
          <li key={`${v.rule}|${v.violation.from.fqn}|${v.violation.to.fqn}|${v.violation.kind}`}>
            <span className="mono">
              {v.violation.from.name} → {v.violation.to.name}
            </span>
            <span className="muted-note">{v.rule}</span>
            <FileRef source={source} path={v.violation.from.path} line={v.violation.from.line} sha={sha} />
          </li>
        ))}
      </ul>
    </div>
  )
}

function Message({ title, text }: { title: string; text?: string }) {
  return (
    <main className="overview">
      <div className="graph-empty">
        <h2>{title}</h2>
        {text && <p>{text}</p>}
      </div>
    </main>
  )
}
