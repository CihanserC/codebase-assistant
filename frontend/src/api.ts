export type SourceStatus = 'PENDING' | 'INDEXING' | 'READY' | 'FAILED'

export interface RepoSource {
  id: number
  name: string
  location: string
  status: SourceStatus
  fileCount: number
  chunkCount: number
  error: string | null
  createdAt: string
  indexedAt: string | null
  /** The indexed commit; null for a folder that is not a Git repository */
  commitSha: string | null
  /** Indexable files left out because the repository is larger than the file limit */
  skippedFiles: number
  /** When the code graph was last built (indexing or a graph rebuild) */
  graphBuiltAt: string | null
  /** The branch or tag that is indexed; null for the default branch */
  ref: string | null
  /** An access token is stored for it (it is never returned) */
  hasToken: boolean
}

export interface SourceRef {
  number: number
  /** Missing in answers saved before it existed */
  sourceId?: number | null
  sourceName: string
  path: string
  symbol: string | null
  startLine: number | null
  endLine: number | null
  /** Cosine similarity; null when only the keyword search found the chunk */
  score: number | null
  /** How the chunk was found; missing in answers saved before hybrid search */
  match?: 'semantic' | 'keyword' | 'both' | 'graph' | 'agent'
  snippet: string
}

/** Why the model was not asked: nothing relevant found, not about code, or a prompt injection attempt */
export type Guard = 'no_context' | 'off_topic' | 'injection'

export interface ChatAnswer {
  answer: string
  sources: SourceRef[]
  grounded: boolean
  guard: Guard | null
  promptVersion: string
  latencyMs: number
  /** The standalone question a follow-up was searched as; null when it was searched as asked */
  searchQuery?: string | null
}

/** An earlier question of the conversation and its answer, so a follow-up can refer to them */
export interface HistoryTurn {
  question: string
  answer: string
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, {
    ...init,
    headers: { 'Content-Type': 'application/json', ...init?.headers },
  })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    throw new Error(body?.detail ?? body?.message ?? `Request failed (${response.status})`)
  }
  return response.status === 204 ? (undefined as T) : response.json()
}

export interface GraphNode {
  id: string
  label: string
  /** "package", "class", "interface", "enum", "record" or "annotation" */
  kind: string
  packageName: string
  path: string | null
  startLine: number | null
  endLine: number | null
  /** Types in a package, methods in a type */
  size: number
  test: boolean
}

export interface GraphEdge {
  from: string
  to: string
  /** "extends", "implements" or "uses" between types, "depends" between packages */
  kind: string
  weight: number
}

export type GraphMode = 'types' | 'packages'

/** "types": every type and the references between them; "packages": the summed dependencies between packages */
export interface GraphView {
  mode: 'TYPES' | 'PACKAGES'
  nodes: GraphNode[]
  edges: GraphEdge[]
}

/** Which model answers; "local" is false when a hosted model gets the questions and the code snippets. */
export interface ModelInfo {
  chatProvider: string
  chatModel: string
  local: boolean
  /** Questions can be answered by an agent that investigates with tools (hosted models, or when switched on) */
  agent: boolean
}

/** One thing the agent did while investigating: a tool call and what it came to */
export interface AgentStep {
  number: number
  /** search_code, read_file, type_relations, ... */
  tool: string
  label: string
  result: string
}

const PROVIDER_NAMES: Record<string, string> = { ollama: 'Ollama', openai: 'OpenAI', anthropic: 'Anthropic' }

export function providerName(provider: string): string {
  return PROVIDER_NAMES[provider] ?? provider
}

export const api = {
  getInfo: () => request<ModelInfo>('/api/info'),
  listSources: () => request<RepoSource[]>('/api/sources'),
  /** ref: a branch or tag of a Git URL; accessToken: for a private https repository (stored, never returned) */
  addSource: (location: string, ref?: string, accessToken?: string) =>
    request<RepoSource>('/api/sources', {
      method: 'POST',
      body: JSON.stringify({ location, ref: ref || undefined, accessToken: accessToken || undefined }),
    }),
  /** The branches and tags of a remote repository, without cloning it; rejected with the reason (private, wrong token) */
  remoteRefs: (location: string, accessToken?: string) =>
    request<{ defaultBranch: string | null; branches: string[]; tags: string[] }>('/api/sources/remote-refs', {
      method: 'POST',
      body: JSON.stringify({ location, accessToken: accessToken || undefined }),
    }),
  reindex: (id: number) => request<RepoSource>(`/api/sources/${id}/reindex`, { method: 'POST' }),
  deleteSource: (id: number) => request<void>(`/api/sources/${id}`, { method: 'DELETE' }),
  ask: (question: string, sourceId: number | null) =>
    request<ChatAnswer>('/api/chat', { method: 'POST', body: JSON.stringify({ question, sourceId }) }),
  getGraph: (sourceId: number, mode: GraphMode, tests: boolean) => {
    const params = new URLSearchParams({ mode, tests: String(tests) })
    return request<GraphView>(`/api/sources/${sourceId}/graph?${params}`)
  },
  locate: (sourceId: number, path: string) =>
    request<GraphNode[]>(`/api/sources/${sourceId}/graph/locate?${new URLSearchParams({ path })}`),
  /** Builds the graph again from the files, without indexing: for a source that predates its language's graph */
  rebuildGraph: (sourceId: number) =>
    request<{ types: number; references: number }>(`/api/sources/${sourceId}/graph/rebuild`, { method: 'POST' }),
  askStream,
}

export interface StreamHandlers {
  onMeta: (meta: {
    sources: SourceRef[]
    grounded: boolean
    guard: Guard | null
    promptVersion: string
    searchQuery: string | null
  }) => void
  onToken: (text: string) => void
  onDone: (latencyMs: number) => void
  /** The agent's tool calls, as they happen, before the answer */
  onStep?: (step: AgentStep) => void
}

/** POST /api/chat/stream and parse the server-sent events (EventSource only supports GET). */
async function askStream(
  question: string,
  sourceId: number | null,
  history: HistoryTurn[],
  handlers: StreamHandlers,
  signal: AbortSignal,
  agent = false,
) {
  const response = await fetch(agent ? '/api/chat/agent/stream' : '/api/chat/stream', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({ question, sourceId, history }),
    signal,
  })
  if (!response.ok || !response.body) {
    const body = await response.json().catch(() => null)
    throw new Error(body?.detail ?? body?.message ?? `Request failed (${response.status})`)
  }

  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader()
  let buffer = ''
  let finished = false
  for (;;) {
    const { value, done } = await reader.read()
    if (done) break
    buffer += value.replace(/\r/g, '')
    let end
    while ((end = buffer.indexOf('\n\n')) >= 0) {
      const block = buffer.slice(0, end)
      buffer = buffer.slice(end + 2)
      let event = 'message'
      const data: string[] = []
      for (const line of block.split('\n')) {
        if (line.startsWith('event:')) event = line.slice(6).trim()
        else if (line.startsWith('data:')) data.push(line.slice(5))
      }
      if (data.length === 0) continue
      const payload = JSON.parse(data.join('\n'))
      if (event === 'step') handlers.onStep?.(payload)
      else if (event === 'meta') handlers.onMeta(payload)
      else if (event === 'token') handlers.onToken(payload.text)
      else if (event === 'error') throw new Error(payload.message)
      else if (event === 'done') {
        finished = true
        handlers.onDone(payload.latencyMs)
      }
    }
  }
  if (!finished) throw new Error('The answer was interrupted. Is the backend still running?')
}

/** What a repository is made of, read from its files (see GET /api/sources/{id}/overview) */
export interface Overview {
  languages: { name: string; files: number; lines: number }[]
  buildFiles: { path: string; ecosystem: string; frameworks: string[]; dependencies: string[] }[]
  frameworks: string[]
  infrastructure: string[]
  entryPoints: { kind: string; name: string; path: string; line: number }[]
  endpoints: {
    method: string
    path: string
    handler: string
    framework: string
    file: string
    line: number
    /** The types the handler method uses; null when they could not be read (another language, an older index) */
    uses: string[] | null
  }[]
  entities: {
    name: string
    table: string | null
    kind: string
    path: string
    line: number
    fields: { name: string; type: string }[]
    relations: { field: string | null; target: string; kind: string }[]
  }[]
  readme: string | null
}

export interface TypeMetrics {
  fqn: string
  name: string
  path: string
  line: number
  fanIn: number
  fanOut: number
  methods: number
  lines: number
}

export interface ArchitectureMetrics {
  packages: {
    name: string
    types: number
    ca: number
    ce: number
    instability: number
    abstractness: number
    distance: number
  }[]
  mostUsed: TypeMetrics[]
  mostDependent: TypeMetrics[]
  largest: TypeMetrics[]
  packageCycles: string[][]
  types: number
  references: number
}

/** A type on the way of a request, from the handler's type along the code graph */
export interface ChainStep {
  fqn: string
  name: string
  kind: string
  path: string
  line: number
  via: 'handler' | 'uses' | 'implemented-by'
  /** A persisted type: the chain ends here */
  entity: boolean
  /** Shown with its own steps elsewhere in the same chain */
  repeated: boolean
  children: ChainStep[]
}

export interface OverviewView {
  /** Null for a repository indexed before overviews existed: a graph rebuild creates it */
  overview: Overview | null
  builtAt: string | null
  metrics: ArchitectureMetrics
  /** One per endpoint, in the same order; null where the handler's type is not in the code graph */
  chains: (ChainStep | null)[]
}

export const getOverview = (sourceId: number) => request<OverviewView>(`/api/sources/${sourceId}/overview`)

/** A type of the code graph, in the layer its rules gave it */
export interface RuleTypeRef {
  fqn: string
  name: string
  layer: string | null
  path: string
  line: number
}

export interface ArchitectureView {
  /** The YAML in effect: the repository's own rules, or the defaults */
  rules: string
  custom: boolean
  updatedAt: string | null
  report: {
    layers: { name: string; patterns: string[]; types: number }[]
    rules: {
      rule: string
      layer: string
      /** False when the layers it is about have no types: it says nothing about this code */
      applies: boolean
      /** All violations; the list holds the heaviest 50 */
      count: number
      violations: { from: RuleTypeRef; to: RuleTypeRef; kind: string; weight: number }[]
    }[]
    /** Types in no layer: no rule applies to them */
    unassigned: number
  }
}

/** A method of the call graph (Java) */
export interface MethodRef {
  /** "org.shop.OwnerController#processCreationForm(Owner, BindingResult)" */
  id: string
  type: string
  /** "processCreationForm", or "new Owner" for a constructor */
  name: string
  signature: string
  path: string
  /** 0 for a method inherited from a library */
  line: number
  /** False for a method a repository type inherits from a library (Spring Data's save) */
  declared: boolean
  test: boolean
}

export interface CallStep {
  method: MethodRef
  via: 'root' | 'calls' | 'implemented-by'
  /** A caller that calls the interface method this one implements: the interface */
  through: string | null
  /** Where the call is made, in the calling method's file */
  callLine: number
  count: number
  repeated: boolean
  children: CallStep[]
}

export interface Impact {
  method: MethodRef
  callers: CallStep
  callees: CallStep
  /** HTTP endpoints whose handlers' calls lead to the method */
  endpoints: { method: string; path: string; handler: string; file: string; line: number }[]
  /** Test methods whose calls lead to it, or whose HTTP requests reach one of those endpoints */
  tests: MethodRef[]
  /** The requests (MockMvc and the like) by which tests reach those endpoints */
  requests: { test: string; method: string; path: string; line: number }[]
}

export const calls = {
  search: (sourceId: number, q: string, tests: boolean) =>
    request<MethodRef[]>(
      `/api/sources/${sourceId}/calls/methods?${new URLSearchParams({ q, tests: String(tests), limit: '12' })}`,
    ),
  /** One route per endpoint of the overview, method by method; null where the handler is not in the call graph */
  routes: (sourceId: number) => request<(CallStep | null)[]>(`/api/sources/${sourceId}/calls/routes`),
  impact: (sourceId: number, method: string, depth: number, tests: boolean) =>
    request<Impact>(
      `/api/sources/${sourceId}/calls/impact?${new URLSearchParams({ method, depth: String(depth), tests: String(tests) })}`,
    ),
}

const architectureUrl = (sourceId: number) => `/api/sources/${sourceId}/architecture`

export const architecture = {
  get: (sourceId: number) => request<ArchitectureView>(architectureUrl(sourceId)),
  /** Rejected with the reason when the rules cannot be read */
  save: (sourceId: number, rules: string) =>
    request<ArchitectureView>(architectureUrl(sourceId), { method: 'PUT', body: JSON.stringify({ rules }) }),
  reset: (sourceId: number) => request<ArchitectureView>(architectureUrl(sourceId), { method: 'DELETE' }),
}

/** A summary the chat model wrote of a package, or of the whole repository */
export interface PackageSummary {
  name: string
  types: number
  /** The nearest enclosing package that is summarized too */
  parent: string | null
  /** Null when the package was never summarized */
  summary: string | null
  /** The package changed since: summarizing again rewrites it */
  stale: boolean
  createdAt: string | null
}

export interface SummaryView {
  repository: PackageSummary | null
  packages: PackageSummary[]
  progress: { running: boolean; done: number; total: number; written: number; error: string | null }
  /** "ollama:qwen2.5-coder:3b" */
  model: string
}

export const summaries = {
  get: (sourceId: number) => request<SummaryView>(`/api/sources/${sourceId}/summaries`),
  /** Starts writing the missing and stale summaries in the background */
  start: (sourceId: number) => request<SummaryView>(`/api/sources/${sourceId}/summaries`, { method: 'POST' }),
}

export interface Hotspot {
  path: string
  language: string
  commits: number
  authors: number
  added: number
  removed: number
  lastChange: string | null
  /** Lines of code, without blank and comment lines */
  lines: number
  /** Decision points of the whole file */
  complexity: number
  /** Change frequency times complexity, both relative to the highest: 0 to 1 */
  score: number
  worstMethod: { name: string; line: number; complexity: number } | null
  test: boolean
}

export interface HotspotView {
  report: {
    branch: string
    headSha: string
    /** 0: the whole history */
    months: number
    commits: number
    truncated: boolean
    from: string | null
    to: string | null
    authors: number
    filesChanged: number
    hotspots: Hotspot[]
  } | null
  builtAt: string | null
}

export const hotspots = {
  get: (sourceId: number) => request<HotspotView>(`/api/sources/${sourceId}/hotspots`),
  analyze: (sourceId: number, months: number) =>
    request<HotspotView>(`/api/sources/${sourceId}/hotspots?months=${months}`, { method: 'POST' }),
}

export interface TourStop {
  label: string
  detail: string | null
  path: string
  line: number
}

export interface TourStep {
  kind: 'about' | 'entry' | 'layout' | 'core' | 'request' | 'data' | 'tests' | 'hotspots'
  title: string
  text: string
  stops: TourStop[]
  /** A question to ask the chat about the step */
  question: string
}

export interface Tour {
  repository: string
  /** The model's summary of the repository, when it was written */
  summary: string | null
  steps: TourStep[]
}

export const tour = {
  get: (sourceId: number) => request<Tour>(`/api/sources/${sourceId}/tour`),
  guideUrl: (sourceId: number) => `/api/sources/${sourceId}/tour/guide.md`,
}

export interface ChangedMethod {
  method: MethodRef
  change: 'added' | 'modified' | 'removed'
  callers: number
  endpoints: number
  tests: number
}

export interface RuleViolation {
  rule: string
  violation: { from: RuleTypeRef; to: RuleTypeRef; kind: string; weight: number }
}

export interface ChangeReport {
  base: { ref: string; sha: string }
  head: { ref: string; sha: string }
  /** Where the head branched off; null when the two have no common history */
  mergeBase: string | null
  commitCount: number
  commits: { sha: string; message: string; author: string; when: string }[]
  analysis: {
    files: {
      path: string
      oldPath: string | null
      change: 'added' | 'modified' | 'deleted' | 'renamed' | 'copied'
      added: number
      removed: number
      language: string | null
      test: boolean
      /** Among the hotspots of the last history report */
      hotspot: boolean
    }[]
    methods: ChangedMethod[]
    /** Endpoints the change reaches, with the changed methods it reaches them through */
    endpoints: { method: string; path: string; handler: string; file: string; line: number; via: string[] }[]
    tests: MethodRef[]
    packages: { name: string; changedTypes: string[]; dependents: number; dependentPackages: string[] }[]
    newViolations: RuleViolation[]
    fixedViolations: RuleViolation[]
    newCycles: string[][]
    /** More methods changed than were followed */
    truncated: boolean
  }
}

export const changes = {
  refs: (sourceId: number) => request<{ defaultBranch: string; branches: string[] }>(`/api/sources/${sourceId}/changes/refs`),
  compare: (sourceId: number, head: string, base: string) =>
    request<ChangeReport>(
      `/api/sources/${sourceId}/changes?${new URLSearchParams(base ? { head, base } : { head })}`,
    ),
}
