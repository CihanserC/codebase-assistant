import type { RepoSource } from '../api'
import { fileUrl } from '../format'
import { ExternalIcon } from './icons'

/** A link to the file on GitHub/GitLab when the repository is hosted there, else the plain path */
export function FileRef({ source, path, line, sha }: { source: RepoSource; path: string; line?: number; sha?: string }) {
  const url = fileUrl(source.location, path, line ?? null, line ?? null, sha ?? source.commitSha)
  const label = `${path}${line ? `:${line}` : ''}`
  return url ? (
    <a className="file-ref" href={url} target="_blank" rel="noreferrer" title={label}>
      <bdi>{label}</bdi> <ExternalIcon />
    </a>
  ) : (
    <span className="file-ref" title={label}>
      <bdi>{label}</bdi>
    </span>
  )
}
