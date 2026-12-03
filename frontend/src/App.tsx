import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react'
import { api, type ModelInfo, type RepoSource, type SourceRef } from './api'
import { ChatPanel, type ChatHandle } from './components/ChatPanel'
import type { GraphFocus } from './components/GraphPanel'
import { ErrorBoundary } from './components/ErrorBoundary'
import { CloseIcon, LayersIcon, LogoMark } from './components/icons'
import { SourcesPanel } from './components/SourcesPanel'
import { ViewTabs } from './components/ViewTabs'
import { VIEWS, type View } from './views'

// Cytoscape is large, so the graph is only downloaded when the tab is opened
const GraphPanel = lazy(() => import('./components/GraphPanel'))
const OverviewPanel = lazy(() => import('./components/OverviewPanel'))
const TourPanel = lazy(() => import('./components/TourPanel'))
const ChangesPanel = lazy(() => import('./components/ChangesPanel'))

type Theme = 'light' | 'dark'

const THEME_KEY = 'codebase-assistant.theme'
const VIEW_KEY = 'codebase-assistant.view'
const SELECTED_KEY = 'codebase-assistant.repository'

function initialSelected(): number | null {
  try {
    const saved = Number(localStorage.getItem(SELECTED_KEY))
    return Number.isInteger(saved) && saved > 0 ? saved : null
  } catch {
    return null
  }
}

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
    const saved = localStorage.getItem(VIEW_KEY)
    return VIEWS.includes(saved as View) ? (saved as View) : 'chat'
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
  const [pickedId, setSelectedId] = useState<number | null>(initialSelected)
  const [loaded, setLoaded] = useState(false)
  // The repository picked last time counts only while it still exists
  const selectedId = loaded && pickedId !== null && !sources.some((s) => s.id === pickedId) ? null : pickedId
  const [theme, setTheme] = useState<Theme>(initialTheme)
  const [view, setView] = useState<View>(initialView)
  const [graphFocus, setGraphFocus] = useState<GraphFocus | null>(null)
  /** A folder category to highlight in the graph, asked for from the chat */
  const [lineRequest, setLineRequest] = useState<{ name: string; key: number } | null>(null)
  /** The repositories drawer on small screens */
  const [railOpen, setRailOpen] = useState(false)
  const chat = useRef<ChatHandle>(null)

  const refresh = useCallback(() => {
    api
      .listSources()
      .then((list) => {
        setSources(list)
        setLoaded(true)
      })
      .catch(() => setSources([]))
  }, [])

  useEffect(() => save(SELECTED_KEY, selectedId === null ? '' : String(selectedId)), [selectedId])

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

  // Escape closes the repositories drawer
  useEffect(() => {
    if (!railOpen) return
    const onKey = (event: KeyboardEvent) => event.key === 'Escape' && setRailOpen(false)
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [railOpen])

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

  function openLine(name: string) {
    setView('graph')
    setLineRequest({ name, key: Date.now() })
  }
  // The chat and the graph put their own scope and actions into the band, next to the tabs
  const [bandSlot, setBandSlot] = useState<HTMLDivElement | null>(null)

  return (
    <div className="app">
      <header className="band">
        <div className="band-brand" title="Ask questions about your code">
          <LogoMark className="band-logo" />
          <span>Codebase Assistant</span>
        </div>
        <ViewTabs view={view} onChange={setView} />
        <button
          className="rail-toggle"
          aria-expanded={railOpen}
          aria-controls="repositories"
          aria-label="Repositories"
          onClick={() => setRailOpen((open) => !open)}
        >
          {railOpen ? <CloseIcon /> : <LayersIcon />}
          <span className="rail-toggle-label">Repositories</span>
        </button>
        <div className="band-slot" ref={setBandSlot} />
      </header>
      <div className={`layout${railOpen ? ' rail-open' : ''}`}>
        <SourcesPanel
          sources={sources}
          selectedId={selectedId}
          onSelect={(id) => {
            setSelectedId(id)
            setRailOpen(false) // on a phone the drawer closes on a choice
          }}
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
          bandSlot={bandSlot}
          hidden={view !== 'chat'}
          ref={chat}
          onShowInGraph={showInGraph}
          onOpenLine={openLine}
        />
        {view === 'overview' && (
          <ErrorBoundary
            key={`overview-${selectedId ?? 'none'}`}
            fallback={(error, retry) => (
              <main className="overview">
                <div className="graph-empty" role="alert">
                  <h2>The overview ran into a problem</h2>
                  <p>{error.message}</p>
                  <button className="ghost-button" onClick={retry}>
                    Try again
                  </button>
                </div>
              </main>
            )}
          >
            <Suspense fallback={<main className="overview" aria-busy="true" />}>
              <OverviewPanel source={selected} theme={theme} onAsk={askFromGraph} onSourcesChanged={refresh} />
            </Suspense>
          </ErrorBoundary>
        )}
        {view === 'tour' && (
          <ErrorBoundary
            key={`tour-${selectedId ?? 'none'}`}
            fallback={(error, retry) => <PanelError title="The tour ran into a problem" error={error} retry={retry} />}
          >
            <Suspense fallback={<main className="overview" aria-busy="true" />}>
              <TourPanel source={selected} onAsk={askFromGraph} />
            </Suspense>
          </ErrorBoundary>
        )}
        {view === 'changes' && (
          <ErrorBoundary
            key={`changes-${selectedId ?? 'none'}`}
            fallback={(error, retry) => <PanelError title="The comparison ran into a problem" error={error} retry={retry} />}
          >
            <Suspense fallback={<main className="overview" aria-busy="true" />}>
              <ChangesPanel source={selected} onAsk={askFromGraph} />
            </Suspense>
          </ErrorBoundary>
        )}
        {view === 'graph' && (
          // A new key per repository resets the selection, search and any error
          <ErrorBoundary
            key={selectedId ?? 'none'}
            fallback={(error, retry) => (
              <main className="graph">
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
            <Suspense fallback={<main className="graph" aria-busy="true" />}>
              <GraphPanel
                source={selected}
                theme={theme}
                bandSlot={bandSlot}
                focusRequest={graphFocus}
                onFocusHandled={clearGraphFocus}
                lineRequest={lineRequest}
                onAsk={askFromGraph}
                onSourcesChanged={refresh}
              />
            </Suspense>
          </ErrorBoundary>
        )}
      </div>
    </div>
  )
}

function PanelError({ title, error, retry }: { title: string; error: Error; retry: () => void }) {
  return (
    <main className="overview">
      <div className="graph-empty" role="alert">
        <h2>{title}</h2>
        <p>{error.message}</p>
        <button className="ghost-button" onClick={retry}>
          Try again
        </button>
      </div>
    </main>
  )
}
