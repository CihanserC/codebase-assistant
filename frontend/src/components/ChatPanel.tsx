import { useEffect, useImperativeHandle, useRef, useState, type FormEvent, type ReactNode, type Ref } from 'react'
import { api, providerName, type ModelInfo, type RepoSource, type SourceRef } from '../api'
import { Answer, type AnswerData } from './Answer'
import { LayersIcon, LogoMark, PlusIcon, SendIcon, StopIcon } from './icons'

type Status = 'searching' | 'streaming' | 'done' | 'stopped' | 'error'

interface Message {
  id: string
  question: string
  sourceId: number | null
  scopeName: string
  answer?: AnswerData
  status: Status
  error?: string
}

const STORAGE_KEY = 'codebase-assistant.chat'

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
  tabs: ReactNode
  /** Hidden instead of unmounted, so an answer keeps streaming while the graph is shown */
  hidden: boolean
  ref?: Ref<ChatHandle>
  onShowInGraph: (source: SourceRef) => void
}

export function ChatPanel({ sourceId, scopeName, repos, model, tabs, hidden, ref, onShowInGraph }: Props) {
  const [messages, setMessages] = useState<Message[]>(loadMessages)
  const [question, setQuestion] = useState('')
  const abort = useRef<AbortController | null>(null)
  const scroller = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLTextAreaElement>(null)
  const pinnedToBottom = useRef(true)

  const busy = messages.some((m) => m.status === 'searching' || m.status === 'streaming')
  const readyCount = repos.filter((r) => r.status === 'READY').length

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

  // Grow the textarea with its content, up to the CSS max-height
  useEffect(() => {
    const el = input.current
    if (!el) return
    el.style.height = 'auto'
    el.style.height = `${el.scrollHeight}px`
  }, [question])

  function update(id: string, change: (m: Message) => Message) {
    setMessages((all) => all.map((m) => (m.id === id ? change(m) : m)))
  }

  async function ask(text: string, scope = { sourceId, scopeName }) {
    if (!text.trim() || busy) return
    const id = crypto.randomUUID()
    setQuestion('')
    pinnedToBottom.current = true
    setMessages((all) => [...all, { id, question: text.trim(), ...scope, status: 'searching' }])

    const controller = new AbortController()
    abort.current = controller
    try {
      await api.askStream(
        text.trim(),
        scope.sourceId,
        {
          onMeta: (meta) =>
            update(id, (m) => ({ ...m, status: 'streaming', answer: { text: '', ...meta } })),
          onToken: (token) =>
            update(id, (m) => (m.answer ? { ...m, answer: { ...m.answer, text: m.answer.text + token } } : m)),
          onDone: (latencyMs) =>
            update(id, (m) => ({ ...m, status: 'done', answer: m.answer && { ...m.answer, latencyMs } })),
        },
        controller.signal,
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
      <header className="chat-header">
        <div className="header-left">
          {tabs}
          <div className="scope">
            <span className="scope-label">Asking</span>
            <span className="scope-name">{scopeName}</span>
          </div>
        </div>
        <button className="ghost-button" onClick={newChat} disabled={messages.length === 0}>
          <PlusIcon /> New chat
        </button>
      </header>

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
              <LogoMark className="empty-logo" />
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
                <div className="examples">
                  {EXAMPLES.map((example) => (
                    <button key={example.title} onClick={() => ask(example.question)}>
                      <span className="example-title">{example.title}</span>
                      <span>{example.question}</span>
                    </button>
                  ))}
                </div>
              )}
            </div>
          )}

          {messages.map((message) => (
            <div key={message.id} className="exchange">
              <div className="question">
                {message.question}
                {message.scopeName !== scopeName && <span className="question-scope">in {message.scopeName}</span>}
              </div>
              {message.status === 'searching' && <Thinking />}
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
              {message.status === 'stopped' && <div className="status-note">Stopped.</div>}
              {message.status === 'error' && <div className="answer error">{message.error}</div>}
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
              <StopIcon />
            </button>
          ) : (
            <button type="submit" className="send" disabled={!question.trim()} title="Ask (Enter)">
              <SendIcon />
            </button>
          )}
        </div>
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
function Thinking() {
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
      {seconds < 3 ? 'Searching the code' : 'Checking relevance and preparing the answer'}
      <span className="elapsed">{seconds}s</span>
    </div>
  )
}
