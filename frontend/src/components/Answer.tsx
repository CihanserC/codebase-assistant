import { useId, useRef, useState, type ComponentProps, type ReactNode } from 'react'
import Markdown from 'react-markdown'
import type { Guard, RepoSource, SourceRef } from '../api'
import { fileUrl, linkCitations } from '../format'
import { useLineMap } from '../lines'
import { LineBullet } from './Bullet'
import { CheckIcon, CopyIcon, ExternalIcon, GraphIcon, RefreshIcon, ShieldIcon } from './icons'

export interface AnswerData {
  text: string
  sources: SourceRef[]
  grounded: boolean
  /** Missing in answers saved before it existed */
  guard?: Guard | null
  promptVersion?: string
  latencyMs?: number
  /** The standalone question a follow-up was searched as */
  searchQuery?: string | null
}

interface Props {
  answer: AnswerData
  streaming: boolean
  repos: RepoSource[]
  onRetry?: () => void
  /** Selects the class of a cited Java file in the graph */
  onShowInGraph?: (source: SourceRef) => void
}

const GUARD_NOTES: Record<Guard, string> = {
  no_context: 'nothing relevant in the indexed code, not answered from general knowledge',
  off_topic: 'not a question about the code',
  injection: 'looks like prompt injection, not sent to the model',
}

/** The stamp on an answer the guardrails stopped: each outcome reads differently at a glance */
const GUARD_STAMPS: Record<Guard, string> = {
  no_context: 'Not found',
  off_topic: 'Off topic',
  injection: 'Blocked',
}

export function Answer({ answer, streaming, repos, onRetry, onShowInGraph }: Props) {
  const id = useId()
  const sourcesRef = useRef<HTMLDivElement>(null)

  function openSource(number: number) {
    const details = sourcesRef.current?.querySelector<HTMLDetailsElement>(`[data-number="${number}"]`)
    if (!details) return
    details.open = true
    details.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
    details.classList.remove('flash')
    void details.offsetWidth // restart the animation
    details.classList.add('flash')
  }

  const components: ComponentProps<typeof Markdown>['components'] = {
    a: ({ href, children }) =>
      href?.startsWith('#cite-') ? (
        <button className="cite" onClick={() => openSource(Number(href.slice(6)))} title="Show source">
          {children}
        </button>
      ) : (
        <a href={href} target="_blank" rel="noreferrer">
          {children}
        </a>
      ),
    pre: ({ children }) => <CodeBlock>{children}</CodeBlock>,
  }

  return (
    <div className={`answer ${answer.grounded ? '' : `not-grounded guard-${answer.guard ?? 'no_context'}`}`}>
      {!answer.grounded && !streaming && (
        <div className="guard-note">
          <span className="stamp">{GUARD_STAMPS[answer.guard ?? 'no_context']}</span>
          <ShieldIcon /> Guardrail: {GUARD_NOTES[answer.guard ?? 'no_context']}
        </div>
      )}
      {answer.searchQuery && (
        <p className="search-query" title="A follow-up question is searched together with the earlier ones">
          Searched for: <q>{answer.searchQuery}</q>
        </p>
      )}
      <div className={`markdown ${streaming ? 'streaming' : ''}`}>
        <Markdown components={components}>{linkCitations(answer.text, answer.sources.length)}</Markdown>
      </div>

      {answer.sources.length > 0 && (
        <div className="sources" ref={sourcesRef}>
          <h4>
            Sources <span className="sources-count">{answer.sources.length}</span>
          </h4>
          {answer.sources.map((source) => (
            <SourceItem key={`${id}-${source.number}`} source={source} repos={repos} onShowInGraph={onShowInGraph} />
          ))}
        </div>
      )}

      {!streaming && (
        <div className="answer-footer">
          <span className="answer-meta">
            {answer.latencyMs !== undefined && `${(answer.latencyMs / 1000).toFixed(1)} s`}
            {answer.promptVersion && ` · prompt ${answer.promptVersion}`}
          </span>
          <CopyButton text={answer.text} label="Copy answer" />
          {onRetry && (
            <button className="icon-button" onClick={onRetry} title="Ask again">
              <RefreshIcon />
            </button>
          )}
        </div>
      )}
    </div>
  )
}

function CodeBlock({ children }: { children: ReactNode }) {
  const pre = useRef<HTMLPreElement>(null)
  return (
    <div className="code-block">
      <pre ref={pre}>{children}</pre>
      <CopyButton text={() => pre.current?.innerText ?? ''} label="Copy code" />
    </div>
  )
}

function CopyButton({ text, label }: { text: string | (() => string); label: string }) {
  const [copied, setCopied] = useState(false)
  async function copy() {
    await navigator.clipboard.writeText(typeof text === 'string' ? text : text())
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }
  return (
    <button className="icon-button copy" onClick={copy} title={label} aria-label={label}>
      {copied ? <CheckIcon /> : <CopyIcon />}
    </button>
  )
}

function SourceItem({
  source,
  repos,
  onShowInGraph,
}: {
  source: SourceRef
  repos: RepoSource[]
  onShowInGraph?: (source: SourceRef) => void
}) {
  const lines = source.startLine ? `:${source.startLine}–${source.endLine}` : ''
  const repo = repos.find((r) => (source.sourceId != null ? r.id === source.sourceId : r.name === source.sourceName))
  // The folder category of the file, with the colour it has in the graph
  const line = useLineMap(repo)?.lineOf(source.path) ?? null
  // The repository overview is not a file, so it has no link
  const url =
    repo && !source.path.startsWith('(') && fileUrl(repo.location, source.path, source.startLine, source.endLine, repo.commitSha)
  const fileName = source.path.split('/').pop()
  const folder = source.path.slice(0, source.path.length - (fileName?.length ?? 0))
  const snippetLines = source.snippet.split('\n')
  // Class outlines skip method bodies, so line numbers are only shown for contiguous snippets
  const numbered =
    source.startLine !== null && source.endLine !== null && source.endLine - source.startLine + 1 === snippetLines.length

  return (
    <details className="source" data-number={source.number}>
      <summary>
        <span className="source-number">{source.number}</span>
        {line ? <LineBullet line={line} small /> : <span className="bullet small none" aria-hidden="true" />}
        <span className="source-file" title={source.path}>
          <span className="source-folder">
            <bdi>{folder}</bdi>
          </span>
          <span className="source-name-part">{fileName}</span>
          <span className="source-lines">{lines}</span>
        </span>
        {source.symbol && <span className="symbol">{source.symbol}</span>}
        {source.match === 'graph' ? (
          <span className="score">
            <span className="match-badge" title="Added through the code graph: a type the found code uses or extends">
              related
            </span>
          </span>
        ) : source.match === 'agent' && source.score === null ? (
          <span className="score">
            <span className="match-badge" title="Lines the agent read from the file">
              read
            </span>
          </span>
        ) : source.score === null ? (
          <span className="score">
            <span className="match-badge" title="Found by the name it contains, not by similarity">
              keyword
            </span>
          </span>
        ) : (
          <span className="score" title={`Similarity score ${source.score.toFixed(3)}`}>
            {source.match === 'both' && (
              <span className="match-badge" title="Also found by the name it contains">
                + name
              </span>
            )}
            <span className="score-bar">
              <span style={{ width: `${Math.round(source.score * 100)}%` }} />
            </span>
            {source.score.toFixed(2)}
          </span>
        )}
      </summary>
      <div className="snippet">
        <div className="snippet-toolbar">
          <span>{source.sourceName}</span>
          {onShowInGraph && source.path.endsWith('.java') && (
            <button className="link-button" onClick={() => onShowInGraph(source)}>
              <GraphIcon /> Show in graph
            </button>
          )}
          {url && (
            <a href={url} target="_blank" rel="noreferrer">
              Open on {url.includes('github.com') ? 'GitHub' : 'GitLab'} <ExternalIcon />
            </a>
          )}
        </div>
        <pre>
          {snippetLines.map((line, i) => (
            <span key={i} className="line">
              {numbered && <span className="line-number">{source.startLine! + i}</span>}
              {line}
              {'\n'}
            </span>
          ))}
        </pre>
      </div>
    </details>
  )
}
