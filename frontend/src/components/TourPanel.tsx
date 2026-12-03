import { useEffect, useState } from 'react'
import { tour as tourApi, type RepoSource, type Tour } from '../api'
import { FileRef } from './FileRef'
import { ChatIcon, DownloadIcon } from './icons'

interface Props {
  source: RepoSource | undefined
  onAsk: (question: string) => void
}

/**
 * A guided tour of a repository for a newcomer, as stations on one line: what it is, where it starts, how the code is
 * laid out, the types everything depends on, one request followed through the code, the data model, the tests and
 * the code that changes most. Built from what the other views read; the package summaries and the hotspots join it
 * once they exist. The same tour downloads as an onboarding guide in Markdown.
 */
export default function TourPanel({ source, onAsk }: Props) {
  const key = source ? `${source.id}|${source.indexedAt}|${source.graphBuiltAt}` : null
  const [result, setResult] = useState<{ key: string; tour: Tour | null; error: string | null } | null>(null)

  useEffect(() => {
    if (!source || !key) return
    let cancelled = false
    tourApi
      .get(source.id)
      .then((tour) => !cancelled && setResult({ key, tour, error: null }))
      .catch((e: Error) => !cancelled && setResult({ key, tour: null, error: e.message }))
    return () => {
      cancelled = true
    }
  }, [key, source])

  if (!source) return <Message title="Pick a repository" text="The tour walks through one repository at a time." />
  const current = result?.key === key ? result : null
  if (!current) return <Message title="Planning the tour…" />
  if (current.error) return <Message title="Could not plan the tour" text={current.error} />
  const tour = current.tour!

  return (
    <main className="overview tour">
      <header className="overview-head">
        <div>
          <span className="section-label">Tour</span>
          <h2>{source.name}</h2>
          <span className="muted-note">
            {tour.steps.length} stops for someone new to the code
          </span>
        </div>
        <a className="ghost-button" href={tourApi.guideUrl(source.id)} download>
          <DownloadIcon /> Onboarding guide (.md)
        </a>
      </header>

      {tour.steps.length === 0 ? (
        <div className="graph-empty">
          <h2>Nothing to show yet</h2>
          <p>The tour is built from the overview and the code graph; index the repository first.</p>
        </div>
      ) : (
        <ol className="tour-line">
          {tour.steps.map((step, index) => (
            <li key={step.kind} className={`tour-step tour-${step.kind}`}>
              <span className="tour-number" aria-hidden="true">
                {index + 1}
              </span>
              <div className="tour-body">
                <h3>{step.title}</h3>
                <p>{step.text}</p>
                {step.stops.length > 0 && (
                  <ul className="tour-stops">
                    {step.stops.map((stop) => (
                      <li key={`${stop.path}:${stop.line}:${stop.label}`}>
                        <span className="stop-dot" aria-hidden="true" />
                        <div>
                          <div className="tour-stop-head">
                            <strong>{stop.label}</strong>
                            <FileRef source={source} path={stop.path} line={stop.line > 1 ? stop.line : undefined} />
                          </div>
                          {stop.detail && <p className="muted-note">{stop.detail}</p>}
                        </div>
                      </li>
                    ))}
                  </ul>
                )}
                <button className="link-button tour-ask" onClick={() => onAsk(step.question)}>
                  <ChatIcon /> {step.question}
                </button>
              </div>
            </li>
          ))}
        </ol>
      )}

      {!tour.summary && tour.steps.length > 0 && (
        <p className="muted-note tour-hint">
          Summaries of the packages make the tour richer: write them in the Overview, under Packages. Reading the history
          there (Hotspots) adds the code that changes most.
        </p>
      )}
    </main>
  )
}

function Message({ title, text }: { title: string; text?: string }) {
  return (
    <main className="overview">
      <div className="graph-empty">
        <h2>{title}</h2>
        {text && <p>{text}</p>}
      </div>
    </main>
  )
}
