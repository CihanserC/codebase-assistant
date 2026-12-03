import { useEffect, useState } from 'react'
import { api, type RepoSource } from './api'
import { bulletLetter, categorize, commonPrefix, inkOn } from './graphModel'

/** A folder category drawn as a route bullet: its colour, the colour of its letter, and the letter. */
export interface Line {
  name: string
  color: string
  ink: string
  letter: string
}

/**
 * The line map of a repository: which folder category every file of the code graph belongs to, with the colour that
 * category has in the graph. It lets an answer's sources carry the same bullets as the graph's boxes and legend.
 */
export interface LineMap {
  /** Category name -> colour, handed to the graph so both agree */
  colors: ReadonlyMap<string, string>
  /** Every line of the repository, largest first, with its number of types and of test types */
  lines: (Line & { count: number; tests: number })[]
  lineOf: (path: string) => Line | null
}

// One request per repository and index state, shared by every source row and the graph
const cache = new Map<string, Promise<LineMap | null>>()

function load(source: RepoSource): Promise<LineMap | null> {
  const key = `${source.id}|${source.indexedAt}|${source.graphBuiltAt}`
  let entry = cache.get(key)
  if (!entry) {
    entry = api
      // Tests included, so a cited test file gets its bullet too; the graph keeps these colours in every view
      .getGraph(source.id, 'types', true)
      .then((view) => {
        const packages = view.nodes.map((n) => n.packageName)
        const prefix = commonPrefix([...new Set(packages)])
        const categories = categorize(packages, prefix)
        const colors = new Map(categories.groups.map((g) => [g.name, g.color]))
        const byPath = new Map<string, string>()
        for (const node of view.nodes) if (node.path) byPath.set(node.path.replace(/\\/g, '/'), node.packageName)
        return {
          colors,
          // Counted as the graph's legend counts them (tests apart), so both show the same numbers
          lines: categories.groups.map((g) => {
            const members = view.nodes.filter((n) => categories.groupOf(n.packageName) === g.name)
            const tests = members.filter((n) => n.test).length
            return {
              name: g.name,
              color: g.color,
              ink: inkOn(g.color),
              letter: bulletLetter(g.name),
              count: members.length - tests,
              tests,
            }
          }),
          lineOf: (path: string) => {
            const pkg = byPath.get(path.replace(/\\/g, '/'))
            if (pkg === undefined) return null
            const name = categories.groupOf(pkg)
            const color = categories.colorOf(pkg)
            return { name, color, ink: inkOn(color), letter: bulletLetter(name) }
          },
        }
      })
      // No graph (a language without one, or still indexing): the sources simply show no bullets
      .catch(() => null)
    cache.set(key, entry)
  }
  return entry
}

/** The line map of a ready repository, or null while it loads or when there is none. */
export function useLineMap(source: RepoSource | undefined): LineMap | null {
  const ready = source?.status === 'READY' ? source : undefined
  const key = ready ? `${ready.id}|${ready.indexedAt}|${ready.graphBuiltAt}` : null
  const [state, setState] = useState<{ key: string; map: LineMap | null } | null>(null)

  useEffect(() => {
    if (!ready || !key) return
    let cancelled = false
    // Cached per key, so a new source object from a poll costs nothing and changes nothing
    load(ready).then((map) => {
      if (!cancelled) setState((last) => (last?.key === key && last.map === map ? last : { key, map }))
    })
    return () => {
      cancelled = true
    }
  }, [key, ready])

  return state && state.key === key ? state.map : null
}
