import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react'
import { createPortal } from 'react-dom'
import cytoscape, { type Core, type ElementDefinition, type StylesheetJson } from 'cytoscape'
import elk from 'cytoscape-elk'
import fcose from 'cytoscape-fcose'
import { api, type GraphEdge, type GraphMode, type GraphNode, type GraphView, type RepoSource } from '../api'
import {
  adjacency,
  bulletLetter,
  categorize,
  categoryOf,
  commonPrefix,
  folderBoxes,
  inkOn,
  inspect,
  shortPackage,
  typeLabel,
  type Categories,
  type Depth,
  type Direction,
  type Inspection,
} from '../graphModel'
import { fileUrl } from '../format'
import { useLineMap } from '../lines'
import { InkBullet } from './Bullet'
import { ChatIcon, CloseIcon, ExternalIcon, FitIcon, LockIcon, ResetIcon, SearchIcon, UnlockIcon } from './icons'

cytoscape.use(fcose)
cytoscape.use(elk)

/** classes: every type; grouped: every type inside nested folder boxes; packages: one node per package */
type Mode = 'classes' | 'grouped' | 'packages'
const MODES: { mode: Mode; label: string; title: string }[] = [
  { mode: 'classes', label: 'Classes', title: 'Every class and the references between them, colored by category' },
  { mode: 'grouped', label: 'By folder', title: 'Every class, inside nested boxes that follow the folder structure' },
  { mode: 'packages', label: 'Packages', title: 'One node per package and the dependencies between packages' },
]

/** layered: dependencies flow from top to bottom, always the same picture; free: force-directed */
type Layout = 'layered' | 'free'
const LAYOUTS: { layout: Layout; label: string; title: string }[] = [
  { layout: 'layered', label: 'Layered', title: 'Entry points on top, shared code at the bottom' },
  { layout: 'free', label: 'Free', title: 'Related nodes are pulled together' },
]

type EdgeKind = 'extends' | 'implements' | 'uses'
const EDGE_KINDS: EdgeKind[] = ['extends', 'implements', 'uses']

const MODE_KEY = 'codebase-assistant.graph-mode'
const LAYOUT_KEY = 'codebase-assistant.graph-layout-kind'
const POSITIONS_KEY = 'codebase-assistant.graph-positions'

/** The space inside a folder box around its children: the layout leaves exactly this much, and the box is drawn with it. */
const GROUP_PADDING = 22

/** The layered layout needs seconds beyond this many nodes; the free layout is used instead. */
const LAYERED_MAX_NODES = 700

function initialMode(): Mode {
  try {
    const saved = localStorage.getItem(MODE_KEY)
    if (saved === 'classes' || saved === 'grouped' || saved === 'packages') return saved
  } catch {
    // Blocked storage
  }
  return 'grouped'
}

function initialLayout(): Layout {
  try {
    const saved = localStorage.getItem(LAYOUT_KEY)
    if (saved === 'layered' || saved === 'free') return saved
  } catch {
    // Blocked storage
  }
  return 'layered'
}

type Positions = Record<string, [number, number]>

/** Positions a user moved nodes to, per repository, mode and layout. */
const positionsKey = (sourceId: number | undefined, mode: Mode, layout: Layout) =>
  `${POSITIONS_KEY}:${sourceId}:${mode}:${layout}`

function loadPositions(key: string): Positions | null {
  try {
    const text = localStorage.getItem(key)
    return text ? (JSON.parse(text) as Positions) : null
  } catch {
    return null
  }
}

function savePositions(key: string, positions: Positions | null) {
  try {
    if (positions) localStorage.setItem(key, JSON.stringify(positions))
    else localStorage.removeItem(key)
  } catch {
    // Not critical: the layout is just not remembered
  }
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
  /** The place in the top band for the repository name */
  bandSlot: HTMLElement | null
  focusRequest: GraphFocus | null
  onFocusHandled: () => void
  /** A folder category to highlight, e.g. picked from the chat's list of lines */
  lineRequest: { name: string; key: number } | null
  /** Asks a question about the selected class or package in the chat */
  onAsk: (question: string) => void
  /** Reloads the repositories, e.g. after a graph rebuild changed when the graph was built */
  onSourcesChanged: () => void
}

/**
 * The code graph of one repository. A selected class (or package) can be inspected: what it uses and what uses it,
 * one or two steps away or transitively, optionally with everything else hidden, and any cycle it is part of.
 */
export default function GraphPanel({
  source,
  theme,
  bandSlot,
  focusRequest,
  onFocusHandled,
  lineRequest,
  onAsk,
  onSourcesChanged,
}: Props) {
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
  const [legendPackage, setLegendPackage] = useState<string | null>(null) // the category highlighted from the legend
  const [layoutChoice, setLayoutChoice] = useState<Layout>(initialLayout)
  /**
   * The folder boxes only make sense in the layered picture (a force layout lets them overlap), and a flat graph of
   * every class is a tangle when layered: only the package overview offers the choice.
   */
  const layout: Layout = mode === 'grouped' ? 'layered' : mode === 'classes' ? 'free' : layoutChoice
  /** Locked (false): nodes cannot be moved by accident. Unlocked: they can be dragged, and the positions are kept. */
  const [editMode, setEditMode] = useState(false)
  const [layoutRevision, setLayoutRevision] = useState(0) // bumped by "Reset layout"
  const container = useRef<HTMLDivElement>(null)
  const cy = useRef<Core | null>(null)
  /** Selected and zoomed to once the next layout is done (e.g. a package opened from the package view) */
  const pendingFocus = useRef<string | null>(null)
  /** Node positions before "hide everything else", restored afterwards */
  const savedPositions = useRef<Map<string, cytoscape.Position> | null>(null)
  /** No hover highlight while a node or a legend entry is selected: that highlight is the stronger one */
  const hoverBlocked = useRef(false)
  /** Saves the positions of the nodes; replaced whenever the repository, the mode or the layout changes */
  const persistPositions = useRef<() => void>(() => {})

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
  // The colours the categories have next to an answer's sources, so a folder keeps its colour everywhere
  const lineColors = useLineMap(source)?.colors
  const categories = useMemo(() => categorize(packages, prefix, lineColors), [packages, prefix, lineColors])
  /** The zoom level, for the readout */
  const [zoom, setZoom] = useState(1)
  const model = useMemo(() => (view ? buildModel(view, mode, prefix, categories) : null), [view, mode, prefix, categories])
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
    // Dragging the empty background does not pan (that moved the graph by accident): the right or middle mouse
    // button pans. Touch screens have no such button, so they keep the usual drag. Nodes start locked.
    const touch = window.matchMedia('(pointer: coarse)').matches
    const instance = cytoscape({
      container: container.current,
      style: stylesheet(),
      minZoom: 0.05,
      maxZoom: 3,
      userPanningEnabled: touch,
      boxSelectionEnabled: false,
      autoungrabify: true,
    })
    instance.on('tap', 'node', (e) => actions.current.select(e.target.id()))
    instance.on('tap', (e) => e.target === instance && actions.current.select(null))
    instance.on('dbltap', 'node', (e) => actions.current.open(e.target.id()))

    // Hovering a node dims everything that is not connected to it (unless something is selected already)
    instance.on('mouseover', 'node', (e) => {
      if (hoverBlocked.current || e.target.isParent()) return
      const near = e.target.closedNeighborhood()
      instance.elements().not(near).not(near.ancestors()).addClass('dim')
      near.edges().addClass('near')
    })
    instance.on('mouseout', 'node', () => instance.elements().removeClass('dim near'))

    // A node that was dragged (edit mode): remember where everything is, once the dragging stopped
    let persistTimer: number | undefined
    instance.on('dragfree', 'node', () => {
      window.clearTimeout(persistTimer)
      persistTimer = window.setTimeout(() => persistPositions.current(), 300)
    })

    cy.current = instance
    let zoomFrame = 0
    instance.on('zoom', () => {
      cancelAnimationFrame(zoomFrame)
      zoomFrame = requestAnimationFrame(() => setZoom(instance.zoom()))
    })
    if (import.meta.env.DEV) (window as unknown as { __graph?: Core }).__graph = instance // for UI tests
    // Registered on the parent in the capture phase, so it runs before (and instead of) Cytoscape's wheel handler
    const canvas = container.current
    const parent = canvas.parentElement
    const onWheel = (event: WheelEvent) => {
      if (canvas.contains(event.target as Node)) wheelZoom(instance, event, canvas)
    }
    parent?.addEventListener('wheel', onWheel, { capture: true, passive: false })

    // Right (or middle) button drag: pan
    let panning: { x: number; y: number; pointer: number } | null = null
    const onPointerDown = (event: PointerEvent) => {
      if (event.button !== 2 && event.button !== 1) return
      event.preventDefault()
      panning = { x: event.clientX, y: event.clientY, pointer: event.pointerId }
      canvas.setPointerCapture(event.pointerId)
      canvas.classList.add('panning')
    }
    const onPointerMove = (event: PointerEvent) => {
      if (!panning || event.pointerId !== panning.pointer) return
      instance.panBy({ x: event.clientX - panning.x, y: event.clientY - panning.y })
      panning.x = event.clientX
      panning.y = event.clientY
    }
    const onPointerEnd = (event: PointerEvent) => {
      if (!panning || event.pointerId !== panning.pointer) return
      panning = null
      canvas.classList.remove('panning')
    }
    // Leaving the canvas straight from a node does not end the hover in Cytoscape: clear the highlight here too
    const onPointerLeave = () => instance.elements().removeClass('dim near')
    const onMouseDown = (event: MouseEvent) => event.button === 1 && event.preventDefault() // no autoscroll
    const onContextMenu = (event: Event) => event.preventDefault() // the right button belongs to the graph
    canvas.addEventListener('pointerdown', onPointerDown)
    canvas.addEventListener('pointermove', onPointerMove)
    canvas.addEventListener('pointerup', onPointerEnd)
    canvas.addEventListener('pointercancel', onPointerEnd)
    canvas.addEventListener('pointerleave', onPointerLeave)
    canvas.addEventListener('mousedown', onMouseDown)
    canvas.addEventListener('contextmenu', onContextMenu)
    return () => {
      window.clearTimeout(persistTimer)
      cancelAnimationFrame(zoomFrame)
      parent?.removeEventListener('wheel', onWheel, { capture: true })
      canvas.removeEventListener('pointerdown', onPointerDown)
      canvas.removeEventListener('pointermove', onPointerMove)
      canvas.removeEventListener('pointerup', onPointerEnd)
      canvas.removeEventListener('pointercancel', onPointerEnd)
      canvas.removeEventListener('pointerleave', onPointerLeave)
      canvas.removeEventListener('mousedown', onMouseDown)
      canvas.removeEventListener('contextmenu', onContextMenu)
      instance.destroy()
      cy.current = null
    }
  }, [])

  // The lock: a locked graph cannot be rearranged by accident
  useEffect(() => {
    cy.current?.autoungrabify(!editMode)
  }, [editMode])

  useEffect(() => {
    try {
      localStorage.setItem(LAYOUT_KEY, layoutChoice)
    } catch {
      // Not critical
    }
  }, [layoutChoice])

  // Remember the positions of all nodes, but not while only a part of the graph is shown (those are temporary)
  useEffect(() => {
    persistPositions.current = () => {
      const c = cy.current
      if (!c || savedPositions.current) return
      const positions: Positions = {}
      c.nodes()
        .not(':parent')
        .forEach((n) => {
          positions[n.id()] = [Math.round(n.position('x')), Math.round(n.position('y'))]
        })
      savePositions(positionsKey(sourceId, mode, layout), positions)
    }
  }, [sourceId, mode, layout])

  function resetLayout() {
    savePositions(positionsKey(sourceId, mode, layout), null)
    setLayoutRevision((r) => r + 1)
  }

  // Model -> elements + layout. The effects below depend on the elements, so this one must come first.
  useEffect(() => {
    const c = cy.current
    if (!c || !model) return
    savedPositions.current = null
    c.elements().remove()
    c.add(model.elements)
    if (mode === 'grouped') addBundles(c)
    // Straight vertical lines suit the layered picture; the free layout keeps the curved ones
    // Only inside a folder box: between boxes and between loose nodes, straight lines read better than right angles
    const layered = layout === 'layered' && model.nodeCount <= LAYERED_MAX_NODES
    c.edges().not('.bundle').not('.cross').toggleClass('taxi', layered && mode === 'grouped')
    const finish = () => {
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
    }
    // Positions the user arranged win over the automatic layout, as long as they cover every node
    const saved = loadPositions(positionsKey(sourceId, mode, layout))
    const leaves = c.nodes().not(':parent')
    if (saved && leaves.nonempty() && leaves.toArray().every((n) => saved[n.id()])) {
      leaves.positions((n) => ({ x: saved[n.id()][0], y: saved[n.id()][1] }))
      finish()
    } else {
      runLayout(c.elements(), model.nodeCount, mode, layout, finish)
    }
  }, [model, mode, layout, sourceId, layoutRevision])

  useEffect(() => {
    cy.current?.edges().forEach((edge) => {
      edge.toggleClass('kind-hidden', hiddenKinds.has(edge.data('kind')))
    })
  }, [hiddenKinds, model])

  // Selection / inspection: highlight what the selected node reaches, fade (or hide) the rest
  useEffect(() => {
    const c = cy.current
    if (!c || !model) return
    c.batch(() => c.elements().removeClass('faded highlight selected isolated-out dim near'))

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
      const members = c.nodes().filter((n) => n.data('cat') === legendPackage && n.data('kind') !== 'group')
      keep = members.union(members.ancestors()).union(members.edgesWith(members))
    }
    hoverBlocked.current = keep !== null

    const isolating = Boolean(isolate && selectedId && keep)
    if (keep) c.elements().not(keep).addClass(isolating ? 'isolated-out' : 'faded')

    if (isolating && keep) {
      if (!savedPositions.current) {
        savedPositions.current = new Map(c.nodes().map((n) => [n.id(), { ...n.position() }]))
      }
      const shown = keep
      // The detail card covers the right side while a node is selected (it is a bottom sheet on phones)
      const cardWidth = c.width() > 760 ? 324 : 0
      runLayout(shown, shown.nodes().length, mode, layout, () => fitView(c, shown, cardWidth))
    } else if (savedPositions.current) {
      const saved = savedPositions.current
      savedPositions.current = null
      c.nodes()
        .not(':parent')
        .positions((n) => saved.get(n.id()) ?? n.position())
      fitView(c, c.elements())
    }
  }, [model, selectedId, selected, inspection, isolate, legendPackage, mode, layout])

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

  // A line picked in the chat: highlight its folder category, as a click on its legend entry does. Applied while
  // rendering, once per request
  const [handledLine, setHandledLine] = useState<number | null>(null)
  if (lineRequest && lineRequest.key !== handledLine) {
    setHandledLine(lineRequest.key)
    if (mode === 'packages') setMode('grouped')
    setSelectedId(null)
    setIsolate(false)
    setLegendPackage(lineRequest.name)
  }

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
    if (cy.current && node && node.nonempty() && !node.hasClass('isolated-out')) {
      // The node and its neighbours, leaving room for the detail card on the right
      fitView(cy.current, node.closedNeighborhood(), cy.current.width() > 760 ? 324 : 0)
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
  const touchHint = window.matchMedia('(pointer: coarse)').matches

  return (
    <main className="graph">
      {bandSlot &&
        createPortal(
          <div className="scope">
            <span className="scope-label">Map of</span>
            {source ? (
              <>
                <InkBullet>{bulletLetter(source.name)}</InkBullet>
                <span className="scope-name">{source.name}</span>
              </>
            ) : (
              <span className="scope-name">no repository</span>
            )}
          </div>,
          bandSlot,
        )}

      <div className="graph-body">
        <div className={`graph-canvas${editMode ? ' editable' : ''}`} ref={container} />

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
            {hasGraph && mode === 'packages' && (
              <div className="segmented" role="radiogroup" aria-label="Layout">
                {LAYOUTS.map((l) => (
                  <button
                    key={l.layout}
                    role="radio"
                    aria-checked={layoutChoice === l.layout}
                    className={layoutChoice === l.layout ? 'active' : ''}
                    title={l.title}
                    onClick={() => setLayoutChoice(l.layout)}
                  >
                    {l.label}
                  </button>
                ))}
              </div>
            )}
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
            {hasGraph && (
              <button
                className={`icon-button lock${editMode ? ' unlocked' : ''}`}
                aria-pressed={editMode}
                onClick={() => setEditMode((on) => !on)}
                title={editMode ? 'Edit mode: drag nodes to arrange them. Click to lock' : 'Locked: nodes stay where they are. Click to edit'}
              >
                {editMode ? <UnlockIcon /> : <LockIcon />}
              </button>
            )}
            {hasGraph && editMode && (
              <button className="icon-button" onClick={resetLayout} title="Reset to the automatic layout">
                <ResetIcon />
              </button>
            )}
          </div>
        )}

        {hasGraph && typeMode && categories.groups.length > 1 && !selected && (
          <div className="graph-legend" aria-label="Categories">
            {categories.groups.map((group) => (
              <button
                key={group.name}
                className={legendPackage === group.name ? 'active' : ''}
                onClick={() => setLegendPackage((current) => (current === group.name ? null : group.name))}
                title={`${group.name}: ${group.count} ${group.count === 1 ? 'type' : 'types'}`}
              >
                <span className="bullet small" style={{ background: group.color, color: inkOn(group.color) }}>
                  {bulletLetter(group.name)}
                </span>
                <span className="legend-name">{group.name}</span>
                <span className="legend-count">{group.count}</span>
              </button>
            ))}
          </div>
        )}

        {view && hasGraph && (
          <p className="graph-readout" aria-live="off">
            <span>
              <strong>{view.nodes.length}</strong> {typeMode ? 'types' : 'packages'}
            </span>
            <span>
              <strong>{view.edges.length}</strong> {typeMode ? 'references' : 'dependencies'}
            </span>
            {typeMode && categories.groups.length > 0 && (
              <span>
                <strong>{categories.groups.length}</strong> {categories.groups.length === 1 ? 'line' : 'lines'}
              </span>
            )}
            {selected && inspection && (
              <span>
                depth <strong>{depth}</strong>
              </span>
            )}
            <span>
              zoom <strong>{Math.round(zoom * 100)}%</strong>
            </span>
          </p>
        )}

        {hasGraph && !selected && (
          <p className="graph-hint">
            {typeMode
              ? 'Click a class to inspect its dependencies · double-click to show only them'
              : 'Click a package to inspect it · double-click to see its classes'}
            {' · '}
            {touchHint ? 'drag to pan' : 'right-drag to pan'} · scroll to zoom
          </p>
        )}

        <EmptyState
          source={source}
          view={view}
          loading={loading}
          error={error}
          working={working}
          onRebuilt={() => {
            setRevision((r) => r + 1)
            onSourcesChanged()
          }}
        />

        {selected && model && (
          <DetailCard
            item={selected}
            model={model}
            edges={view?.edges ?? []}
            prefix={prefix}
            color={categories.colorOf(selected.node.packageName)}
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

function buildModel(view: GraphView, mode: Mode, prefix: string, categories: Categories): Model {
  const items = new Map<string, Item>()
  const elements: ElementDefinition[] = []
  const packageMode = mode === 'packages'
  const cyIdOf = packageMode ? packageId : typeId

  if (mode === 'grouped') {
    // One box per folder, inside the box of the folder above it
    const counts = new Map<string, number>()
    view.nodes.forEach((n) => counts.set(n.packageName, (counts.get(n.packageName) ?? 0) + 1))
    for (const box of folderBoxes(counts, prefix).values()) {
      const id = packageId(box.name)
      const node: GraphNode = { id: box.name, label: box.label, kind: 'package', packageName: box.name, path: null, startLine: null, endLine: null, size: box.count, test: false }
      items.set(id, { cyId: id, raw: box.name, node, group: true })
      const data: Record<string, unknown> = {
        id,
        kind: 'group',
        label: box.label,
        pkg: box.name,
        cat: categories.groupOf(box.name),
        depth: box.depth,
        color: categories.colorOf(box.name),
        search: box.label.toLowerCase(),
      }
      if (box.parent !== null) data.parent = packageId(box.parent)
      elements.push({ group: 'nodes', data })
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
      cat: categories.groupOf(n.packageName),
      color: categories.colorOf(n.packageName),
      w: packageMode ? 34 + 12 * Math.sqrt(n.size) : 18 + 5 * Math.sqrt(n.size),
    }
    if (mode === 'grouped') data.parent = packageId(n.packageName)
    elements.push({ group: 'nodes', data, classes: n.test ? 'test' : '' })
  }

  const packageOf = new Map(view.nodes.map((n) => [n.id, n.packageName]))
  for (const e of view.edges) {
    // A line between two categories is only background until the node is hovered or selected
    const cross =
      mode === 'grouped' && categoryOf(packageOf.get(e.from) ?? '', prefix) !== categoryOf(packageOf.get(e.to) ?? '', prefix)
    elements.push({
      group: 'edges',
      classes: cross ? 'cross' : '',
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

/**
 * One arrow from category box to category box for all the references between them. The references themselves are
 * drawn faintly (and fully on hover or selection): hundreds of lines between boxes only make the picture noisy.
 */
function addBundles(c: Core) {
  const topBox = (n: cytoscape.NodeSingular) => n.ancestors().filter((a) => a.parent().empty()).first().id() || null
  const bundles = new Map<string, { source: string; target: string; count: number }>()
  c.edges().forEach((edge) => {
    const source = topBox(edge.source())
    const target = topBox(edge.target())
    if (!source || !target || source === target) return
    const key = `${source}|${target}`
    const bundle = bundles.get(key)
    if (bundle) bundle.count++
    else bundles.set(key, { source, target, count: 1 })
  })
  c.add(
    [...bundles].map(([key, { source, target, count }]) => ({
      group: 'edges' as const,
      // The color of the box it leaves, so that the flows can be followed
      data: { id: `bundle:${key}`, source, target, count, w: Math.min(3 + Math.log2(count), 8), color: c.getElementById(source).data('color') },
      classes: 'bundle',
    })),
  )
}

function runLayout(eles: cytoscape.Collection, nodeCount: number, mode: Mode, kind: Layout, done: () => void) {
  if (kind === 'layered' && nodeCount <= LAYERED_MAX_NODES) {
    // The folder boxes are laid out level by level, so a box must know which other boxes it depends on
    const lifted = liftEdges(eles)
    const layout = eles.union(lifted).layout(layeredOptions(mode))
    layout.one('layoutstop', () => {
      lifted.remove() // only the layout needed them
      done()
    })
    layout.run()
    return
  }
  // The force layout does not handle lines between boxes; the arrows between them are drawn afterwards
  const layout = eles.not('.bundle').layout(freeOptions(eles, nodeCount, mode))
  layout.one('layoutstop', done)
  layout.run()
}

/**
 * Edge lifting: a dependency between two types in different folder boxes becomes, for the layout, a dependency
 * between the two boxes that are siblings below their closest common box. That way every level of the folder
 * hierarchy is layered by what depends on what, instead of the boxes being packed side by side. The lifted edges
 * are invisible and are removed after the layout.
 */
function liftEdges(eles: cytoscape.Collection): cytoscape.Collection {
  const c = (eles as unknown as { cy: () => Core }).cy() // present at runtime, missing from the typings
  const path =(n: cytoscape.NodeSingular) => [...n.ancestors().toArray().reverse(), n] // outermost first
  const bundled = new Set(eles.edges('.bundle').map((e) => `${e.source().id()}|${e.target().id()}`))
  const lifted = new Map<string, { source: string; target: string }>()
  eles.edges().forEach((edge) => {
    const from = path(edge.source())
    const to = path(edge.target())
    let k = 0
    while (k < from.length && k < to.length && from[k].id() === to[k].id()) k++
    if (k >= from.length || k >= to.length) return // one contains the other
    const [a, b] = [from[k].id(), to[k].id()]
    if (a !== b && !bundled.has(`${a}|${b}`) && (from[k].isParent() || to[k].isParent())) {
      lifted.set(`${a}|${b}`, { source: a, target: b })
    }
  })
  return c.add(
    [...lifted].map(([key, { source, target }]) => ({ group: 'edges' as const, data: { id: `lift:${key}`, source, target }, classes: 'lifted' })),
  )
}

/**
 * A layered diagram (ELK): entry points on top, what everyone uses at the bottom, the folder boxes around their
 * types. Nothing in it is random, so the same repository always gives the same picture.
 */
function layeredOptions(mode: Mode): cytoscape.LayoutOptions {
  return {
    name: 'elk',
    fit: false, // fitView() does it, leaving room for the toolbar
    animate: false,
    nodeDimensionsIncludeLabels: true,
    elk: {
      algorithm: 'layered',
      'elk.direction': 'DOWN',
      // Every folder box is laid out for itself and then placed as one piece. Laying out all levels at once
      // (INCLUDE_CHILDREN) gave a picture ten times as large and took seconds instead of half a second
      'elk.hierarchyHandling': 'SEPARATE_CHILDREN',
      'elk.separateConnectedComponents': true,
      'elk.aspectRatio': 1.7,
      // Generous enough to absorb the few pixels by which a drawn box differs from the box the layout computed
      'elk.spacing.nodeNode': mode === 'packages' ? 40 : 36,
      'elk.layered.spacing.nodeNodeBetweenLayers': mode === 'packages' ? 70 : 64,
      'elk.spacing.componentComponent': 48,
      'elk.padding': `[top=${GROUP_PADDING},left=${GROUP_PADDING},bottom=${GROUP_PADDING},right=${GROUP_PADDING}]`,
      'elk.layered.considerModelOrder.strategy': 'NODES_AND_EDGES',
    },
  } as cytoscape.LayoutOptions
}

/**
 * Related nodes are pulled together (fCoSE). The start is not random: the nodes are placed on a circle, ordered by
 * category, so that the same repository always gives the same picture and a category starts out together.
 */
function freeOptions(eles: cytoscape.Collection, nodeCount: number, mode: Mode): cytoscape.LayoutOptions {
  const leaves = (eles.nodes().not(':parent') as cytoscape.NodeCollection)
    .toArray()
    .sort((a, b) => String(a.data('cat')).localeCompare(String(b.data('cat'))) || a.id().localeCompare(b.id()))
  const radius = Math.max(220, leaves.length * 9)
  leaves.forEach((n, i) => {
    const angle = (2 * Math.PI * i) / leaves.length
    n.position({ x: radius * Math.cos(angle), y: radius * Math.sin(angle) })
  })
  return {
    name: 'fcose',
    quality: nodeCount > 600 ? 'draft' : 'default',
    animate: false,
    randomize: false,
    fit: false,
    nodeDimensionsIncludeLabels: true,
    nodeRepulsion: () => (mode === 'packages' ? 9000 : 6500),
    idealEdgeLength: () => (mode === 'packages' ? 160 : 90),
    nodeSeparation: 80,
    nestingFactor: 0.6,
    tilingPaddingVertical: 20,
    tilingPaddingHorizontal: 20,
  } as cytoscape.LayoutOptions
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
          <h3 title={node.id || '(default package)'}>{isPackage ? shortPackage(node.id, prefix) : typeLabel(node)}</h3>
        </div>
        <button className="icon-button" onClick={onClose} title="Close">
          <CloseIcon />
        </button>
      </header>

      <p className="graph-card-meta">
        {!isPackage && (
          <>
            {color && (
              <span className="bullet small" style={{ background: color, color: inkOn(color) }} aria-hidden="true">
                {bulletLetter(shortPackage(node.packageName, prefix))}
              </span>
            )}{' '}
            {shortPackage(node.packageName, prefix)}
            <br />
            <code>
              {node.path}:{node.startLine}–{node.endLine}
            </code>
            <br />
          </>
        )}
        {isPackage
          ? `package · ${node.size} ${node.size === 1 ? 'type' : 'types'}`
          : `${node.kind} · ${node.size} ${node.size === 1 ? 'method' : 'methods'}${node.test ? ' · test' : ''}`}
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
  // Ink draws inheritance and highlighted paths; the signal yellow marks selection and search hits
  const accent = token('--text')
  const highlight = token('--highlight')
  const muted = token('--muted')
  const text = token('--text')
  const bg = token('--ground')
  const warn = token('--warn')

  return [
    {
      selector: 'node',
      style: {
        shape: 'round-rectangle',
        // A station: a white stop ringed in its line colour
        'background-color': bg,
        'background-opacity': 1,
        'border-width': 3,
        'border-color': 'data(color)',
        label: 'data(label)',
        color: text,
        'font-family': 'Archivo, system-ui, sans-serif',
        'font-weight': 500,
        // Large enough to stay readable (about 11px on screen) at the zoom a fitted repository usually gets
        'font-size': 14,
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
    { selector: 'node[kind="package"]', style: { 'font-size': 15, 'font-weight': 600 } },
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
        'background-color': 'data(color)',
        'background-opacity': 0.06,
        'border-width': 1.5,
        'border-style': 'dashed',
        'text-valign': 'top',
        'text-halign': 'center',
        // The title sits just above the box, in the gap the layout leaves between the boxes
        'text-margin-y': -4,
        'font-size': 11,
        'font-weight': 600,
        // A patch of ground behind the title, so lines between boxes do not cut through it
        'text-background-color': bg,
        'text-background-opacity': 1,
        'text-background-padding': '3px',
        'text-background-shape': 'rectangle',
        // Cytoscape has one padding for all sides, and it is the same as in the layout (GROUP_PADDING)
        padding: `${GROUP_PADDING}px`,
        // The labels of the children hang inside that padding; counting them again made the boxes larger than the
        // layout planned, so that neighbours overlapped
        'compound-sizing-wrt-labels': 'exclude',
      },
    },
    // The top-level box of a category stands out; the folders inside it get lighter
    {
      selector: 'node[kind="group"][depth=0]',
      style: {
        'background-opacity': 0.09,
        'border-width': 4,
        'border-style': 'solid',
        // Large, so the category stays readable when the whole graph is in view
        'font-size': 26,
        'font-weight': 800,
        'text-transform': 'uppercase',
        'min-zoomed-font-size': 0,
        'text-margin-y': -8,
      },
    },
    { selector: 'node[kind="group"][depth=1]', style: { 'font-size': 15, 'min-zoomed-font-size': 0, 'text-margin-y': -6 } },
    { selector: 'node[kind="group"][depth>=2]', style: { 'background-opacity': 0.03, 'border-width': 1, 'font-size': 12 } },
    { selector: 'node.test', style: { 'border-style': 'dotted', 'border-color': warn } },
    {
      selector: 'node.match',
      style: { 'border-width': 3, 'border-color': text, 'underlay-color': highlight, 'underlay-opacity': 0.7, 'underlay-padding': 6 },
    },
    {
      selector: 'node.selected',
      style: {
        'border-width': 4,
        'border-color': text,
        'underlay-color': highlight,
        'underlay-opacity': 0.85,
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
        opacity: 0.32,
        'transition-property': 'opacity',
        'transition-duration': 150,
      },
    },
    // References between categories are drawn as one arrow per pair of boxes (below); the single references only show
    // when a node is hovered or selected. Inheritance (further below) and the highlights stay strong
    { selector: 'edge.cross', style: { opacity: 0 } },
    {
      selector: 'edge.bundle',
      style: {
        width: 'data(w)',
        'curve-style': 'bezier',
        'line-color': 'data(color)',
        'target-arrow-color': 'data(color)',
        'arrow-scale': 1.3,
        opacity: 0.8,
        'z-compound-depth': 'top',
      },
    },
    // The layered layout runs the lines straight down, with a turn near the target, like a diagram
    { selector: 'edge.taxi', style: { 'curve-style': 'taxi', 'taxi-direction': 'vertical', 'taxi-turn': 24, 'taxi-turn-min-distance': 10 } },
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
    { selector: 'edge.highlight', style: { 'line-color': text, 'target-arrow-color': text, width: 2.5, opacity: 1 } },
    { selector: '.faded', style: { opacity: 0.1 } },
    // Hover: what is not connected to the node recedes, its own lines stand out
    { selector: '.dim', style: { opacity: 0.12 } },
    { selector: 'edge.near', style: { 'line-color': accent, 'target-arrow-color': accent, opacity: 0.95 } },
    { selector: '.isolated-out, .kind-hidden', style: { display: 'none' } },
  ]
}
