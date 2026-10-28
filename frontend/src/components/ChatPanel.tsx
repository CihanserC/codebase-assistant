import { useEffect, useRef, useState, type FormEvent } from 'react'
import Markdown from 'react-markdown'
import { api, type ChatAnswer, type SourceRef } from '../api'

interface Message {
  question: string
  answer?: ChatAnswer
  error?: string
}

const EXAMPLES = [
  'How is a new order created?',
  'Which REST endpoints does this project expose?',
  'How do I run this project locally?',
]

export function ChatPanel({ sourceId, scopeName }: { sourceId: number | null; scopeName: string }) {
  const [messages, setMessages] = useState<Message[]>([])
  const [question, setQuestion] = useState('')
  const [loading, setLoading] = useState(false)
  const bottom = useRef<HTMLDivElement>(null)

  useEffect(() => {
    bottom.current?.scrollIntoView({ behavior: 'smooth' })
  }, [messages, loading])

  async function ask(text: string) {
    if (!text.trim() || loading) return
    setQuestion('')
    setLoading(true)
    setMessages((m) => [...m, { question: text }])
    try {
      const answer = await api.ask(text, sourceId)
      setMessages((m) => m.map((msg, i) => (i === m.length - 1 ? { ...msg, answer } : msg)))
    } catch (e) {
      setMessages((m) => m.map((msg, i) => (i === m.length - 1 ? { ...msg, error: (e as Error).message } : msg)))
    } finally {
      setLoading(false)
    }
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    ask(question)
  }

  return (
    <main className="chat">
      <div className="messages">
        {messages.length === 0 && (
          <div className="empty">
            <h2>Ask about {scopeName}</h2>
            <p>Answers are generated only from the indexed code, with links to the sources.</p>
            <div className="examples">
              {EXAMPLES.map((example) => (
                <button key={example} onClick={() => ask(example)}>
                  {example}
                </button>
              ))}
            </div>
          </div>
        )}

        {messages.map((message, i) => (
          <div key={i} className="exchange">
            <div className="question">{message.question}</div>
            {message.answer && <Answer answer={message.answer} />}
            {message.error && <div className="answer error">{message.error}</div>}
          </div>
        ))}
        {loading && <div className="answer thinking">Searching the code and thinking…</div>}
        <div ref={bottom} />
      </div>

      <form className="ask-form" onSubmit={submit}>
        <textarea
          value={question}
          onChange={(e) => setQuestion(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !e.shiftKey) {
              e.preventDefault()
              ask(question)
            }
          }}
          placeholder={`Ask a question about ${scopeName}…`}
          rows={2}
        />
        <button type="submit" disabled={loading || !question.trim()}>
          Ask
        </button>
      </form>
    </main>
  )
}

function Answer({ answer }: { answer: ChatAnswer }) {
  return (
    <div className={`answer ${answer.grounded ? '' : 'not-grounded'}`}>
      <Markdown>{answer.answer}</Markdown>
      {answer.sources.length > 0 && (
        <div className="sources">
          <h4>Sources</h4>
          {answer.sources.map((source) => (
            <SourceItem key={source.number} source={source} />
          ))}
        </div>
      )}
      <div className="answer-meta">
        {(answer.latencyMs / 1000).toFixed(1)} s · prompt {answer.promptVersion}
      </div>
    </div>
  )
}

function SourceItem({ source }: { source: SourceRef }) {
  const lines = source.startLine ? `:${source.startLine}-${source.endLine}` : ''
  return (
    <details className="source">
      <summary>
        <span className="source-number">[{source.number}]</span>
        <code>
          {source.path}
          {lines}
        </code>
        {source.symbol && <span className="symbol">{source.symbol}</span>}
        <span className="score" title="Similarity score">
          {source.score.toFixed(2)}
        </span>
      </summary>
      <pre>{source.snippet}</pre>
    </details>
  )
}
