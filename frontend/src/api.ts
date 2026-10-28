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
}

export interface SourceRef {
  number: number
  sourceName: string
  path: string
  symbol: string | null
  startLine: number | null
  endLine: number | null
  score: number
  snippet: string
}

export interface ChatAnswer {
  answer: string
  sources: SourceRef[]
  grounded: boolean
  promptVersion: string
  latencyMs: number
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

export const api = {
  listSources: () => request<RepoSource[]>('/api/sources'),
  addSource: (location: string) =>
    request<RepoSource>('/api/sources', { method: 'POST', body: JSON.stringify({ location }) }),
  reindex: (id: number) => request<RepoSource>(`/api/sources/${id}/reindex`, { method: 'POST' }),
  deleteSource: (id: number) => request<void>(`/api/sources/${id}`, { method: 'DELETE' }),
  ask: (question: string, sourceId: number | null) =>
    request<ChatAnswer>('/api/chat', { method: 'POST', body: JSON.stringify({ question, sourceId }) }),
  askStream,
}

export interface StreamHandlers {
  onMeta: (meta: { sources: SourceRef[]; grounded: boolean; promptVersion: string }) => void
  onToken: (text: string) => void
  onDone: (latencyMs: number) => void
}

/** POST /api/chat/stream and parse the server-sent events (EventSource only supports GET). */
async function askStream(question: string, sourceId: number | null, handlers: StreamHandlers, signal: AbortSignal) {
  const response = await fetch('/api/chat/stream', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({ question, sourceId }),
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
      if (event === 'meta') handlers.onMeta(payload)
      else if (event === 'token') handlers.onToken(payload.text)
      else if (event === 'done') {
        finished = true
        handlers.onDone(payload.latencyMs)
      }
    }
  }
  if (!finished) throw new Error('The answer was interrupted. Is the backend still running?')
}
