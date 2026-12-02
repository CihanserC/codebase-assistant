import type { ReactNode } from 'react'
import type { RepoSource } from '../api'
import { useLineMap, type Line } from '../lines'

/** A folder category as a route bullet: its letter on its line colour. */
export function LineBullet({ line, small }: { line: Line; small?: boolean }) {
  return (
    <span
      className={`bullet${small ? ' small' : ''}`}
      style={{ background: line.color, color: line.ink }}
      title={`${line.name} folder`}
      aria-label={`${line.name} folder`}
    >
      {line.letter}
    </span>
  )
}

/** A repository or scope bullet, in ink: repositories are places, not lines, so they carry no line colour. */
export function InkBullet({ children, title }: { children: ReactNode; title?: string }) {
  return (
    <span className="bullet ink" title={title} aria-hidden={title ? undefined : true}>
      {children}
    </span>
  )
}

/** The lines serving a repository, as on a station sign: a row of its category bullets, largest first. */
export function LineStrip({ source, max = 6 }: { source: RepoSource | undefined; max?: number }) {
  const lines = useLineMap(source)?.lines ?? []
  if (lines.length === 0) return null
  const shown = lines.slice(0, max)
  return (
    <span className="line-strip" aria-label={`Folders: ${lines.map((l) => l.name).join(', ')}`}>
      {shown.map((line) => (
        <span key={line.name} className="bullet tiny" style={{ background: line.color, color: line.ink }} aria-hidden="true">
          {line.letter}
        </span>
      ))}
      {lines.length > shown.length && <span className="line-strip-more">+{lines.length - shown.length}</span>}
    </span>
  )
}
