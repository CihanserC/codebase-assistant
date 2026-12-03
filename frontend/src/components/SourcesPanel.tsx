import { useEffect, useState, type FormEvent } from 'react'
import { api, providerName, type ModelInfo, type RepoSource } from '../api'
import { timeAgo } from '../format'
import { bulletLetter } from '../graphModel'
import { InkBullet, LineStrip } from './Bullet'
import { LayersIcon, LockIcon, MoonIcon, RefreshIcon, SunIcon, TrashIcon } from './icons'

interface Props {
  sources: RepoSource[]
  selectedId: number | null
  onSelect: (id: number | null) => void
  onChanged: () => void
  model: ModelInfo | null
  theme: 'light' | 'dark'
  onToggleTheme: () => void
}

export function SourcesPanel({ sources, selectedId, onSelect, onChanged, model, theme, onToggleTheme }: Props) {
  const [location, setLocation] = useState('')
  const [ref, setRef] = useState('')
  const [token, setToken] = useState('')
  const [options, setOptions] = useState(false)
  const [refs, setRefs] = useState<{ location: string; branches: string[]; tags: string[]; defaultBranch: string | null } | null>(null)
  const [looking, setLooking] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const isUrl = /^(https?:\/\/|git@|file:\/\/)/.test(location.trim())

  async function run(action: () => Promise<unknown>) {
    setError(null)
    setBusy(true)
    try {
      await action()
      onChanged()
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  function add(event: FormEvent) {
    event.preventDefault()
    if (!location.trim()) return
    run(async () => {
      const source = await api.addSource(location.trim(), isUrl ? ref.trim() : undefined, isUrl ? token.trim() : undefined)
      setLocation('')
      setRef('')
      setToken('')
      setRefs(null)
      setOptions(false)
      onSelect(source.id)
    })
  }

  /** The branches and tags of the repository, to choose one instead of typing it */
  async function lookUp() {
    setError(null)
    setLooking(true)
    try {
      const found = await api.remoteRefs(location.trim(), token.trim())
      setRefs({ location: location.trim(), ...found })
    } catch (e) {
      setRefs(null)
      setError((e as Error).message)
    } finally {
      setLooking(false)
    }
  }

  const totalChunks = sources.reduce((sum, s) => sum + s.chunkCount, 0)

  return (
    <aside className="sidebar" id="repositories">
      <form className="add-form" onSubmit={add}>
        <label htmlFor="location">Add a repository</label>
        <div className="add-row">
          <input spellCheck={false}
            id="location"
            value={location}
            onChange={(e) => setLocation(e.target.value)}
            placeholder="Git URL or local folder"
            title="e.g. https://github.com/spring-projects/spring-petclinic.git or C:\path\to\project"
          />
          <button type="submit" disabled={busy || !location.trim()}>
            Index
          </button>
        </div>
        {isUrl && (
          <button type="button" className="link-button add-options" aria-expanded={options} onClick={() => setOptions((o) => !o)}>
            {options ? 'Hide' : 'Branch, tag or private repository'}
          </button>
        )}
        {isUrl && options && (
          <div className="add-options-body">
            <label htmlFor="ref">Branch or tag</label>
            <div className="add-row">
              <input
                id="ref"
                spellCheck={false}
                list="remote-refs"
                value={ref}
                onChange={(e) => setRef(e.target.value)}
                placeholder="default branch"
              />
              <button type="button" onClick={lookUp} disabled={looking || !location.trim()} title="List the branches and tags">
                {looking ? '…' : 'Choose'}
              </button>
            </div>
            <datalist id="remote-refs">
              {refs?.location === location.trim() &&
                [...refs.branches, ...refs.tags].map((name) => <option key={name} value={name} />)}
            </datalist>
            {refs?.location === location.trim() && (
              <p className="muted-note">
                {refs.branches.length} branch{refs.branches.length === 1 ? '' : 'es'}, {refs.tags.length} tag
                {refs.tags.length === 1 ? '' : 's'}
                {refs.defaultBranch ? `; default: ${refs.defaultBranch}` : ''}. Type to filter the list.
              </p>
            )}
            <label htmlFor="token">Access token (private repository)</label>
            <input
              id="token"
              type="password"
              autoComplete="off"
              spellCheck={false}
              value={token}
              onChange={(e) => setToken(e.target.value)}
              placeholder="only for a private repository"
            />
            <p className="muted-note">
              A token with read access to the repository's contents (a GitHub fine-grained token, or a GitLab token with
              read_repository). Needs an https:// address. It is stored in your local database, used only to clone and
              fetch, and never shown again.
            </p>
          </div>
        )}
        {error && <p className="error">{error}</p>}
      </form>

      <nav className="source-list">
        <span className="section-label">Repositories</span>
        <button
          className={`source-item all ${selectedId === null ? 'selected' : ''}`}
          aria-pressed={selectedId === null}
          onClick={() => onSelect(null)}
        >
          <InkBullet>
            <LayersIcon />
          </InkBullet>
          <span className="source-name">All repositories</span>
          <span className="count">{totalChunks.toLocaleString()} chunks</span>
        </button>
        {sources.map((source) => (
          <SourceCard
            key={source.id}
            source={source}
            selected={selectedId === source.id}
            disabled={busy}
            onSelect={() => onSelect(source.id)}
            onReindex={() => run(() => api.reindex(source.id))}
            onRemove={() =>
              run(async () => {
                await api.deleteSource(source.id)
                if (selectedId === source.id) onSelect(null)
              })
            }
          />
        ))}
        {sources.length === 0 && <p className="muted-note">No repositories yet.</p>}
      </nav>

      <footer className="sidebar-footer">
        <span className="local-badge">
          <span className={`pulse${model && !model.local ? ' hosted' : ''}`} />{' '}
          {model && !model.local
            ? `Hosted · ${providerName(model.chatProvider)} ${model.chatModel}`
            : 'Local LLM · Ollama'}
        </span>
        <button
          className="icon-button"
          onClick={onToggleTheme}
          title={theme === 'dark' ? 'Switch to light theme' : 'Switch to dark theme'}
        >
          {theme === 'dark' ? <SunIcon /> : <MoonIcon />}
        </button>
      </footer>
    </aside>
  )
}

interface CardProps {
  source: RepoSource
  selected: boolean
  disabled: boolean
  onSelect: () => void
  onReindex: () => void
  onRemove: () => void
}

function SourceCard({ source, selected, disabled, onSelect, onReindex, onRemove }: CardProps) {
  // Removing deletes all chunks, so it takes a second click within a few seconds
  const [confirming, setConfirming] = useState(false)
  useEffect(() => {
    if (!confirming) return
    const timer = setTimeout(() => setConfirming(false), 3000)
    return () => clearTimeout(timer)
  }, [confirming])

  const working = source.status === 'INDEXING' || source.status === 'PENDING'
  const indexed = timeAgo(source.indexedAt)

  return (
    <div className={`source-item status-${source.status.toLowerCase()} ${selected ? 'selected' : ''}`}>
      <button className="source-select" onClick={onSelect} title={source.location} aria-pressed={selected}>
        <InkBullet title={source.status.toLowerCase()}>{bulletLetter(source.name)}</InkBullet>
        <span className="source-name">
          {source.name}
          {source.hasToken && (
            <span className="private-mark" title="Private repository: an access token is stored">
              <LockIcon />
            </span>
          )}
        </span>
        <span className="source-meta">
          {working
            ? `Indexing… ${source.fileCount} files · ${source.chunkCount} chunks`
            : source.status === 'FAILED'
              ? 'Indexing failed'
              : `${source.fileCount} files · ${source.chunkCount} chunks${indexed ? ` · ${indexed}` : ''}${
                  source.commitSha ? ` · ${source.commitSha.slice(0, 7)}` : ''
                }`}
        </span>
        <span className="source-lines-row">
          <LineStrip source={source} max={8} />
        </span>
      </button>
      {working && <div className="progress" role="progressbar" aria-label={`Indexing ${source.name}`} />}
      {source.status === 'FAILED' && <span className="stamp">Failed</span>}
      {source.error && <span className="error">{source.error}</span>}
      {source.skippedFiles > 0 && (
        <span className="muted-note" title="Raise assistant.ingestion.max-files to index them">
          {source.skippedFiles.toLocaleString()} files left out by the file limit
        </span>
      )}
      <div className="source-actions">
        <button className="icon-button" onClick={onReindex} disabled={disabled || working} title="Re-index">
          <RefreshIcon />
        </button>
        <button
          className={`icon-button ${confirming ? 'danger' : ''}`}
          onClick={() => (confirming ? onRemove() : setConfirming(true))}
          disabled={disabled || working}
          title="Remove repository"
        >
          <TrashIcon />
          {confirming && <span>Remove?</span>}
        </button>
      </div>
    </div>
  )
}
