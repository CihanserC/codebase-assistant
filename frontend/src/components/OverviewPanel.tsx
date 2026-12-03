import { Fragment, useEffect, useMemo, useRef, useState } from 'react'
import type { Core } from 'cytoscape'
import cytoscape from '../cytoscapeSetup'
import {
  api,
  architecture,
  calls,
  getOverview,
  type ArchitectureView,
  type CallStep,
  type Impact,
  type MethodRef,
  type ChainStep,
  type Overview,
  type OverviewView,
  type RepoSource,
  type TypeMetrics,
} from '../api'
import { timeAgo } from '../format'
import { useLineMap, type LineMap } from '../lines'
import { LineBullet } from './Bullet'
import { FileRef } from './FileRef'
import { Hotspots } from './Hotspots'
import { PackageSummaries } from './PackageSummaries'
import { ChatIcon, ChevronIcon, RefreshIcon, SearchIcon } from './icons'

interface Props {
  source: RepoSource | undefined
  theme: 'light' | 'dark'
  /** Asks a question about something on the page in the chat */
  onAsk: (question: string) => void
  onSourcesChanged: () => void
}

type Entity = Overview['entities'][number]

/** The languages the call graph reads (see JavaCallExtractor, TextCallExtractor and TreeSitter) */
const CALL_GRAPH_LANGUAGES = new Set([
  'Java',
  'Kotlin',
  'C#',
  'TypeScript',
  'JavaScript',
  'Python',
  'Go',
  'Rust',
  'PHP',
  'Ruby',
  'Swift',
])

const hasCallGraph = (overview: Overview) => overview.languages.some((l) => CALL_GRAPH_LANGUAGES.has(l.name))

/**
 * What a repository is made of, at a glance: its stack, where it starts, its HTTP endpoints, its data model and
 * the structure of its code graph. Everything here is read from the files, without a model.
 */
export default function OverviewPanel({ source, theme, onAsk, onSourcesChanged }: Props) {
  const key = source ? `${source.id}|${source.indexedAt}|${source.graphBuiltAt}` : null
  const [result, setResult] = useState<{ key: string; view: OverviewView | null; error: string | null } | null>(null)
  const [revision, setRevision] = useState(0)

  useEffect(() => {
    if (!source || !key) return
    let cancelled = false
    getOverview(source.id)
      .then((view) => !cancelled && setResult({ key, view, error: null }))
      .catch((e: Error) => !cancelled && setResult({ key, view: null, error: e.message }))
    return () => {
      cancelled = true
    }
    // revision reloads after a rebuild
  }, [key, source, revision])

  const current = result && result.key === key ? result : null

  if (!source) return <Empty title="Pick a repository" text="The overview shows one repository at a time." />
  if (!current) return <Empty title="Reading the repository…" />
  if (current.error) return <Empty title="Could not load the overview" text={current.error} />
  const view = current.view!

  return (
    <main className="overview">
      <header className="overview-head">
        <div>
          <span className="section-label">Overview</span>
          <h2>{source.name}</h2>
          {current.view?.builtAt && <span className="muted-note">Read from the files {timeAgo(current.view.builtAt)}</span>}
        </div>
        <button className="ghost-button" onClick={() => onAsk('What are the main components of this project and how do they fit together?')}>
          <ChatIcon /> Explain the architecture
        </button>
      </header>

      {view.overview ? (
        <>
          <Stack overview={view.overview} />
          {view.metrics.types > 0 && <PackageSummaries source={source} onAsk={onAsk} />}
          <EntryPoints overview={view.overview} source={source} />
          <Endpoints overview={view.overview} chains={view.chains ?? []} source={source} onAsk={onAsk} />
          <DataModel overview={view.overview} source={source} theme={theme} onAsk={onAsk} />
        </>
      ) : (
        <Rebuild
          source={source}
          onDone={() => {
            onSourcesChanged()
            setRevision((r) => r + 1)
          }}
        />
      )}
      {view.overview && hasCallGraph(view.overview) && <Calls source={source} onAsk={onAsk} />}
      {view.metrics.types > 0 && <ArchitectureRules source={source} onAsk={onAsk} />}
      <Hotspots source={source} onAsk={onAsk} />
      <Structure view={view} source={source} onAsk={onAsk} />
    </main>
  )
}

function Empty({ title, text }: { title: string; text?: string }) {
  return (
    <main className="overview">
      <div className="graph-empty">
        <h2>{title}</h2>
        {text && <p>{text}</p>}
      </div>
    </main>
  )
}

function Rebuild({ source, onDone }: { source: RepoSource; onDone: () => void }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const working = source.status === 'INDEXING' || source.status === 'PENDING'
  return (
    <section className="overview-section">
      <h3>No overview yet</h3>
      <p className="muted-note">
        This repository was indexed before overviews existed. Reading it again takes a few seconds and keeps the index.
      </p>
      <button
        className="ghost-button"
        disabled={busy || working}
        onClick={async () => {
          setBusy(true)
          setError(null)
          try {
            await api.rebuildGraph(source.id)
            onDone()
          } catch (e) {
            setError((e as Error).message)
          } finally {
            setBusy(false)
          }
        }}
      >
        <RefreshIcon /> {busy ? 'Reading…' : 'Read the repository'}
      </button>
      {error && <p className="error">{error}</p>}
    </section>
  )
}

function Stack({ overview }: { overview: Overview }) {
  const total = overview.languages.reduce((sum, l) => sum + l.lines, 0)
  const shown = overview.languages.filter((l) => l.lines / Math.max(total, 1) >= 0.005).slice(0, 10)
  return (
    <section className="overview-section">
      <h3>Stack</h3>
      {total > 0 && (
        <>
          <div className="lang-bar" role="img" aria-label="Lines per language">
            {shown.map((l, i) => (
              <span key={l.name} style={{ flexGrow: l.lines, background: `var(--line-${LANGUAGE_LINES[i % LANGUAGE_LINES.length]})` }} />
            ))}
          </div>
          <ul className="lang-legend">
            {shown.map((l, i) => (
              <li key={l.name}>
                <span className="swatch" style={{ background: `var(--line-${LANGUAGE_LINES[i % LANGUAGE_LINES.length]})` }} />
                {l.name} <span className="muted-note">{Math.round((l.lines / total) * 100)}% · {l.files} files</span>
              </li>
            ))}
          </ul>
        </>
      )}
      <div className="chip-rows">
        {overview.frameworks.length > 0 && (
          <div>
            <span className="section-label">Frameworks and libraries</span>
            <div className="chips">
              {overview.frameworks.map((f) => (
                <span key={f} className="chip">
                  {f}
                </span>
              ))}
            </div>
          </div>
        )}
        {overview.infrastructure.length > 0 && (
          <div>
            <span className="section-label">Infrastructure</span>
            <div className="chips">
              {overview.infrastructure.map((f) => (
                <span key={f} className="chip outline">
                  {f}
                </span>
              ))}
            </div>
          </div>
        )}
        {overview.buildFiles.length > 0 && (
          <div>
            <span className="section-label">Build files</span>
            <div className="chips">
              {overview.buildFiles.map((b) => (
                <span key={b.path} className="chip outline" title={`${b.dependencies.length} dependencies`}>
                  {b.path} <span className="muted-note">{b.ecosystem}</span>
                </span>
              ))}
            </div>
          </div>
        )}
      </div>
    </section>
  )
}

const LANGUAGE_LINES = ['blue', 'orange', 'green', 'purple', 'red', 'cyan', 'brown', 'lime', 'magenta', 'slate']

function EntryPoints({ overview, source }: { overview: Overview; source: RepoSource }) {
  if (overview.entryPoints.length === 0) return null
  return (
    <section className="overview-section">
      <h3>
        Entry points <span className="sources-count">{overview.entryPoints.length}</span>
      </h3>
      <ul className="plain-list">
        {overview.entryPoints.map((e, i) => (
          <li key={i}>
            <span className="match-badge">{e.kind}</span> <strong>{e.name}</strong>{' '}
            <FileRef source={source} path={e.path} line={e.line} />
          </li>
        ))}
      </ul>
    </section>
  )
}

function Endpoints({
  overview,
  chains,
  source,
  onAsk,
}: {
  overview: Overview
  chains: (ChainStep | null)[]
  source: RepoSource
  onAsk: (q: string) => void
}) {
  const [query, setQuery] = useState('')
  // Indexes into overview.endpoints, so a row stays open while the filter changes
  const [open, setOpen] = useState<ReadonlySet<number>>(new Set())
  const lineMap = useLineMap(source)
  // Method by method where the call graph has the handler (Java); the type-level chain elsewhere
  const withRoutes = hasCallGraph(overview) && overview.endpoints.length > 0
  const routesKey = `${source.id}|${source.graphBuiltAt}`
  const [methodRoutes, setMethodRoutes] = useState<{ key: string; routes: (CallStep | null)[] } | null>(null)
  useEffect(() => {
    if (!withRoutes) return
    let cancelled = false
    calls
      .routes(source.id)
      .then((routes) => !cancelled && setMethodRoutes({ key: routesKey, routes }))
      .catch(() => !cancelled && setMethodRoutes({ key: routesKey, routes: [] }))
    return () => {
      cancelled = true
    }
  }, [withRoutes, routesKey, source.id])
  const entityNames = useMemo(() => new Set(overview.entities.map((e) => e.name)), [overview.entities])
  if (overview.endpoints.length === 0) return null
  const currentRoutes = methodRoutes?.key === routesKey ? methodRoutes.routes : []
  const needle = query.trim().toLowerCase()
  const shown = overview.endpoints
    .map((endpoint, index) => ({ endpoint, index }))
    .filter(({ endpoint: e }) => !needle || `${e.method} ${e.path} ${e.handler}`.toLowerCase().includes(needle))
  const toggle = (index: number) =>
    setOpen((current) => {
      const next = new Set(current)
      if (next.has(index)) next.delete(index)
      else next.add(index)
      return next
    })
  return (
    <section className="overview-section">
      <div className="section-head">
        <h3>
          HTTP endpoints <span className="sources-count">{overview.endpoints.length}</span>
        </h3>
        <label className="filter">
          <SearchIcon />
          <input value={query} onChange={(e) => setQuery(e.target.value)} placeholder="Filter" aria-label="Filter endpoints" />
        </label>
      </div>
      <div className="table-scroll">
        <table className="ov-table">
          <thead>
            <tr>
              <th aria-label="Route" />
              <th>Method</th>
              <th>Path</th>
              <th>Handler</th>
              <th>File</th>
              <th aria-label="Ask" />
            </tr>
          </thead>
          <tbody>
            {shown.map(({ endpoint: e, index }) => {
              // A handler that reaches no other type of the repository has no route to show
              const methodRoute = currentRoutes[index]?.children.length ? currentRoutes[index] : null
              const chain = methodRoute ? null : chains[index]?.children.length ? chains[index] : null
              const expanded = open.has(index)
              const routeId = `route-${index}`
              return (
                <Fragment key={index}>
                  <tr className={expanded ? 'open' : undefined}>
                    <td className="toggle-cell">
                      {(methodRoute || chain) && (
                        <button
                          className="icon-button chevron"
                          aria-expanded={expanded}
                          aria-controls={routeId}
                          title={expanded ? 'Hide the route through the code' : 'Show the route through the code'}
                          onClick={() => toggle(index)}
                        >
                          <ChevronIcon />
                        </button>
                      )}
                    </td>
                    <td>
                      <span className={`method method-${e.method.toLowerCase()}`}>{e.method}</span>
                    </td>
                    <td className="mono">{e.path}</td>
                    <td className="mono">{e.handler}</td>
                    <td>
                      <FileRef source={source} path={e.file} line={e.line} />
                    </td>
                    <td>
                      <button
                        className="icon-button"
                        title="Ask about this endpoint"
                        onClick={() =>
                          onAsk(`What does the endpoint ${e.method} ${e.path} (${e.handler}) do, step by step?`)
                        }
                      >
                        <ChatIcon />
                      </button>
                    </td>
                  </tr>
                  {methodRoute && expanded && (
                    <tr className="route-row" id={routeId}>
                      <td colSpan={6}>
                        <p className="muted-note">
                          What {methodRoute.method.name} calls, method by method; getters and setters are left out.
                        </p>
                        <ul className="route" aria-label={`Route of ${e.method} ${e.path}`}>
                          <CallStop
                            step={methodRoute}
                            direction="callees"
                            source={source}
                            lineMap={lineMap}
                            entities={entityNames}
                          />
                        </ul>
                      </td>
                    </tr>
                  )}
                  {chain && expanded && (
                    <tr className="route-row" id={routeId}>
                      <td colSpan={6}>
                        <p className="muted-note">
                          {e.uses
                            ? `What ${e.handler.split('#')[1] ?? e.handler} uses, then everything those types use.`
                            : `Everything ${chain.name} uses: the handler's own calls could not be read.`}
                        </p>
                        <ul className="route" aria-label={`Route of ${e.method} ${e.path}`}>
                          <RouteStop step={chain} source={source} lineMap={lineMap} />
                        </ul>
                      </td>
                    </tr>
                  )}
                </Fragment>
              )
            })}
          </tbody>
        </table>
      </div>
    </section>
  )
}

const VIA_LABEL: Record<ChainStep['via'], string | null> = {
  handler: 'handler',
  uses: null,
  'implemented-by': 'implementation',
}

/** One stop of an endpoint's route: a type, coloured by its folder's line as in the graph, then the stops after it */
function RouteStop({ step, source, lineMap }: { step: ChainStep; source: RepoSource; lineMap: LineMap | null }) {
  const line = lineMap?.lineOf(step.path) ?? null
  const via = VIA_LABEL[step.via]
  return (
    <li className={`stop${step.children.length > 0 ? ' branch' : ''}`}>
      <div className="stop-label">
        {line ? <LineBullet line={line} small /> : <span className="stop-dot" aria-hidden="true" />}
        <span className="mono stop-name">{step.name}</span>
        {via && <span className="match-badge">{via}</span>}
        {step.entity && <span className="match-badge entity">entity</span>}
        {step.repeated && <span className="match-badge">see above</span>}
        <FileRef source={source} path={step.path} line={step.line} />
      </div>
      {step.children.length > 0 && (
        <ul className="route">
          {step.children.map((child) => (
            <RouteStop key={`${child.via}:${child.fqn}`} step={child} source={source} lineMap={lineMap} />
          ))}
        </ul>
      )}
    </li>
  )
}

function DataModel({
  overview,
  source,
  theme,
  onAsk,
}: {
  overview: Overview
  source: RepoSource
  theme: 'light' | 'dark'
  onAsk: (q: string) => void
}) {
  // Persisted classes win over tables: a project with JPA entities shows those, not its schema.sql
  const classes = overview.entities.filter((e) => e.kind !== 'sql')
  const entities = classes.length > 0 ? classes : overview.entities
  const [selected, setSelected] = useState<string | null>(null)
  if (entities.length === 0) return null
  const detail = entities.find((e) => e.name === selected) ?? null
  return (
    <section className="overview-section">
      <h3>
        Data model <span className="sources-count">{entities.length}</span>
      </h3>
      <ErDiagram entities={entities} theme={theme} selected={selected} onSelect={setSelected} />
      <div className="entity-grid">
        {(detail ? [detail] : entities).map((e) => (
          <article key={`${e.kind}-${e.name}`} className={`entity-card${e.name === selected ? ' selected' : ''}`}>
            <header>
              <strong>{e.name}</strong>
              {e.table && <span className="muted-note">table {e.table}</span>}
              <span className="match-badge">{e.kind}</span>
            </header>
            {e.fields.length > 0 && (
              <ul className="fields">
                {e.fields.slice(0, 12).map((f) => (
                  <li key={f.name}>
                    <span>{f.name}</span> <span className="muted-note mono">{f.type}</span>
                  </li>
                ))}
                {e.fields.length > 12 && <li className="muted-note">+{e.fields.length - 12} more</li>}
              </ul>
            )}
            {e.relations.length > 0 && (
              <ul className="fields relations">
                {e.relations.map((r, i) => (
                  <li key={i}>
                    <span className="mono">{r.kind}</span> → <strong>{r.target}</strong>
                    {r.field && <span className="muted-note"> ({r.field})</span>}
                  </li>
                ))}
              </ul>
            )}
            <footer>
              <FileRef source={source} path={e.path} line={e.line} />
              <button
                className="icon-button"
                title={`Ask about ${e.name}`}
                onClick={() => onAsk(`What is ${e.name} in the data model, and where is it created, read and changed?`)}
              >
                <ChatIcon />
              </button>
            </footer>
          </article>
        ))}
      </div>
      {detail && (
        <button className="ghost-button" onClick={() => setSelected(null)}>
          Show all entities
        </button>
      )}
    </section>
  )
}

/** The entities and their relations as a small layered diagram; a click picks an entity. */
function ErDiagram({
  entities,
  theme,
  selected,
  onSelect,
}: {
  entities: Entity[]
  theme: 'light' | 'dark'
  selected: string | null
  onSelect: (name: string | null) => void
}) {
  const container = useRef<HTMLDivElement>(null)
  const cy = useRef<Core | null>(null)
  const elements = useMemo(() => {
    const names = new Set(entities.map((e) => e.name))
    const nodes = entities.map((e) => ({ data: { id: e.name, label: e.name } }))
    const edges = entities.flatMap((e) =>
      e.relations
        .filter((r) => names.has(r.target) && r.target !== e.name)
        .map((r, i) => ({
          data: { id: `${e.name}-${r.target}-${i}`, source: e.name, target: r.target, kind: r.kind, label: r.field ?? '' },
        })),
    )
    return [...nodes, ...edges]
  }, [entities])

  useEffect(() => {
    if (!container.current) return
    const style = getComputedStyle(document.documentElement)
    const color = (name: string) => style.getPropertyValue(name).trim()
    const instance = cytoscape({
      container: container.current,
      elements,
      userZoomingEnabled: true,
      boxSelectionEnabled: false,
      autoungrabify: true,
      style: [
        {
          selector: 'node',
          style: {
            shape: 'round-rectangle',
            label: 'data(label)',
            'text-valign': 'center',
            'font-family': 'Archivo, system-ui, sans-serif',
            'font-weight': 700,
            'font-size': 12,
            color: color('--on-ink'),
            'background-color': color('--ink'),
            width: 'label',
            height: 26,
            padding: '8px',
          },
        },
        { selector: 'node:selected', style: { 'background-color': color('--highlight'), color: '#111111' } },
        {
          selector: 'edge',
          style: {
            width: 1.5,
            'curve-style': 'bezier',
            'line-color': color('--rule-strong'),
            'target-arrow-color': color('--rule-strong'),
            'target-arrow-shape': 'triangle',
            label: 'data(label)',
            'font-size': 9,
            color: color('--muted'),
            'text-background-color': color('--ground'),
            'text-background-opacity': 1,
          },
        },
        { selector: 'edge[kind = "extends"]', style: { 'line-style': 'dashed', 'target-arrow-shape': 'triangle-backcurve' } },
      ],
      layout: { name: 'elk', elk: { algorithm: 'layered', 'elk.direction': 'DOWN', 'elk.spacing.nodeNode': 24 } } as never,
    })
    instance.on('tap', 'node', (event) => onSelect(event.target.id()))
    instance.on('tap', (event) => {
      if (event.target === instance) onSelect(null)
    })
    cy.current = instance
    return () => {
      instance.destroy()
      cy.current = null
    }
    // The theme changes the colours, so the diagram is drawn again
  }, [elements, theme, onSelect])

  useEffect(() => {
    const instance = cy.current
    if (!instance) return
    instance.nodes().unselect()
    if (selected) instance.getElementById(selected).select()
  }, [selected])

  return <div className="er-diagram" ref={container} aria-label="Data model diagram" role="img" />
}

/**
 * The call graph (Java): find a method, then see who calls it, what it calls, and the endpoints and tests a change to
 * it reaches. A stop of a tree can be opened in its turn.
 */
function Calls({ source, onAsk }: { source: RepoSource; onAsk: (q: string) => void }) {
  const [query, setQuery] = useState('')
  const [tests, setTests] = useState(false)
  const [results, setResults] = useState<{ query: string; methods: MethodRef[] } | null>(null)
  const [selected, setSelected] = useState<string | null>(null)
  const [direction, setDirection] = useState<'callers' | 'callees'>('callers')
  const [depth, setDepth] = useState(3)
  const [impact, setImpact] = useState<{ key: string; value: Impact | null; error: string | null } | null>(null)
  const lineMap = useLineMap(source)
  const needle = query.trim()

  // Search as the name is typed, a moment after the last key
  useEffect(() => {
    if (needle.length < 2) return
    let cancelled = false
    const timer = setTimeout(() => {
      calls
        .search(source.id, needle, tests)
        .then((methods) => !cancelled && setResults({ query: needle, methods }))
        .catch(() => !cancelled && setResults({ query: needle, methods: [] }))
    }, 200)
    return () => {
      cancelled = true
      clearTimeout(timer)
    }
  }, [needle, tests, source.id])

  const impactKey = selected ? `${selected}|${depth}|${tests}|${source.graphBuiltAt}` : null
  useEffect(() => {
    if (!selected || !impactKey) return
    let cancelled = false
    calls
      .impact(source.id, selected, depth, tests)
      .then((value) => !cancelled && setImpact({ key: impactKey, value, error: null }))
      .catch((e: Error) => !cancelled && setImpact({ key: impactKey, value: null, error: e.message }))
    return () => {
      cancelled = true
    }
  }, [impactKey, selected, depth, tests, source.id])

  const shownResults = needle.length >= 2 && results?.query === needle ? results.methods : []
  const current = impact?.key === impactKey ? impact : null
  const open = (id: string) => {
    setSelected(id)
    setQuery('')
  }

  return (
    <section className="overview-section">
      <div className="section-head">
        <h3>Calls</h3>
        <label className="filter">
          <SearchIcon />
          <input
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            placeholder="Find a method"
            aria-label="Find a method"
          />
        </label>
      </div>
      <p className="muted-note">
        Who calls a method, what it calls, and what a change to it reaches. Java, Go, Rust, PHP, Ruby and Swift are read
        from their syntax trees, the other languages from their text; a call through an interface counts for every
        implementation.
      </p>
      <label className="check">
        <input type="checkbox" checked={tests} onChange={(event) => setTests(event.target.checked)} /> Include tests
      </label>

      {needle.length >= 2 && (
        <ul className="method-results" aria-label="Methods found">
          {shownResults.length === 0 && results?.query === needle && <li className="muted-note">No method found.</li>}
          {shownResults.map((method) => (
            <li key={method.id}>
              <button className="method-result" onClick={() => open(method.id)}>
                <span className="mono">
                  {method.name.startsWith('new ') ? '' : `${method.type}.`}
                  <strong>{method.signature}</strong>
                </span>
                {!method.declared && <span className="match-badge">library</span>}
                {method.test && <span className="match-badge">test</span>}
              </button>
            </li>
          ))}
        </ul>
      )}

      {current?.error && <p className="error">{current.error}</p>}
      {current?.value && (
        <div className="impact">
          <div className="impact-head">
            <div>
              <span className="section-label">{current.value.method.type}</span>
              <div className="mono impact-name">{current.value.method.signature}</div>
              {current.value.method.declared ? (
                <FileRef source={source} path={current.value.method.path} line={current.value.method.line} />
              ) : (
                <span className="muted-note">Inherited from a library</span>
              )}
            </div>
            <button
              className="ghost-button"
              onClick={() =>
                onAsk(
                  `What would break if I changed ${current.value!.method.type}.${current.value!.method.signature}? ` +
                    'Who depends on it and what do they expect from it?',
                )
              }
            >
              <ChatIcon /> Ask about a change
            </button>
          </div>

          <div className="impact-reach">
            <div>
              <span className="section-label">Endpoints reached</span>
              {current.value.endpoints.length === 0 ? (
                <p className="muted-note">None</p>
              ) : (
                <ul className="reach-list">
                  {current.value.endpoints.map((e) => (
                    <li key={`${e.method} ${e.path}`}>
                      <span className={`method method-${e.method.toLowerCase()}`}>{e.method}</span>
                      <span className="mono">{e.path}</span>
                    </li>
                  ))}
                </ul>
              )}
            </div>
            <div>
              <span className="section-label">Tests reached</span>
              <p className="muted-note">
                {current.value.tests.length === 0
                  ? 'None'
                  : `${current.value.tests.length}: ${current.value.tests
                      .slice(0, 4)
                      .map((t) => `${t.type}.${t.name}`)
                      .join(', ')}${current.value.tests.length > 4 ? ', …' : ''}`}
              </p>
              {current.value.requests.length > 0 && (
                <p className="muted-note">
                  {(() => {
                    const count = new Set(current.value.requests.map((r) => r.test)).size
                    return `${count} of them ${count === 1 ? 'sends' : 'send'} a request to an endpoint (MockMvc and the like)`
                  })()}
                </p>
              )}
            </div>
          </div>

          <div className="impact-controls">
            <div className="segmented" role="tablist" aria-label="Direction">
              {(['callers', 'callees'] as const).map((d) => (
                <button
                  key={d}
                  role="tab"
                  aria-selected={direction === d}
                  className={direction === d ? 'active' : ''}
                  onClick={() => setDirection(d)}
                >
                  {d === 'callers' ? 'Who calls it' : 'What it calls'}
                </button>
              ))}
            </div>
            <label className="check">
              Depth{' '}
              <select value={depth} onChange={(event) => setDepth(Number(event.target.value))}>
                {[1, 2, 3, 4, 5, 6].map((d) => (
                  <option key={d} value={d}>
                    {d}
                  </option>
                ))}
              </select>
            </label>
          </div>

          {(direction === 'callers' ? current.value.callers : current.value.callees).children.length === 0 ? (
            <p className="muted-note">
              {direction === 'callers' ? 'Nothing in the repository calls it.' : 'It calls nothing in the repository.'}
            </p>
          ) : (
            <ul className="route" aria-label={direction === 'callers' ? 'Callers' : 'Callees'}>
              {(direction === 'callers' ? current.value.callers : current.value.callees).children.map((step) => (
                <CallStop
                  key={`${step.via}:${step.method.id}`}
                  step={step}
                  direction={direction}
                  source={source}
                  lineMap={lineMap}
                  onOpen={open}
                />
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  )
}

/** "OwnerRepository.save(?)"; a constructor is already named after its type: "new Owner(String)" */
const methodLabel = (m: MethodRef) => (m.name.startsWith('new ') ? m.signature : `${m.type}.${m.signature}`)

/**
 * A method of a call tree or an endpoint's route. With onOpen its name opens it as the new centre; with entities a
 * method of an entity carries a badge.
 */
function CallStop({
  step,
  direction,
  source,
  lineMap,
  onOpen,
  entities,
}: {
  step: CallStep
  direction: 'callers' | 'callees'
  source: RepoSource
  lineMap: LineMap | null
  onOpen?: (id: string) => void
  entities?: ReadonlySet<string>
}) {
  const line = lineMap?.lineOf(step.method.path) ?? null
  const m = step.method
  return (
    <li className={`stop${step.children.length > 0 ? ' branch' : ''}`}>
      <div className="stop-label">
        {line ? <LineBullet line={line} small /> : <span className="stop-dot" aria-hidden="true" />}
        {onOpen ? (
          <button
            className="link-button mono stop-name"
            title={`Show the calls of ${m.type}.${m.name}`}
            onClick={() => onOpen(m.id)}
          >
            {methodLabel(m)}
          </button>
        ) : (
          <span className="mono stop-name">
            {methodLabel(m)}
          </span>
        )}
        {step.via === 'root' && entities && <span className="match-badge">handler</span>}
        {entities?.has(m.type) && <span className="match-badge entity">entity</span>}
        {step.via === 'implemented-by' && <span className="match-badge">implementation</span>}
        {step.through && <span className="match-badge">via {step.through}</span>}
        {step.count > 1 && <span className="match-badge">×{step.count}</span>}
        {!m.declared && <span className="match-badge">library</span>}
        {m.test && <span className="match-badge">test</span>}
        {step.repeated && <span className="match-badge">see above</span>}
        {/* A caller links to where it makes the call; a callee to where it is declared */}
        {direction === 'callers' && step.callLine > 0 ? (
          <FileRef source={source} path={m.path} line={step.callLine} />
        ) : (
          m.declared && <FileRef source={source} path={m.path} line={m.line} />
        )}
      </div>
      {step.children.length > 0 && (
        <ul className="route">
          {step.children.map((child) => (
            <CallStop
              key={`${child.via}:${child.method.id}`}
              step={child}
              direction={direction}
              source={source}
              lineMap={lineMap}
              onOpen={onOpen}
              entities={entities}
            />
          ))}
        </ul>
      )}
    </li>
  )
}

/**
 * The repository's architecture rules and the code that breaks them. The rules are YAML the owner can edit here;
 * until then the defaults apply. They are checked against the code graph whenever they are shown.
 */
function ArchitectureRules({ source, onAsk }: { source: RepoSource; onAsk: (q: string) => void }) {
  const key = `${source.id}|${source.graphBuiltAt}|${source.indexedAt}`
  const [loaded, setLoaded] = useState<{ key: string; view: ArchitectureView | null; error: string | null } | null>(null)
  const [draft, setDraft] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [saveError, setSaveError] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    architecture
      .get(source.id)
      .then((view) => !cancelled && setLoaded({ key, view, error: null }))
      .catch((e: Error) => !cancelled && setLoaded({ key, view: null, error: e.message }))
    return () => {
      cancelled = true
    }
  }, [key, source.id])

  const current = loaded?.key === key ? loaded : null
  if (!current) return null
  if (current.error || !current.view) {
    return (
      <section className="overview-section">
        <h3>Architecture rules</h3>
        <p className="error">{current.error}</p>
      </section>
    )
  }
  const view = current.view
  const applicable = view.report.rules.filter((r) => r.applies)
  const kept = applicable.filter((r) => r.count === 0).length

  const run = async (action: () => Promise<ArchitectureView>) => {
    setSaving(true)
    setSaveError(null)
    try {
      const next = await action()
      setLoaded({ key, view: next, error: null })
      setDraft(null)
    } catch (e) {
      setSaveError((e as Error).message)
    } finally {
      setSaving(false)
    }
  }

  return (
    <section className="overview-section">
      <div className="section-head">
        <h3>
          Architecture rules{' '}
          {applicable.length > 0 && (
            <span className="sources-count">
              {kept}/{applicable.length} kept
            </span>
          )}
        </h3>
        {draft === null && (
          <button className="ghost-button" onClick={() => setDraft(view.rules)}>
            Edit rules
          </button>
        )}
      </div>
      <p className="muted-note">
        {view.custom
          ? `This repository's own rules, saved ${view.updatedAt ? timeAgo(view.updatedAt) : ''}.`
          : 'The default rules: lower layers must not depend on higher ones. Edit them to describe this repository.'}
      </p>

      <div className="chips" aria-label="Layers">
        {view.report.layers.map((layer) => (
          <span key={layer.name} className="chip outline" title={layer.patterns.join(', ')}>
            {layer.name} <strong>{layer.types}</strong>
          </span>
        ))}
        {view.report.unassigned > 0 && (
          <span className="chip outline muted" title="Types no layer pattern matches; no rule applies to them">
            no layer <strong>{view.report.unassigned}</strong>
          </span>
        )}
      </div>

      {draft !== null && (
        <form
          className="rules-editor"
          onSubmit={(event) => {
            event.preventDefault()
            void run(() => architecture.save(source.id, draft))
          }}
        >
          <label htmlFor={`rules-${source.id}`} className="section-label">
            Rules (YAML)
          </label>
          <textarea
            id={`rules-${source.id}`}
            className="mono"
            value={draft}
            spellCheck={false}
            rows={Math.min(24, Math.max(10, draft.split('\n').length + 1))}
            onChange={(event) => setDraft(event.target.value)}
            aria-describedby={saveError ? `rules-error-${source.id}` : undefined}
          />
          {saveError && (
            <p className="error" id={`rules-error-${source.id}`} role="alert">
              {saveError}
            </p>
          )}
          <div className="editor-actions">
            <button className="ghost-button primary" type="submit" disabled={saving}>
              {saving ? 'Checking…' : 'Save and check'}
            </button>
            <button
              className="ghost-button"
              type="button"
              disabled={saving}
              onClick={() => {
                setDraft(null)
                setSaveError(null)
              }}
            >
              Cancel
            </button>
            {view.custom && (
              <button
                className="ghost-button"
                type="button"
                disabled={saving}
                onClick={() => void run(() => architecture.reset(source.id))}
              >
                Back to the defaults
              </button>
            )}
          </div>
        </form>
      )}

      {view.report.rules.length === 0 ? (
        <p className="muted-note">No rules yet: add some under "rules:".</p>
      ) : (
        <ul className="rule-list">
          {view.report.rules.map((result) => (
            <li key={result.rule} className={!result.applies ? 'idle' : result.count > 0 ? 'broken' : 'kept'}>
              {!result.applies ? (
                <div className="rule-head" title="None of this code is in the layers this rule is about">
                  <span className="rule-status idle" aria-label="Does not apply">
                    –
                  </span>
                  <span className="mono">{result.rule}</span>
                  <span className="muted-note">no types in these layers</span>
                </div>
              ) : result.count === 0 ? (
                <div className="rule-head">
                  <span className="rule-status ok" aria-label="Kept">
                    ✓
                  </span>
                  <span className="mono">{result.rule}</span>
                </div>
              ) : (
                <details>
                  <summary className="rule-head">
                    <span className="rule-status broken" aria-label={`${result.count} violations`}>
                      {result.count}
                    </span>
                    <span className="mono">{result.rule}</span>
                  </summary>
                  <ul className="violations">
                    {result.violations.map((v) => (
                      <li key={`${v.from.fqn}>${v.to.fqn}>${v.kind}`}>
                        <span className="mono">
                          <strong>{v.from.name}</strong> {v.kind} <strong>{v.to.name}</strong>
                        </span>
                        <span className="match-badge">{v.to.layer}</span>
                        <FileRef source={source} path={v.from.path} line={v.from.line} />
                        <button
                          className="icon-button"
                          title="Ask how to fix this"
                          onClick={() =>
                            onAsk(
                              `The architecture rule "${result.rule}" is broken: ${v.from.name} ${v.kind} ${v.to.name}. ` +
                                `Where does ${v.from.name} depend on ${v.to.name}, and how could it be changed to keep the rule?`,
                            )
                          }
                        >
                          <ChatIcon />
                        </button>
                      </li>
                    ))}
                    {result.count > result.violations.length && (
                      <li className="muted-note">…and {result.count - result.violations.length} more</li>
                    )}
                  </ul>
                </details>
              )}
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

function Structure({ view, source, onAsk }: { view: OverviewView; source: RepoSource; onAsk: (q: string) => void }) {
  const { metrics } = view
  if (metrics.types === 0) return null
  const packages = [...metrics.packages].sort((a, b) => b.distance - a.distance || b.types - a.types)
  return (
    <section className="overview-section">
      <h3>Structure</h3>
      <p className="muted-note">
        {metrics.types} types and {metrics.references} references in the code graph, tests left out.
      </p>
      {metrics.packageCycles.length > 0 && (
        <div className="cycle-note" role="note">
          <span className="stamp">Cycles</span> {metrics.packageCycles.length} group
          {metrics.packageCycles.length > 1 ? 's' : ''} of packages depend on each other:{' '}
          {metrics.packageCycles.slice(0, 3).map((c, i) => (
            <span key={i} className="mono">
              {i > 0 && '; '}
              {c.join(' ⇄ ')}
            </span>
          ))}
        </div>
      )}
      <div className="metric-grid">
        <TypeList title="Most used" hint="Types the most other types depend on" types={metrics.mostUsed} value={(t) => `${t.fanIn} in`} source={source} onAsk={onAsk} />
        <TypeList title="Most dependent" hint="Types that depend on the most other types" types={metrics.mostDependent} value={(t) => `${t.fanOut} out`} source={source} onAsk={onAsk} />
        <TypeList title="Largest" hint="Types with many methods or lines" types={metrics.largest} value={(t) => `${t.lines} lines`} source={source} onAsk={onAsk} />
      </div>
      <details className="package-metrics">
        <summary>
          Package metrics <span className="sources-count">{packages.length}</span>
        </summary>
        <p className="muted-note">
          Ca: packages that depend on it. Ce: packages it depends on. I = Ce / (Ca + Ce): 0 is stable, 1 is free to
          change. A: share of interfaces. D = |A + I − 1|: far from 0 means concrete and depended on, or abstract and
          unused.
        </p>
        <div className="table-scroll">
          <table className="ov-table">
            <thead>
              <tr>
                <th>Package</th>
                <th>Types</th>
                <th>Ca</th>
                <th>Ce</th>
                <th>I</th>
                <th>A</th>
                <th>D</th>
              </tr>
            </thead>
            <tbody>
              {packages.map((p) => (
                <tr key={p.name}>
                  <td className="mono">{p.name || '(default)'}</td>
                  <td>{p.types}</td>
                  <td>{p.ca}</td>
                  <td>{p.ce}</td>
                  <td>{p.instability.toFixed(2)}</td>
                  <td>{p.abstractness.toFixed(2)}</td>
                  <td className={p.distance >= 0.7 ? 'warn' : ''}>{p.distance.toFixed(2)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
    </section>
  )
}

function TypeList({
  title,
  hint,
  types,
  value,
  source,
  onAsk,
}: {
  title: string
  hint: string
  types: TypeMetrics[]
  value: (t: TypeMetrics) => string
  source: RepoSource
  onAsk: (q: string) => void
}) {
  return (
    <div className="type-list">
      <span className="section-label" title={hint}>
        {title}
      </span>
      {types.length === 0 ? (
        <p className="muted-note">None</p>
      ) : (
        <ol>
          {types.map((t) => (
            <li key={t.fqn}>
              <button className="link-button" title={`Ask about ${t.name}`} onClick={() => onAsk(`What does ${t.name} do and who uses it?`)}>
                {t.name}
              </button>
              <span className="muted-note">{value(t)}</span>
              <FileRef source={source} path={t.path} line={t.line} />
            </li>
          ))}
        </ol>
      )}
    </div>
  )
}
