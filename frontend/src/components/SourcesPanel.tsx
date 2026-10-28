import { useState, type FormEvent } from 'react'
import { api, type RepoSource } from '../api'

interface Props {
  sources: RepoSource[]
  selectedId: number | null
  onSelect: (id: number | null) => void
  onChanged: () => void
}

export function SourcesPanel({ sources, selectedId, onSelect, onChanged }: Props) {
  const [location, setLocation] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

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
      await api.addSource(location.trim())
      setLocation('')
    })
  }

  return (
    <aside className="sidebar">
      <header className="brand">
        <span className="brand-mark">{'</>'}</span>
        <div>
          <h1>Codebase Assistant</h1>
          <p>Ask questions about your code</p>
        </div>
      </header>

      <form className="add-form" onSubmit={add}>
        <label htmlFor="location">Add a repository</label>
        <input
          id="location"
          value={location}
          onChange={(e) => setLocation(e.target.value)}
          placeholder="https://github.com/… or C:\path\to\project"
        />
        <button type="submit" disabled={busy || !location.trim()}>
          Index
        </button>
        {error && <p className="error">{error}</p>}
      </form>

      <nav className="source-list">
        <button
          className={`source-item ${selectedId === null ? 'selected' : ''}`}
          onClick={() => onSelect(null)}
        >
          <span className="source-name">All repositories</span>
        </button>
        {sources.map((source) => (
          <div key={source.id} className={`source-item ${selectedId === source.id ? 'selected' : ''}`}>
            <button className="source-select" onClick={() => onSelect(source.id)} title={source.location}>
              <span className="source-name">{source.name}</span>
              <span className={`badge badge-${source.status.toLowerCase()}`}>{source.status}</span>
              <span className="source-meta">
                {source.fileCount} files · {source.chunkCount} chunks
              </span>
              {source.error && <span className="error">{source.error}</span>}
            </button>
            <div className="source-actions">
              <button
                onClick={() => run(() => api.reindex(source.id))}
                disabled={busy || source.status === 'INDEXING'}
              >
                Re-index
              </button>
              <button
                onClick={() =>
                  run(async () => {
                    await api.deleteSource(source.id)
                    if (selectedId === source.id) onSelect(null)
                  })
                }
                disabled={busy || source.status === 'INDEXING'}
              >
                Remove
              </button>
            </div>
          </div>
        ))}
      </nav>
    </aside>
  )
}
