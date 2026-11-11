import { useEffect, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from 'react'
import cytoscape, { type Core, type ElementDefinition, type StylesheetJson } from 'cytoscape'
import fcose from 'cytoscape-fcose'
import { api, type GraphEdge, type GraphMode, type GraphNode, type GraphView, type RepoSource } from '../api'
import {
  adjacency,
  commonPrefix,
  inspect,
  packageColors,
  shortPackage,
  typeLabel,
  type Depth,
  type Direction,
  type Inspection,
} from '../graphModel'
import { fileUrl } from '../format'
import { ChatIcon, CloseIcon, ExternalIcon, FitIcon, SearchIcon } from './icons'

cytoscape.use(fcose)

/** classes: every type; grouped: every type inside a box per package; packages: one node per package */
type Mode = 'classes' | 'grouped' | 'packages'
const MODES: { mode: Mode; label: string; title: string }[] = [
  { mode: 'classes', label: 'Classes', title: 'Every class and the references between them, colored by package' },
  { mode: 'grouped', label: 'By package', title: 'Every class, inside a box per package' },
  { mode: 'packages', label: 'Packages', title: 'One node per package and the dependencies between packages' },
]

type EdgeKind = 'extends' | 'implements' | 'uses'
const EDGE_KINDS: EdgeKind[] = ['extends', 'implements', 'uses']

const MODE_KEY = 'codebase-assistant.graph-mode'

function initialMode(): Mode {
  try {
    const saved = localStorage.getItem(MODE_KEY)
    if (saved === 'classes' || saved === 'grouped' || saved === 'packages') return saved
  } catch {
    // Blocked storage
  }
  return 'classes'
}

/**
 * Cytoscape ids carry a prefix: an empty id (the default package) is invalid, and a package can share its name
 * with a type ("a.b.c" the package vs. class "c" in package "a.b").
 */
const typeId = (fqn: string) => `t:${fqn}`
const packageId = (name: string) => `p:${name}`

/** What a Cytoscape node stands for. */
interface Item {
  cyId: string
  /** The type or package name, as used in the API's edges */
  raw: string
  node: GraphNode
  /** A package box in grouped mode (not a node of the dependency graph itself) */
  group: boolean
}

/** A request to select the type declared at a file and line, e.g. from a source cited in an answer. */
export interface GraphFocus {
  path: string
  line: number | null
  /** Distinguishes two requests for the same place */
  key: number
}

interface Props {
  /** The selected repository; the graph is per repository */
  source: RepoSource | undefined
  theme: 'light' | 'dark'
  tabs: ReactNode
  focusRequest: GraphFocus | null
  onFocusHandled: () => void
  /** Asks a question about the selected class or package in the chat */
  onAsk: (question: string) => void
}

/**
 * The code graph of one repository. A selected class (or package) can be inspected: what it uses and what uses it,
 * one or two steps away or transitively, optionally with everything else hidden, and any cycle it is part of.
 */
export default function GraphPanel({ source, theme, tabs, focusRequest, onFocusHandled, onAsk }: Props) {
  const [mode, setMode] = useState<Mode>(initialMode)
  const [showTests, setShowTests] = useState(false)
  const [hiddenKinds, setHiddenKinds] = useState<ReadonlySet<EdgeKind>>(new Set())
  // The last response, tagged with the request it answers; "loading" is derived from it
  const [result, setResult] = useState<{ key: string; view: GraphView | null; error: string | null } | null>(null)
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [query, setQuery] = useState('')
  const [direction, setDirection] = useState<Direction>('both')
  const [depth, setDepth] = useState<Depth>(1)
  const [isolate, setIsolate] = useState(false)
  const [legendPackage, setLegendPackage] = useState<string | null>(null)
  const container = useRef<HTMLDivElement>(null)
  const cy = useRef<Core | null>(null)
  /** Selected and zoomed to once the next layout is done (e.g. a package opened from the package view) */
  const pendingFocus = useRef<string | null>(null)
  /** Node positions before "hide everything else", restored afterwards */
  const savedPositions = useRef<Map<string, cytoscape.Position> | null>(null)

  useEffect(() => {
    try {
      localStorage.setItem(MODE_KEY, mode)
    } catch {
      // Not critical
    }
  }, [mode])

  const dataMode: GraphMode = mode === 'packages' ? 'packages' : 'types'
  const sourceId = source?.id
  const working = source?.status === 'INDEXING' || source?.status === 'PENDING'
  const fetched = result?.view ?? null
  // While switching between types and packages, the previous response is of the other kind: don't show it
  const view = fetched && fetched.mode === dataMode.toUpperCase() ? fetched : null
  // The graph is built at the start of indexing: while it is still empty, retry on every progress update
  const retry = working && (!view || view.nodes.length === 0) ? source?.chunkCount : ''
  const [revision, setRevision] = useState(0) // bumped after "Rebuild graph", to fetch the new graph
  const requestKey = `${sourceId}|${dataMode}|${showTests}|${source?.status}|${source?.indexedAt}|${retry}|${revision}`
  const loading = sourceId !== undefined && result?.key !== requestKey
  const error = result?.key === requestKey ? result.error : null

  useEffect(() => {
    if (sourceId === undefined) return
    let cancelled = false
    api
      .getGraph(sourceId, dataMode, showTests)
      .then((response) => !cancelled && setResult({ key: requestKey, view: response, error: null }))
      .catch((e: Error) => {
        if (!cancelled) setResult((last) => ({ key: requestKey, view: last?.view ?? null, error: e.message }))
      })
    return () => {
      cancelled = true
    }
  }, [requestKey, sourceId, dataMode, showTests])

  const packages = useMemo(() => (view?.nodes ?? []).map((n) => n.packageName), [view])
  const prefix = useMemo(() => commonPrefix([...new Set(packages)]), [packages])
  const colors = useMemo(() => packageColors(packages), [packages])
  const model = useMemo(() => (view ? buildModel(view, mode, prefix, colors) : null), [view, mode, prefix, colors])
  const adj = useMemo(() => adjacency(view?.edges ?? [], hiddenKinds), [view, hiddenKinds])

  const selected = selectedId ? model?.items.get(selectedId) : undefined
  const inspection = useMemo(
    () => (selected && !selected.group ? inspect(selected.raw, adj, direction, depth) : null),
    [selected, adj, direction, depth],
  )

  // Event handlers are registered once, so they read the latest state through a ref
  const actions = useRef({ select: (_id: string | null) => {}, open: (_id: string) => {} })
  useEffect(() => {
    actions.current = {
      select: (id) => {
        setSelectedId(id)
        if (id === null) setIsolate(false)
      },
      open: (id) => {
        const item = model?.items.get(id)
        if (!item) return
        if (item.node.kind === 'package' && !item.group) {
          openPackage(item.raw)
        } else if (item.group) {
          if (cy.current) fitView(cy.current, cy.current.getElementById(id))
        } else {
          setSelectedId(id) // double-click a class: show only its dependencies
          setIsolate(true)
        }
      },
    }
  }, [model])

  // Create the Cytoscape instance once
  useEffect(() => {
    if (!container.current) return
    const instance = cytoscape({ container: container.current, style: stylesheet(), minZoom: 0.05, maxZoom: 3 })
    instance.on('tap', 'node', (e) => actions.current.select(e.target.id()))
    instance.on('tap', (e) => e.target === instance && actions.current.select(null))
    instance.on('dbltap', 'node', (e) => actions.current.open(e.target.id()))
    cy.current = instance
    if (import.meta.env.DEV) (window as unknown as { __graph?: Core }).__graph = instance // for UI tests
    // Registered on the parent in the capture phase, so it runs before (and instead of) Cytoscape's wheel handler
    const canvas = container.current
    const parent = canvas.parentElement
    const onWheel = (event: WheelEvent) => {
      if (canvas.contains(event.target as Node)) wheelZoom(instance, event, canvas)
    }
    parent?.addEventListener('wheel', onWheel, { capture: true, passive: false })
    return () => {
      parent?.removeEventListener('wheel', onWheel, { capture: true })
      instance.destroy()
      cy.current = null
    }
  }, [])

  // Model -> elements + layout. The effects below depend on the elements, so this one must come first.
  useEffect(() => {
    const c = cy.current
    if (!c || !model) return
    savedPositions.current = null
    c.elements().remove()
    c.add(model.elements)
    runLayout(c.elements(), model.nodeCount, mode, () => {
      const focus = pendingFocus.current
      pendingFocus.current = null
      const target = focus ? c.getElementById(focus) : null
      if (focus && target && target.nonempty()) {
        // A type is shown with its neighbours; the detail card opens on the right
        fitView(c, target.isParent() ? target : target.closedNeighborhood(), c.width() > 760 ? 324 : 0)
        actions.current.select(focus)
      } else {
        fitView(c, c.elements())
      }
    })
  }, [model, mode])

  useEffect(() => {
    cy.current?.edges().forEach((edge) => {
      edge.toggleClass('kind-hidden', hiddenKinds.has(edge.data('kind')))
    })
  }, [hiddenKinds, model])

  // Selection / inspection: highlight what the selected node reaches, fade (or hide) the rest
  useEffect(() => {
    const c = cy.current
    if (!c || !model) return
    c.batch(() => c.elements().removeClass('faded highlight selected isolated-out'))

    let keep: cytoscape.Collection | null = null
    const node = selectedId ? c.getElementById(selectedId) : null
    if (node && node.nonempty() && selected) {
      if (selected.group) {
        keep = node.union(node.descendants())
      } else if (inspection) {
        const ids = new Set([...inspection.nodes].map((raw) => model.cyIdOf(raw)))
        const nodes = c.nodes().filter((n) => ids.has(n.id()))
        const edges = c.edges().filter((e) => inspection.edges.has(`${e.data('from')}|${e.data('to')}`))
        edges.addClass('highlight')
        keep = nodes.union(edges).union(nodes.ancestors())
      }
      node.addClass('selected')
    } else if (legendPackage !== null) {
      const members = c.nodes().filter((n) => n.data('pkg') === legendPackage && n.data('kind') !== 'group')
      keep = members.union(members.ancestors()).union(members.edgesWith(members))
    }

    const isolating = Boolean(isolate && selectedId && keep)
    if (keep) c.elements().not(keep).addClass(isolating ? 'isolated-out' : 'faded')

    if (isolating && keep) {
      if (!savedPositions.current) {
        savedPositions.current = new Map(c.nodes().map((n) => [n.id(), { ...n.position() }]))
      }
      const shown = keep
      // The detail card covers the right side while a node is selected (it is a bottom sheet on phones)
      const cardWidth = c.width() > 760 ? 324 : 0
      runLayout(shown, shown.nodes().length, mode, () => fitView(c, shown, cardWidth))
    } else if (savedPositions.current) {
      const saved = savedPositions.current
      savedPositions.current = null
      c.nodes()
        .not(':parent')
        .positions((n) => saved.get(n.id()) ?? n.position())
      fitView(c, c.elements())
    }
  }, [model, selectedId, selected, inspection, isolate, legendPackage, mode])

  // Search: outline every node whose name contains the query
  useEffect(() => {
    const c = cy.current
    if (!c) return
    c.nodes().removeClass('match')
    const q = query.trim().toLowerCase()
    if (q) c.nodes().filter((n) => String(n.data('search')).includes(q)).addClass('match')
  }, [query, model])

  // Colors come from the CSS tokens; App sets data-theme after this effect, so wait one frame
  useEffect(() => {
    const frame = requestAnimationFrame(() => cy.current?.style().fromJson(stylesheet()).update())
    return () => cancelAnimationFrame(frame)
  }, [theme])

  // "Show in graph" from a cited source: find the type at that file and line, then select it. If it is not in the
  // current view (package mode, or a test while tests are hidden), switch views and select it after the next layout.
  const handledFocus = useRef<number | null>(null)
  useEffect(() => {
    if (!focusRequest || sourceId === undefined || handledFocus.current === focusRequest.key) return
    let cancelled = false
    api
      .locate(sourceId, focusRequest.path)
      .then((types) => {
        // Marked as handled only here: in development, StrictMode runs this effect twice and cancels the first run
        if (cancelled) return
        handledFocus.current = focusRequest.key
        const hit = typeAt(types, focusRequest.line)
        if (!hit) return
        const id = typeId(hit.id)
        const c = cy.current
        if (mode !== 'packages' && (showTests || !hit.test) && c?.getElementById(id).nonempty()) {
          setSelectedId(id)
          setIsolate(false)
          fitView(c, c.getElementById(id).closedNeighborhood(), c.width() > 760 ? 324 : 0)
          return
        }
        pendingFocus.current = id // picked up when the layout of the next model is done
        if (mode === 'packages') setMode('classes')
        if (hit.test) setShowTests(true)
      })
      .catch(() => {
        // The graph stays as it is; the answer's "Open on GitHub" link still works
      })
      .finally(() => !cancelled && onFocusHandled())
    return () => {
      cancelled = true
    }
  }, [focusRequest, sourceId, mode, showTests, onFocusHandled])

  function changeMode(next: Mode) {
    setMode(next)
    setQuery('')
    setLegendPackage(null)
    setIsolate(false)
    // A package id means nothing among types and the other way round
    if (selectedId && (next === 'packages') !== selectedId.startsWith('p:')) setSelectedId(null)
  }

  function openPackage(name: string) {
    pendingFocus.current = packageId(name)
    setSelectedId(null)
    setIsolate(false)
    setMode('grouped')
    setQuery('')
  }

  function focus(id: string) {
    setSelectedId(id)
    const node = cy.current?.getElementById(id)
    if (node && node.nonempty() && !node.hasClass('isolated-out')) {
      cy.current?.animate({ center: { eles: node } }, { duration: 250 })
    }
  }

  function onSearchKey(event: KeyboardEvent<HTMLInputElement>) {
    if (event.key === 'Escape') setQuery('')
    if (event.key !== 'Enter' || !cy.current) return
    const matches = cy.current.nodes('.match')
    if (matches.length === 1) focus(matches.first().id())
    else if (matches.nonempty()) cy.current.animate({ fit: { eles: matches, padding: 80 } }, { duration: 300 })
  }

  function toggleKind(kind: EdgeKind) {
    setHiddenKinds((current) => {
      const next = new Set(current)
      if (next.has(kind)) next.delete(kind)
      else next.add(kind)
      return next
    })
  }

  const typeMode = mode !== 'packages'
  const hasGraph = Boolean(view && view.nodes.length > 0)

  return (
    <main className="graph">
      <header className="chat-header">
        <div className="header-left">
          {tabs}
          {source && <span className="crumb-current">{source.name}</span>}
        </div>
        {view && hasGraph && (
          <span className="graph-stats">
            {typeMode
              ? `${view.nodes.length} types · ${view.edges.length} references`
              : `${view.nodes.length} packages · ${view.edges.length} dependencies`}
          </span>
        )}
      </header>

      <div className="graph-body">
        <div className="graph-canvas" ref={container} />

        {source && (
          <div className="graph-toolbar">
            <div className="segmented" role="radiogroup" aria-label="Show">
              {MODES.map((m) => (
                <button
                  key={m.mode}
                  role="radio"
                  aria-checked={mode === m.mode}
                  className={mode === m.mode ? 'active' : ''}
                  title={m.title}
                  onClick={() => changeMode(m.mode)}
                >
                  {m.label}
                </button>
              ))}
            </div>
            {hasGraph && (
              <>
                <label className="graph-search">
                  <SearchIcon />
                  <input
                    value={query}
                    onChange={(e) => setQuery(e.target.value)}
                    onKeyDown={onSearchKey}
                    placeholder={typeMode ? 'Find a class or file' : 'Find a package'}
                    aria-label="Find in graph" spellCheck={false}
                  />
                </label>
                {typeMode &&
                  EDGE_KINDS.map((kind) => (
                    <label key={kind} className="chip">
                      <input type="checkbox" checked={!hiddenKinds.has(kind)} onChange={() => toggleKind(kind)} />
                      {kind}
                    </label>
                  ))}
              </>
            )}
            <label className="chip" title="Show types under src/test">
              <input type="checkbox" checked={showTests} onChange={(e) => setShowTests(e.target.checked)} />
              tests
            </label>
            {hasGraph && (
              <button
                className="icon-button"
                onClick={() => cy.current && fitView(cy.current, cy.current.elements(':visible'))}
                title="Fit to screen"
              >
                <FitIcon />
              </button>
            )}
          </div>
        )}

        {hasGraph && typeMode && colors.size > 1 && !selected && (
          <div className="graph-legend" aria-label="Packages">
            {[...colors].map(([pkg, color]) => (
              <button
                key={pkg}
                className={legendPackage === pkg ? 'active' : ''}
                onClick={() => setLegendPackage((current) => (current === pkg ? null : pkg))}
                title={pkg || '(default package)'}
              >
                <span className="legend-dot" style={{ background: color }} />
                {shortPackage(pkg, prefix)}
              </button>
            ))}
          </div>
        )}

        {hasGraph && !selected && (
          <p className="graph-hint">
            {typeMode
              ? 'Click a class to inspect its dependencies · double-click to show only them'
              : 'Click a package to inspect it · double-click to see its classes'}
          </p>
        )}

        <EmptyState
          source={source}
          view={view}
          loading={loading}
          error={error}
          working={working}
          onRebuilt={() => setRevision((r) => r + 1)}
        />

        {selected && model && (
          <DetailCard
            item={selected}
            model={model}
            edges={view?.edges ?? []}
            prefix={prefix}
            color={colors.get(selected.node.packageName)}
            inspection={inspection}
            direction={direction}
            depth={depth}
            isolate={isolate}
            onDirection={setDirection}
            onDepth={setDepth}
            onIsolate={setIsolate}
            onSelect={focus}
            onOpenPackage={openPackage}
            onClose={() => actions.current.select(null)}
            location={source?.location}
            onAsk={onAsk}
          />
        )}
      </div>
    </main>
  )
}

interface Model {
  elements: ElementDefinition[]
  items: Map<string, Item>
  cyIdOf: (raw: string) => string
  nodeCount: number
}

function buildModel(view: GraphView, mode: Mode, prefix: string, colors: Map<string, string>): Model {
  const items = new Map<string, Item>()
  const elements: ElementDefinition[] = []
  const packageMode = mode === 'packages'
  const cyIdOf = packageMode ? packageId : typeId

  if (mode === 'grouped') {
    const counts = new Map<string, number>()
    view.nodes.forEach((n) => counts.set(n.packageName, (counts.get(n.packageName) ?? 0) + 1))
    for (const [pkg, count] of counts) {
      const id = packageId(pkg)
      const label = shortPackage(pkg, prefix)
      const node: GraphNode = { id: pkg, label, kind: 'package', packageName: pkg, path: null, startLine: null, endLine: null, size: count, test: false }
      items.set(id, { cyId: id, raw: pkg, node, group: true })
      elements.push({ group: 'nodes', data: { id, kind: 'group', label, pkg, color: colors.get(pkg), search: label.toLowerCase() } })
    }
  }

  for (const n of view.nodes) {
    const id = cyIdOf(n.id)
    items.set(id, { cyId: id, raw: n.id, node: n, group: false })
    const name = packageMode ? shortPackage(n.id, prefix) : typeLabel(n)
    const data: Record<string, unknown> = {
      id,
      kind: n.kind,
      label: packageMode ? `${name}\n${n.size}` : name,
      search: name.toLowerCase(),
      pkg: n.packageName,
      color: colors.get(n.packageName),
      w: packageMode ? 34 + 12 * Math.sqrt(n.size) : 18 + 5 * Math.sqrt(n.size),
    }
    if (mode === 'grouped') data.parent = packageId(n.packageName)
    elements.push({ group: 'nodes', data, classes: n.test ? 'test' : '' })
  }

  for (const e of view.edges) {
    elements.push({
      group: 'edges',
      data: {
        id: `e:${e.from}|${e.to}|${e.kind}`,
        source: cyIdOf(e.from),
        target: cyIdOf(e.to),
        from: e.from,
        to: e.to,
        kind: e.kind,
        w: Math.min(1 + Math.log2(e.weight), 6),
      },
    })
  }
  return { elements, items, cyIdOf, nodeCount: view.nodes.length }
}

/**
 * Fits the elements below the toolbar. fit() alone blows a small graph up to the maximum zoom, so the zoom is capped:
 * a handful of nodes should still look like a graph.
 */
function fitView(c: Core, eles: cytoscape.Collection, rightInset = 0) {
  const bb = eles.boundingBox()
  c.zoom(Math.max(Math.min(1.1, fitZoom(c, eles, rightInset)), c.minZoom()))
  const z = c.zoom()
  c.pan({
    x: (c.width() - rightInset) / 2 - z * (bb.x1 + bb.w / 2),
    y: TOOLBAR + (c.height() - TOOLBAR - PAD) / 2 - z * (bb.y1 + bb.h / 2),
  })
}

const TOOLBAR = 72
const PAD = 32

/** The zoom at which the elements exactly fill the area below the toolbar. */
function fitZoom(c: Core, eles: cytoscape.Collection, rightInset = 0): number {
  const bb = eles.boundingBox()
  return Math.min((c.width() - rightInset - 2 * PAD) / Math.max(bb.w, 1), (c.height() - TOOLBAR - PAD) / Math.max(bb.h, 1))
}

/**
 * Mouse-wheel zoom. Cytoscape applies the raw wheel delta, and some Windows mice and touchpads send huge deltas in
 * one event, so a single notch could zoom the graph out to a dot. Here every event is normalized and capped (one
 * notch is about 15 %), the zoom follows the cursor, and zooming out stops at 40 % of the "show everything" zoom.
 */
function wheelZoom(c: Core, event: WheelEvent, canvas: HTMLElement) {
  event.preventDefault()
  event.stopPropagation() // keep Cytoscape's own wheel handler out of it
  const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? 400 : 1 // lines / pages -> pixels
  const delta = Math.max(-100, Math.min(100, event.deltaY * unit))
  const factor = Math.exp(-delta * 0.0015)
  const visible = c.elements(':visible')
  const floor = visible.nonempty() ? Math.min(0.5, fitZoom(c, visible) * 0.4) : c.minZoom()
  const level = Math.max(Math.max(floor, c.minZoom()), Math.min(c.maxZoom(), c.zoom() * factor))
  if (level === c.zoom()) return
  const rect = canvas.getBoundingClientRect()
  c.zoom({ level, renderedPosition: { x: event.clientX - rect.left, y: event.clientY - rect.top } })
}

function runLayout(eles: cytoscape.Collection, nodeCount: number, mode: Mode, done: () => void) {
  const layout = eles.layout({
    name: 'fcose',
    quality: nodeCount > 600 ? 'draft' : 'default',
    animate: false,
    randomize: true,
    fit: false, // fitView() does it, leaving room for the toolbar
    nodeDimensionsIncludeLabels: true,
    nodeRepulsion: () => (mode === 'packages' ? 9000 : 6500),
    idealEdgeLength: () => (mode === 'packages' ? 160 : 90),
    nodeSeparation: 80,
    nestingFactor: 0.6,
    tilingPaddingVertical: 20,
    tilingPaddingHorizontal: 20,
  } as cytoscape.LayoutOptions)
  layout.one('layoutstop', done)
  layout.run()
}

function EmptyState({
  source,
  view,
  loading,
  error,
  working,
  onRebuilt,
}: {
  source: RepoSource | undefined
  view: GraphView | null
  loading: boolean
  error: string | null
  working: boolean
  onRebuilt: () => void
}) {
  const [rebuilding, setRebuilding] = useState(false)
  const [rebuildError, setRebuildError] = useState<string | null>(null)
  let title: string
  let text = ''
  let canRebuild = false
  if (!source) {
    title = 'Pick a repository'
    text = 'The graph shows one repository at a time. Select one in the sidebar.'
  } else if (error) {
    title = 'Could not load the graph'
    text = error
  } else if (!view) {
    if (!loading) return null
    title = 'Loading the graph…'
  } else if (view.nodes.length > 0) {
    return null
  } else if (working) {
    title = 'Building the graph…'
    text = 'The graph is ready within seconds of indexing starting; the answers take longer.'
  } else {
    title = 'No code graph yet'
    text =
      'The graph covers Java, Kotlin, C#, TypeScript, JavaScript and Python. If this repository has such files, it may have been indexed before the graph supported its language. Rebuilding takes a few seconds and keeps everything else.'
    canRebuild = true
  }

  async function rebuild() {
    if (!source) return
    setRebuilding(true)
    setRebuildError(null)
    try {
      await api.rebuildGraph(source.id)
      onRebuilt()
    } catch (e) {
      setRebuildError(e instanceof Error ? e.message : 'Could not rebuild the graph')
    } finally {
      setRebuilding(false)
    }
  }

  return (
    <div className="graph-empty">
      <h2>{title}</h2>
      {text && <p>{text}</p>}
      {canRebuild && (
        <button className="ghost-button" onClick={rebuild} disabled={rebuilding}>
          {rebuilding ? 'Rebuilding…' : 'Rebuild graph'}
        </button>
      )}
      {rebuildError && <p>{rebuildError}</p>}
    </div>
  )
}

interface CardProps {
  item: Item
  model: Model
  edges: GraphEdge[]
  prefix: string
  color: string | undefined
  inspection: Inspection | null
  direction: Direction
  depth: Depth
  isolate: boolean
  onDirection: (direction: Direction) => void
  onDepth: (depth: Depth) => void
  onIsolate: (isolate: boolean) => void
  onSelect: (cyId: string) => void
  onOpenPackage: (name: string) => void
  onClose: () => void
  /** The repository URL or folder, for "Open on GitHub" */
  location: string | undefined
  onAsk: (question: string) => void
}

function DetailCard(props: CardProps) {
  const { item, model, edges, prefix, color, inspection, onSelect, onOpenPackage, onClose, location, onAsk } = props
  const { node } = item
  const isPackage = node.kind === 'package'
  const nameOf = (raw: string) => {
    const other = model.items.get(model.cyIdOf(raw))?.node
    return !other ? raw : other.kind === 'package' ? shortPackage(other.id, prefix) : typeLabel(other)
  }

  return (
    <aside className="graph-card" aria-label="Details">
      <header>
        <div className="graph-card-title">
          <span className="kind-badge">{node.kind}</span>
          <h3 title={node.id || '(default package)'}>{isPackage ? shortPackage(node.id, prefix) : typeLabel(node)}</h3>
        </div>
        <button className="icon-button" onClick={onClose} title="Close">
          <CloseIcon />
        </button>
      </header>

      <p className="graph-card-meta">
        {!isPackage && (
          <>
            <span className="legend-dot" style={{ background: color }} /> {shortPackage(node.packageName, prefix)}
            <br />
            <code>
              {node.path}:{node.startLine}–{node.endLine}
            </code>
            <br />
          </>
        )}
        {isPackage
          ? `${node.size} ${node.size === 1 ? 'type' : 'types'}`
          : `${node.size} ${node.size === 1 ? 'method' : 'methods'}${node.test ? ' · test' : ''}`}
      </p>

      {isPackage && !item.group && (
        <button className="ghost-button" onClick={() => onOpenPackage(node.id)}>
          Show its classes →
        </button>
      )}

      <AskActions item={item} model={model} edges={edges} prefix={prefix} location={location} nameOf={nameOf} onAsk={onAsk} />

      {item.group ? (
        <GroupMembers item={item} model={model} onSelect={onSelect} />
      ) : (
        inspection && (
          <>
            <InspectControls {...props} inspection={inspection} nameOf={nameOf} />
            <EdgeList
              title={isPackage ? 'Depends on' : 'Uses'}
              edges={edges.filter((e) => e.from === item.raw)}
              end="to"
              nameOf={nameOf}
              onSelect={(raw) => onSelect(model.cyIdOf(raw))}
            />
            <EdgeList
              title="Used by"
              edges={edges.filter((e) => e.to === item.raw)}
              end="from"
              nameOf={nameOf}
              onSelect={(raw) => onSelect(model.cyIdOf(raw))}
            />
          </>
        )
      )}
    </aside>
  )
}

/**
 * Questions for the chat, built from what the graph knows. The names of the classes that use a type are part of
 * the usage question, so retrieval finds those classes and not only the type itself.
 */
function AskActions({
  item,
  model,
  edges,
  prefix,
  location,
  nameOf,
  onAsk,
}: {
  item: Item
  model: Model
  edges: GraphEdge[]
  prefix: string
  location: string | undefined
  nameOf: (raw: string) => string
  onAsk: (question: string) => void
}) {
  const { node } = item
  const isPackage = node.kind === 'package'
  const url = !isPackage && location && node.path ? fileUrl(location, node.path, node.startLine, node.endLine) : null

  let explain: string
  let usage: string | null = null
  if (isPackage) {
    const members = [...model.items.values()]
      .filter((i) => !i.group && i.node.kind !== 'package' && i.node.packageName === node.id)
      .map((i) => typeLabel(i.node))
    // In package mode the types are not loaded, so the question names the package only
    const contents = members.length > 0 ? ` It contains ${listOf(members, 6)}.` : ''
    explain = `What is the ${shortPackage(node.id, prefix)} package responsible for?${contents}`
  } else {
    const name = typeLabel(node)
    explain = `What does the ${node.kind} ${name} do, and what are its main responsibilities?`
    const users = [...new Set(edges.filter((e) => e.to === item.raw).map((e) => nameOf(e.from)))]
    if (users.length > 0) usage = `How do ${listOf(users, 4)} use ${name}?`
  }

  return (
    <div className="graph-card-actions">
      <button className="ghost-button" onClick={() => onAsk(explain)} title={explain}>
        <ChatIcon /> Explain this {isPackage ? 'package' : node.kind}
      </button>
      {usage && (
        <button className="ghost-button" onClick={() => onAsk(usage)} title={usage}>
          <ChatIcon /> How is it used?
        </button>
      )}
      {url && (
        <a className="ghost-button" href={url} target="_blank" rel="noreferrer">
          Open on {url.includes('github.com') ? 'GitHub' : 'GitLab'} <ExternalIcon />
        </a>
      )}
    </div>
  )
}

/** The innermost type whose lines contain the line (a nested class wins over its outer class), else the first. */
function typeAt(types: GraphNode[], line: number | null): GraphNode | undefined {
  const containing = line === null ? [] : types.filter((t) => (t.startLine ?? 0) <= line && line <= (t.endLine ?? 0))
  return containing.sort((a, b) => (b.startLine ?? 0) - (a.startLine ?? 0))[0] ?? types[0]
}

/** "A, B and C", or "A, B, C and 3 more" */
function listOf(names: string[], max: number): string {
  const shown = names.slice(0, max)
  const rest = names.length - shown.length
  if (rest > 0) return `${shown.join(', ')} and ${rest} more`
  return shown.length > 1 ? `${shown.slice(0, -1).join(', ')} and ${shown[shown.length - 1]}` : shown[0]
}

const DIRECTIONS: { value: Direction; label: string }[] = [
  { value: 'out', label: 'Uses' },
  { value: 'in', label: 'Used by' },
  { value: 'both', label: 'Both' },
]

const DEPTHS: { value: Depth; label: string }[] = [
  { value: 1, label: '1' },
  { value: 2, label: '2' },
  { value: 'all', label: 'All' },
]

function InspectControls({
  model,
  inspection,
  direction,
  depth,
  isolate,
  onDirection,
  onDepth,
  onIsolate,
  onSelect,
  nameOf,
}: CardProps & { inspection: Inspection; nameOf: (raw: string) => string }) {
  return (
    <section className="graph-card-section inspect">
      <span className="section-label">Dependencies</span>
      <div className="inspect-row">
        <div className="segmented small" role="radiogroup" aria-label="Direction">
          {DIRECTIONS.map((d) => (
            <button
              key={d.value}
              role="radio"
              aria-checked={direction === d.value}
              className={direction === d.value ? 'active' : ''}
              onClick={() => onDirection(d.value)}
            >
              {d.label}
            </button>
          ))}
        </div>
        <div className="segmented small" role="radiogroup" aria-label="Depth" title="How many steps away">
          {DEPTHS.map((d) => (
            <button
              key={d.label}
              role="radio"
              aria-checked={depth === d.value}
              className={depth === d.value ? 'active' : ''}
              onClick={() => onDepth(d.value)}
            >
              {d.label}
            </button>
          ))}
        </div>
      </div>
      <label className="chip">
        <input type="checkbox" checked={isolate} onChange={(e) => onIsolate(e.target.checked)} />
        hide everything else
      </label>
      <p className="inspect-summary">
        Uses <strong>{inspection.usesDirect}</strong> directly, <strong>{inspection.usesTotal}</strong> in total
        <br />
        Used by <strong>{inspection.usedByDirect}</strong> directly, <strong>{inspection.usedByTotal}</strong> in total
      </p>
      {inspection.cycle.length > 0 && (
        <div className="cycle-warning">
          <strong>Dependency cycle</strong> with{' '}
          {inspection.cycle.map((raw, i) => (
            <span key={raw}>
              {i > 0 && ', '}
              <button onClick={() => onSelect(model.cyIdOf(raw))}>{nameOf(raw)}</button>
            </span>
          ))}
        </div>
      )}
    </section>
  )
}

function GroupMembers({ item, model, onSelect }: { item: Item; model: Model; onSelect: (cyId: string) => void }) {
  const members = [...model.items.values()].filter((i) => !i.group && i.node.packageName === item.raw)
  return (
    <section className="graph-card-section">
      <span className="section-label">Types ({members.length})</span>
      <ul>
        {members.map((m) => (
          <li key={m.cyId}>
            <button onClick={() => onSelect(m.cyId)}>
              <span className="edge-target">{typeLabel(m.node)}</span>
              <span className="edge-weight">{m.node.kind}</span>
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}

function EdgeList({
  title,
  edges,
  end,
  nameOf,
  onSelect,
}: {
  title: string
  edges: GraphEdge[]
  end: 'from' | 'to'
  nameOf: (raw: string) => string
  onSelect: (raw: string) => void
}) {
  if (edges.length === 0) return null
  const sorted = [...edges].sort((a, b) => b.weight - a.weight)
  return (
    <section className="graph-card-section">
      <span className="section-label">
        {title} ({edges.length})
      </span>
      <ul>
        {sorted.map((edge) => (
          <li key={`${edge.from}|${edge.to}|${edge.kind}`}>
            <button onClick={() => onSelect(edge[end])} title={edge[end] || '(default package)'}>
              <span className="edge-target">{nameOf(edge[end])}</span>
              {(edge.kind === 'extends' || edge.kind === 'implements') && <span className="edge-kind">{edge.kind}</span>}
              {edge.weight > 1 && <span className="edge-weight">×{edge.weight}</span>}
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}

function stylesheet(): StylesheetJson {
  const css = getComputedStyle(document.documentElement)
  const token = (name: string) => css.getPropertyValue(name).trim()
  const accent = token('--accent')
  const highlight = token('--accent-2')
  const muted = token('--muted')
  const text = token('--text')
  const bg = token('--bg')
  const warn = token('--warn')

  return [
    {
      selector: 'node',
      style: {
        shape: 'round-rectangle',
        'background-color': 'data(color)',
        'background-opacity': 0.22,
        'border-width': 2,
        'border-color': 'data(color)',
        label: 'data(label)',
        color: text,
        'font-family': 'Inter, system-ui, sans-serif',
        'font-size': 11,
        'min-zoomed-font-size': 7,
        'text-valign': 'bottom',
        'text-margin-y': 4,
        'text-wrap': 'wrap',
        'text-max-width': '160px',
        'text-background-color': bg,
        'text-background-opacity': 0.75,
        'text-background-padding': '2px',
        'text-background-shape': 'roundrectangle',
        'transition-property': 'opacity',
        'transition-duration': 150,
      },
    },
    // Package boxes in grouped mode take their size from their children
    { selector: 'node[w]', style: { width: 'data(w)', height: 'data(w)' } },
    { selector: 'node[kind="package"]', style: { 'font-size': 12, 'font-weight': 600 } },
    { selector: 'node[kind="interface"]', style: { shape: 'ellipse' } },
    { selector: 'node[kind="enum"]', style: { shape: 'round-hexagon' } },
    { selector: 'node[kind="record"]', style: { shape: 'round-diamond' } },
    { selector: 'node[kind="annotation"]', style: { shape: 'round-tag' } },
    // A file without classes: a script, a React component, a set of functions
    { selector: 'node[kind="module"]', style: { shape: 'cut-rectangle' } },
    {
      selector: 'node[kind="group"]',
      style: {
        shape: 'round-rectangle',
        'background-opacity': 0.06,
        'border-width': 1.5,
        'border-style': 'dashed',
        'text-valign': 'top',
        'text-margin-y': -4,
        'font-size': 13,
        'font-weight': 600,
        padding: '18px',
      },
    },
    { selector: 'node.test', style: { 'border-style': 'dotted', 'border-color': warn } },
    {
      selector: 'node.match',
      style: { 'border-width': 3, 'border-color': highlight, 'underlay-color': highlight, 'underlay-opacity': 0.2, 'underlay-padding': 5 },
    },
    {
      selector: 'node.selected',
      style: {
        'border-width': 4,
        'border-color': highlight,
        'underlay-color': highlight,
        'underlay-opacity': 0.25,
        'underlay-padding': 7,
        'font-weight': 700,
      },
    },
    {
      selector: 'edge',
      style: {
        width: 'data(w)',
        'curve-style': 'bezier',
        'line-color': muted,
        'target-arrow-color': muted,
        'target-arrow-shape': 'triangle',
        'arrow-scale': 0.9,
        opacity: 0.45,
        'transition-property': 'opacity',
        'transition-duration': 150,
      },
    },
    {
      selector: 'edge[kind="extends"]',
      style: { 'line-color': accent, 'target-arrow-color': accent, 'target-arrow-fill': 'hollow', 'arrow-scale': 1.3, opacity: 0.85 },
    },
    {
      selector: 'edge[kind="implements"]',
      style: {
        'line-color': accent,
        'target-arrow-color': accent,
        'line-style': 'dashed',
        'target-arrow-fill': 'hollow',
        'arrow-scale': 1.3,
        opacity: 0.85,
      },
    },
    // A selected package box only gets an outline; a filled underlay would cover the whole package
    { selector: 'node[kind="group"].selected', style: { 'underlay-opacity': 0, 'border-width': 3, 'border-style': 'solid' } },
    { selector: 'edge.highlight', style: { 'line-color': highlight, 'target-arrow-color': highlight, opacity: 1 } },
    { selector: '.faded', style: { opacity: 0.1 } },
    { selector: '.isolated-out, .kind-hidden', style: { display: 'none' } },
  ]
}
