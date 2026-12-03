import { useEffect, useImperativeHandle, useRef, useState, type FormEvent, type Ref } from 'react'
import { createPortal } from 'react-dom'
import { api, providerName, type AgentStep, type ModelInfo, type RepoSource, type SourceRef } from '../api'
import { bulletLetter } from '../graphModel'
import { Answer, type AnswerData } from './Answer'
import { InkBullet, LineStrip } from './Bullet'
import { useLineMap } from '../lines'
import { ArrowRightIcon, LayersIcon, PlusIcon, SendIcon, StopIcon } from './icons'

type Status = 'searching' | 'streaming' | 'done' | 'stopped' | 'error'

interface Message {
  id: string
  question: string
  sourceId: number | null
  scopeName: string
  answer?: AnswerData
  status: Status
  error?: string
  /** Answered by the agent: the tool calls it made, in order */
  steps?: AgentStep[]
}

const STORAGE_KEY = 'codebase-assistant.chat'
const AGENT_KEY = 'codebase-assistant.agent'

/** Earlier turns sent with a question; "New chat" starts without them */
const HISTORY_TURNS = 3

const EXAMPLES = [
  { title: 'Architecture', question: 'What are the main components of this project and how do they fit together?' },
  { title: 'API', question: 'Which REST endpoints does this project expose?' },
  { title: 'Data flow', question: 'How is a new record validated and saved?' },
  { title: 'Setup', question: 'How do I run this project locally?' },
]

function loadMessages(): Message[] {
  try {
    const saved: Message[] = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '[]')
    // An answer that was still streaming when the page closed can't be resumed
    return saved.map((m) => (m.status === 'searching' || m.status === 'streaming' ? { ...m, status: 'stopped' } : m))
  } catch {
    return []
  }
}

/** Lets the graph ask a question: the chat is shown and the question is sent like a typed one. */
export interface ChatHandle {
  ask: (question: string, scope: { sourceId: number | null; scopeName: string }) => void
}

interface Props {
  sourceId: number | null
  scopeName: string
  repos: RepoSource[]
  model: ModelInfo | null
  /** The place in the top band for the scope and "New chat" */
  bandSlot: HTMLElement | null
  /** Hidden instead of unmounted, so an answer keeps streaming while the graph is shown */
  hidden: boolean
  ref?: Ref<ChatHandle>
  onShowInGraph: (source: SourceRef) => void
  /** Opens the graph with one folder category highlighted */
  onOpenLine: (name: string) => void
}

export function ChatPanel({ sourceId, scopeName, repos, model, bandSlot, hidden, ref, onShowInGraph, onOpenLine }: Props) {
  const [messages, setMessages] = useState<Message[]>(loadMessages)
  const [question, setQuestion] = useState('')
  // The choice is kept, but only counts while the model can do it (the model is read after the page loads)
  const [agentChoice, setAgentChoice] = useState(() => {
    try {
      return localStorage.getItem(AGENT_KEY) === 'on'
    } catch {
      return false
    }
  })
  const agentMode = agentChoice && model?.agent === true
  const abort = useRef<AbortController | null>(null)
  const scroller = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLTextAreaElement>(null)
  const pinnedToBottom = useRef(true)

  const busy = messages.some((m) => m.status === 'searching' || m.status === 'streaming')
  const readyCount = repos.filter((r) => r.status === 'READY').length
  const scopeRepo = repos.find((r) => r.id === sourceId)
  const lines = useLineMap(scopeRepo)?.lines ?? []

  useEffect(() => {
    if (busy) return
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(messages.slice(-50)))
    } catch {
      // Storage full or blocked: history is a convenience, not a requirement
    }
  }, [messages, busy])

  // Follow the answer while it streams, unless the user scrolled up to read something
  useEffect(() => {
    const el = scroller.current
    if (el && pinnedToBottom.current) el.scrollTop = el.scrollHeight
  }, [messages])

  // Grow the textarea with its content, up to the CSS max-height. A hidden chat measures 0, so it is measured again
  // when it is shown (the app may open on the graph)
  useEffect(() => {
    const el = input.current
    if (!el || hidden) return
    el.style.height = 'auto'
    el.style.height = `${el.scrollHeight}px`
  }, [question, hidden])

  function update(id: string, change: (m: Message) => Message) {
    setMessages((all) => all.map((m) => (m.id === id ? change(m) : m)))
  }

  async function ask(text: string, scope = { sourceId, scopeName }) {
    if (!text.trim() || busy) return
    const id = crypto.randomUUID()
    // The last answered turns in the same scope, so "and where is it saved?" can be understood
    const history = messages
      .filter((m) => m.status === 'done' && m.answer?.grounded && m.sourceId === scope.sourceId)
      .slice(-HISTORY_TURNS)
      .map((m) => ({ question: m.question, answer: m.answer?.text ?? '' }))
    setQuestion('')
    pinnedToBottom.current = true
    setMessages((all) => [
      ...all,
      { id, question: text.trim(), ...scope, status: 'searching', steps: agentMode ? [] : undefined },
    ])

    const controller = new AbortController()
    abort.current = controller
    try {
      await api.askStream(
        text.trim(),
        scope.sourceId,
        history,
        {
          onStep: (step) => update(id, (m) => ({ ...m, steps: [...(m.steps ?? []), step] })),
          onMeta: (meta) =>
            update(id, (m) => ({ ...m, status: 'streaming', answer: { text: '', ...meta } })),
          onToken: (token) =>
            update(id, (m) => (m.answer ? { ...m, answer: { ...m.answer, text: m.answer.text + token } } : m)),
          onDone: (latencyMs) =>
            update(id, (m) => ({ ...m, status: 'done', answer: m.answer && { ...m.answer, latencyMs } })),
        },
        controller.signal,
        agentMode,
      )
    } catch (e) {
      if (controller.signal.aborted) update(id, (m) => ({ ...m, status: 'stopped' }))
      else update(id, (m) => ({ ...m, status: 'error', error: (e as Error).message }))
    } finally {
      abort.current = null
      input.current?.focus()
    }
  }

  useImperativeHandle(ref, () => ({
    ask: (text, scope) => {
      if (busy) {
        // One answer at a time: leave the question in the box to send when this one is done
        setQuestion(text)
        input.current?.focus()
      } else {
        ask(text, scope)
      }
    },
  }))

  function submit(event: FormEvent) {
    event.preventDefault()
    ask(question)
  }

  function newChat() {
    abort.current?.abort()
    setMessages([])
    input.current?.focus()
  }

  return (
    <main className="chat" hidden={hidden}>
      {!hidden &&
        bandSlot &&
        createPortal(
          <>
            <div className="scope">
              <span className="scope-label">Asking</span>
              <InkBullet>{sourceId === null ? <LayersIcon /> : bulletLetter(scopeName)}</InkBullet>
              <span className="scope-name">{scopeName}</span>
              <LineStrip source={scopeRepo} />
            </div>
            <button className="band-button" onClick={newChat} disabled={messages.length === 0}>
              <PlusIcon /> New chat
            </button>
          </>,
          bandSlot,
        )}

      <div
        className="messages"
        ref={scroller}
        onScroll={(e) => {
          const el = e.currentTarget
          pinnedToBottom.current = el.scrollHeight - el.scrollTop - el.clientHeight < 80
        }}
      >
        <div className="thread">
          {messages.length === 0 && (
            <div className="empty">
              <h2>What do you want to know about {scopeName}?</h2>
              <p>
                Answers come only from the indexed code, with numbered citations you can click to see the exact lines.
              </p>
              {readyCount === 0 ? (
                <div className="hint-card">
                  <LayersIcon />
                  <span>Add a repository in the sidebar first. Indexing a mid-sized project takes a few minutes.</span>
                </div>
              ) : (
                <ul className="examples" aria-label="Example questions">
                  {EXAMPLES.map((example) => (
                    <li key={example.title}>
                      <button onClick={() => ask(example.question)}>
                        <span className="example-title">{example.title}</span>
                        <span className="example-question">{example.question}</span>
                        <ArrowRightIcon />
                      </button>
                    </li>
                  ))}
                </ul>
              )}
              {lines.length > 0 && (
                <section className="lines-board" aria-label={`Folders of ${scopeName}`}>
                  <h3 className="section-label">Lines in {scopeName}</h3>
                  <ul>
                    {lines.map((line) => (
                      <li key={line.name}>
                        <button onClick={() => onOpenLine(line.name)} title={`Show the ${line.name} folder in the graph`}>
                          <span className="bullet" style={{ background: line.color, color: line.ink }} aria-hidden="true">
                            {line.letter}
                          </span>
                          <span className="line-name">{line.name}</span>
                          <span className="line-count">
                            {line.count > 0
                              ? `${line.count} ${line.count === 1 ? 'type' : 'types'}`
                              : `${line.tests} ${line.tests === 1 ? 'test' : 'tests'}`}
                          </span>
                          <span className="line-go" aria-hidden="true">
                            <ArrowRightIcon />
                          </span>
                        </button>
                      </li>
                    ))}
                  </ul>
                </section>
              )}
            </div>
          )}

          {messages.map((message) => (
            <div key={message.id} className="exchange">
              <div className="question">
                {message.question}
                {message.scopeName !== scopeName && <span className="question-scope">in {message.scopeName}</span>}
              </div>
              {message.steps && <AgentSteps steps={message.steps} running={message.status === 'searching'} />}
              {message.status === 'searching' && <Thinking agent={message.steps !== undefined} />}
              {message.answer && (
                <Answer
                  answer={message.answer}
                  streaming={message.status === 'streaming'}
                  repos={repos}
                  onShowInGraph={onShowInGraph}
                  onRetry={
                    busy
                      ? undefined
                      : () => ask(message.question, { sourceId: message.sourceId, scopeName: message.scopeName })
                  }
                />
              )}
              {message.status === 'stopped' && (
                <div className="status-note">
                  <span className="stamp">Stopped</span>
                </div>
              )}
              {message.status === 'error' && (
                <div className="status-note error" role="alert">
                  <span className="stamp">Error</span>
                  {message.error}
                </div>
              )}
            </div>
          ))}
        </div>
      </div>

      <form className="composer" onSubmit={submit}>
        <div className="composer-box">
          <textarea
            ref={input}
            value={question}
            onChange={(e) => setQuestion(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey) {
                e.preventDefault()
                ask(question)
              }
            }}
            placeholder={`Ask a question about ${scopeName}…`}
            rows={1}
            maxLength={2000}
            autoFocus
          />
          {busy ? (
            <button type="button" className="send stop" onClick={() => abort.current?.abort()} title="Stop">
              <StopIcon /> Stop
            </button>
          ) : (
            <button type="submit" className="send" disabled={!question.trim()} title="Ask (Enter)">
              <SendIcon /> Ask
            </button>
          )}
        </div>
        {model?.agent && (
          <label className="agent-toggle" title="The model searches and reads the code step by step, as many times as it needs">
            <input
              type="checkbox"
              checked={agentChoice}
              onChange={(e) => {
                setAgentChoice(e.target.checked)
                try {
                  localStorage.setItem(AGENT_KEY, e.target.checked ? 'on' : 'off')
                } catch {
                  // Not critical
                }
              }}
            />
            <span>Investigate with tools</span>
            <span className="muted-note">slower, follows the code through several files</span>
          </label>
        )}
        <p className="composer-hint">
          <kbd>Enter</kbd> to send · <kbd>Shift</kbd>+<kbd>Enter</kbd> for a new line ·{' '}
          {model && !model.local
            ? `answered by ${providerName(model.chatProvider)}: your question and the code snippets are sent there`
            : 'runs locally, nothing leaves your machine'}
        </p>
      </form>
    </main>
  )
}

/** Retrieval and the topic guard run before the first token, so show what is happening meanwhile. */
function Thinking({ agent = false }: { agent?: boolean }) {
  const [seconds, setSeconds] = useState(0)
  useEffect(() => {
    const timer = setInterval(() => setSeconds((s) => s + 1), 1000)
    return () => clearInterval(timer)
  }, [])
  return (
    <div className="thinking">
      <span className="dots">
        <span />
        <span />
        <span />
      </span>
      {agent
        ? 'Investigating the code'
        : seconds < 3
          ? 'Searching the code'
          : 'Checking relevance and preparing the answer'}
      <span className="elapsed">{seconds}s</span>
    </div>
  )
}

const TOOL_NAMES: Record<string, string> = {
  search_code: 'Search',
  read_file: 'Read',
  get_overview: 'Overview',
  find_methods: 'Methods',
  impact_of_change: 'Impact',
  type_relations: 'Relations',
  list_repositories: 'Repositories',
}

/** What the agent looked at, in order: shown while it works and kept above its answer. */
function AgentSteps({ steps, running }: { steps: AgentStep[]; running: boolean }) {
  if (steps.length === 0) return null
  return (
    <details className="agent-steps" open={running}>
      <summary>
        {running ? 'Looking at the code' : `Looked at the code in ${steps.length} step${steps.length === 1 ? '' : 's'}`}
      </summary>
      <ol>
        {steps.map((step) => (
          <li key={step.number} className={step.result.startsWith('refused') || step.result === 'no such type' ? 'refused' : ''}>
            <span className="stamp">{TOOL_NAMES[step.tool] ?? step.tool}</span>
            {step.label && <span className="mono step-label">{step.label}</span>}
            <span className="muted-note">{step.result}</span>
          </li>
        ))}
      </ol>
    </details>
  )
}
