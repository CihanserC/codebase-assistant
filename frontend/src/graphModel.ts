import type { GraphEdge, GraphNode } from './api'

export type Direction = 'out' | 'in' | 'both'
export type Depth = 1 | 2 | 'all'

export interface Adjacency {
  out: Map<string, string[]>
  in: Map<string, string[]>
}

/** Outgoing and incoming neighbours of every node, ignoring the edge kinds that are switched off. */
export function adjacency(edges: GraphEdge[], hiddenKinds: ReadonlySet<string>): Adjacency {
  const out = new Map<string, string[]>()
  const inn = new Map<string, string[]>()
  for (const edge of edges) {
    if (hiddenKinds.has(edge.kind) || edge.from === edge.to) continue
    out.set(edge.from, [...(out.get(edge.from) ?? []), edge.to])
    inn.set(edge.to, [...(inn.get(edge.to) ?? []), edge.from])
  }
  return { out, in: inn }
}

/** Breadth-first search: every node reachable from start within depth steps, with its distance (start = 0). */
export function reach(start: string, next: Map<string, string[]>, depth: Depth): Map<string, number> {
  const max = depth === 'all' ? Infinity : depth
  const distance = new Map([[start, 0]])
  let frontier = [start]
  for (let d = 1; d <= max && frontier.length > 0; d++) {
    const following: string[] = []
    for (const id of frontier) {
      for (const neighbour of next.get(id) ?? []) {
        if (!distance.has(neighbour)) {
          distance.set(neighbour, d)
          following.push(neighbour)
        }
      }
    }
    frontier = following
  }
  return distance
}

export interface Inspection {
  /** Nodes reached in the chosen direction(s) and depth, including the start */
  nodes: Set<string>
  /** Edges along the traversal, as "from|to" */
  edges: Set<string>
  usesDirect: number
  usesTotal: number
  usedByDirect: number
  usedByTotal: number
  /** Nodes that the start both depends on and is depended on by: they form a cycle with it */
  cycle: string[]
}

export function inspect(start: string, adj: Adjacency, direction: Direction, depth: Depth): Inspection {
  const outAll = reach(start, adj.out, 'all')
  const inAll = reach(start, adj.in, 'all')
  const outShown = direction === 'in' ? new Map([[start, 0]]) : depth === 'all' ? outAll : reach(start, adj.out, depth)
  const inShown = direction === 'out' ? new Map([[start, 0]]) : depth === 'all' ? inAll : reach(start, adj.in, depth)

  const edges = new Set<string>()
  // An edge is part of the traversal when it leads one step further away from the start
  for (const [id, d] of outShown) {
    for (const to of adj.out.get(id) ?? []) if (outShown.get(to) === d + 1) edges.add(`${id}|${to}`)
  }
  for (const [id, d] of inShown) {
    for (const from of adj.in.get(id) ?? []) if (inShown.get(from) === d + 1) edges.add(`${from}|${id}`)
  }

  return {
    nodes: new Set([...outShown.keys(), ...inShown.keys()]),
    edges,
    usesDirect: new Set(adj.out.get(start)).size,
    usesTotal: outAll.size - 1,
    usedByDirect: new Set(adj.in.get(start)).size,
    usedByTotal: inAll.size - 1,
    cycle: [...outAll.keys()].filter((id) => id !== start && inAll.has(id)).sort(),
  }
}

/** "org.acme.shop" from ["org.acme.shop", "org.acme.shop.web"]: shown once instead of on every node. */
export function commonPrefix(names: string[]): string {
  const parts = names.filter(Boolean).map((n) => n.split('.'))
  if (parts.length === 0) return ''
  let i = 0
  while (i < parts[0].length && parts.every((p) => p[i] === parts[0][i])) i++
  return parts[0].slice(0, i).join('.')
}

export function shortPackage(name: string, prefix: string): string {
  if (!name) return '(default package)'
  if (name === prefix) return name.split('.').pop() ?? name
  return prefix && name.startsWith(prefix + '.') ? name.slice(prefix.length + 1) : name
}

/** "PetControllerTests.ProcessCreationFormHasErrors" for a nested type, "Owner" otherwise. */
export function typeLabel(node: GraphNode): string {
  return node.packageName && node.id.startsWith(node.packageName + '.') ? node.id.slice(node.packageName.length + 1) : node.id
}

/** Distinct hues that stay readable on both the light and the dark background. */
// No yellow or orange: amber is reserved for the selection and search highlight
const PALETTE = ['#0d9488', '#6366f1', '#ec4899', '#0ea5e9', '#84cc16', '#a855f7', '#ef4444', '#06b6d4', '#64748b', '#d946ef', '#10b981', '#3b82f6']

export function packageColors(packages: string[]): Map<string, string> {
  return new Map([...new Set(packages)].sort().map((pkg, i) => [pkg, PALETTE[i % PALETTE.length]]))
}
