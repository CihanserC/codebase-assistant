import { useCallback, useEffect, useState } from 'react'
import { api, type RepoSource } from './api'
import { ChatPanel } from './components/ChatPanel'
import { SourcesPanel } from './components/SourcesPanel'

export default function App() {
  const [sources, setSources] = useState<RepoSource[]>([])
  const [selectedId, setSelectedId] = useState<number | null>(null)

  const refresh = useCallback(() => {
    api.listSources().then(setSources).catch(() => setSources([]))
  }, [])

  useEffect(() => {
    refresh()
  }, [refresh])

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
      <SourcesPanel sources={sources} selectedId={selectedId} onSelect={setSelectedId} onChanged={refresh} />
      <ChatPanel sourceId={selectedId} scopeName={selected?.name ?? 'all repositories'} />
    </div>
  )
}
