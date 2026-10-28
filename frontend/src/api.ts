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
}
