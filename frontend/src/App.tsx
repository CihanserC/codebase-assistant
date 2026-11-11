import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react'
import { api, type ModelInfo, type RepoSource, type SourceRef } from './api'
import { ChatPanel, type ChatHandle } from './components/ChatPanel'
import type { GraphFocus } from './components/GraphPanel'
import { ErrorBoundary } from './components/ErrorBoundary'
import { SourcesPanel } from './components/SourcesPanel'
import { ViewTabs, type View } from './components/ViewTabs'

// Cytoscape is large, so the graph is only downloaded when the tab is opened
const GraphPanel = lazy(() => import('./components/GraphPanel'))

type Theme = 'light' | 'dark'

const THEME_KEY = 'codebase-assistant.theme'
const VIEW_KEY = 'codebase-assistant.view'

function initialTheme(): Theme {
  try {
    const saved = localStorage.getItem(THEME_KEY)
    if (saved === 'light' || saved === 'dark') return saved
  } catch {
    // Blocked storage: fall back to the system setting
  }
  return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
}

function initialView(): View {
  try {
    return localStorage.getItem(VIEW_KEY) === 'graph' ? 'graph' : 'chat'
  } catch {
    return 'chat'
  }
}

function save(key: string, value: string) {
  try {
    localStorage.setItem(key, value)
  } catch {
    // Not critical
  }
}

export default function App() {
  const [sources, setSources] = useState<RepoSource[]>([])
  const [model, setModel] = useState<ModelInfo | null>(null)
  const [selectedId, setSelectedId] = useState<number | null>(null)
  const [theme, setTheme] = useState<Theme>(initialTheme)
  const [view, setView] = useState<View>(initialView)
  const [graphFocus, setGraphFocus] = useState<GraphFocus | null>(null)
  const chat = useRef<ChatHandle>(null)

  const refresh = useCallback(() => {
    api.listSources().then(setSources).catch(() => setSources([]))
  }, [])

  useEffect(() => {
    refresh()
  }, [refresh])

  useEffect(() => {
    api.getInfo().then(setModel).catch(() => setModel(null))
  }, [])

  useEffect(() => {
    document.documentElement.dataset.theme = theme
    save(THEME_KEY, theme)
  }, [theme])

  useEffect(() => save(VIEW_KEY, view), [view])

  // While something is being indexed, poll for progress every 2 seconds
  const indexing = sources.some((s) => s.status === 'INDEXING' || s.status === 'PENDING')
  useEffect(() => {
    if (!indexing) return
    const timer = setInterval(refresh, 2000)
    return () => clearInterval(timer)
  }, [indexing, refresh])

  const selected = sources.find((s) => s.id === selectedId)

  function askFromGraph(question: string) {
    setView('chat')
    chat.current?.ask(question, { sourceId: selectedId, scopeName: selected?.name ?? 'all repositories' })
  }

  function showInGraph(ref: SourceRef) {
    // Answers saved before sources carried their id only have the repository name
    const id = ref.sourceId ?? sources.find((s) => s.name === ref.sourceName)?.id
    if (id === undefined || id === null) return
    setSelectedId(id)
    setView('graph')
    setGraphFocus({ path: ref.path, line: ref.startLine, key: Date.now() })
  }

  const clearGraphFocus = useCallback(() => setGraphFocus(null), [])
  const tabs = <ViewTabs view={view} onChange={setView} />

  return (
    <div className="layout">
      <SourcesPanel
        sources={sources}
        selectedId={selectedId}
        onSelect={setSelectedId}
        onChanged={refresh}
        model={model}
        theme={theme}
        onToggleTheme={() => setTheme((t) => (t === 'dark' ? 'light' : 'dark'))}
      />
      <ChatPanel
        sourceId={selectedId}
        scopeName={selected?.name ?? 'all repositories'}
        repos={sources}
        model={model}
        tabs={tabs}
        hidden={view !== 'chat'}
        ref={chat}
        onShowInGraph={showInGraph}
      />
      {view === 'graph' && (
        // A new key per repository resets the selection, search and any error
        <ErrorBoundary
          key={selectedId ?? 'none'}
          fallback={(error, retry) => (
            <main className="graph">
              <header className="chat-header">
                <div className="header-left">{tabs}</div>
              </header>
              <div className="graph-empty" role="alert">
                <h2>The graph ran into a problem</h2>
                <p>{error.message}</p>
                <button className="ghost-button" onClick={retry}>
                  Try again
                </button>
              </div>
            </main>
          )}
        >
          <Suspense
            fallback={
              <main className="graph">
                <header className="chat-header">
                  <div className="header-left">{tabs}</div>
                </header>
              </main>
            }
          >
            <GraphPanel
              source={selected}
              theme={theme}
              tabs={tabs}
              focusRequest={graphFocus}
              onFocusHandled={clearGraphFocus}
              onAsk={askFromGraph}
            />
          </Suspense>
        </ErrorBoundary>
      )}
    </div>
  )
}
