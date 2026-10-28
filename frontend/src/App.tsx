import { useCallback, useEffect, useState } from 'react'
import { api, type RepoSource } from './api'
import { ChatPanel } from './components/ChatPanel'
import { SourcesPanel } from './components/SourcesPanel'

type Theme = 'light' | 'dark'

function initialTheme(): Theme {
  try {
    const saved = localStorage.getItem('codebase-assistant.theme')
    if (saved === 'light' || saved === 'dark') return saved
  } catch {
    // Blocked storage: fall back to the system setting
  }
  return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
}

export default function App() {
  const [sources, setSources] = useState<RepoSource[]>([])
  const [selectedId, setSelectedId] = useState<number | null>(null)
  const [theme, setTheme] = useState<Theme>(initialTheme)

  const refresh = useCallback(() => {
    api.listSources().then(setSources).catch(() => setSources([]))
  }, [])

  useEffect(() => {
    refresh()
  }, [refresh])

  useEffect(() => {
    document.documentElement.dataset.theme = theme
    try {
      localStorage.setItem('codebase-assistant.theme', theme)
    } catch {
      // Not critical
    }
  }, [theme])

  // While something is being indexed, poll for progress every 2 seconds
  const indexing = sources.some((s) => s.status === 'INDEXING' || s.status === 'PENDING')
  useEffect(() => {
    if (!indexing) return
    const timer = setInterval(refresh, 2000)
    return () => clearInterval(timer)
  }, [indexing, refresh])

  const selected = sources.find((s) => s.id === selectedId)

  return (
    <div className="layout">
      <SourcesPanel
        sources={sources}
        selectedId={selectedId}
        onSelect={setSelectedId}
        onChanged={refresh}
        theme={theme}
        onToggleTheme={() => setTheme((t) => (t === 'dark' ? 'light' : 'dark'))}
      />
      <ChatPanel sourceId={selectedId} scopeName={selected?.name ?? 'all repositories'} repos={sources} />
    </div>
  )
}
