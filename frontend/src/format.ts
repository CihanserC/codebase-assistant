/** Link to a file on GitHub or GitLab, or null for local folders and other hosts. */
export function fileUrl(location: string, path: string, startLine: number | null, endLine: number | null) {
  const match = location.match(/^https?:\/\/(github\.com|gitlab\.com)\/(.+?)(\.git)?\/?$/)
  if (!match) return null
  const [, host, repo] = match
  const file = path.replace(/\\/g, '/')
  if (host === 'github.com') {
    const lines = startLine ? `#L${startLine}-L${endLine ?? startLine}` : ''
    return `https://github.com/${repo}/blob/HEAD/${file}${lines}`
  }
  const lines = startLine ? `#L${startLine}-${endLine ?? startLine}` : ''
  return `https://gitlab.com/${repo}/-/blob/HEAD/${file}${lines}`
}

const relative = new Intl.RelativeTimeFormat('en', { numeric: 'auto' })

export function timeAgo(iso: string | null) {
  if (!iso) return null
  const seconds = (new Date(iso).getTime() - Date.now()) / 1000
  const units: [Intl.RelativeTimeFormatUnit, number][] = [
    ['day', 86400],
    ['hour', 3600],
    ['minute', 60],
  ]
  for (const [unit, size] of units) {
    if (Math.abs(seconds) >= size) return relative.format(Math.round(seconds / size), unit)
  }
  return 'just now'
}

/**
 * Turns the model's "[2]" citations into links that the answer renders as clickable chips.
 * Code blocks and inline code are left alone, so `array[1]` stays as it is.
 */
export function linkCitations(markdown: string, sourceCount: number) {
  return markdown
    .split(/(```[\s\S]*?(?:```|$)|`[^`\n]*`)/)
    .map((part, i) =>
      i % 2 === 1
        ? part
        : part.replace(/\[(\d+)\](?!\()/g, (text, n) => {
            const number = Number(n)
            return number >= 1 && number <= sourceCount ? `[${number}](#cite-${number})` : text
          }),
    )
    .join('')
}
