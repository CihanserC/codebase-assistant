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

/**
 * The line colours: flat enamel hues in the manner of transit route bullets, one per folder category. The same
 * category gets the same colour in the graph, in its legend and next to the sources of an answer.
 */
const PALETTE = ['#00933c', '#0039a6', '#ff6319', '#b933ad', '#ee352e', '#808183', '#00add0', '#996633', '#6cbe45', '#e5007e', '#4d5357']

/** Categories beyond the palette share this neutral color and the name below. */
const OTHER_COLOR = '#a7a9ac'
export const OTHER_CATEGORY = 'other'
const MAX_CATEGORIES = PALETTE.length - 1

/** Light line colours carry black lettering, the others white. */
const LIGHT_LINES = new Set(['#808183', '#6cbe45', '#00add0', '#a7a9ac', '#ff6319'])
export const inkOn = (color: string) => (LIGHT_LINES.has(color.toLowerCase()) ? '#111111' : '#ffffff')

/** The letter on a category's bullet: "O" for owner, "#" when the name has no letter. */
export function bulletLetter(name: string): string {
  return name.match(/[a-z0-9]/i)?.[0].toUpperCase() ?? '#'
}

/** The part of a package below the common prefix: "core.store" for "src.core.store" with the prefix "src". */
function relativePackage(pkg: string, prefix: string): string {
  if (prefix && pkg === prefix) return ''
  return prefix && pkg.startsWith(prefix + '.') ? pkg.slice(prefix.length + 1) : pkg
}

/**
 * The category of a package: its first folder below the common prefix ("core" for "src.core.store"). Code that
 * sits directly in the prefix folder is the category named after that folder, code outside it is "(root)".
 */
export function categoryOf(pkg: string, prefix: string): string {
  if (!pkg) return '(root)'
  const first = relativePackage(pkg, prefix).split('.')[0]
  return first || prefix.split('.').pop() || '(root)'
}

export interface CategoryGroup {
  name: string
  color: string
  /** Number of nodes in the category */
  count: number
}

export interface Categories {
  /** The categories with their color, largest first; the smallest ones are merged into "other" */
  groups: CategoryGroup[]
  /** The group a package belongs to */
  groupOf: (pkg: string) => string
  colorOf: (pkg: string) => string
}

/**
 * Groups the nodes by category and gives each of the largest categories its own color. With 60 folders a color per
 * folder repeats and tells nothing; a handful of top-level categories can be told apart.
 * @param packages the package of every node (one entry per node)
 * @param fixed colours already given to categories elsewhere (the repository's line map); they are kept, so a
 *   category does not change colour when the view shows tests or packages instead of types
 */
export function categorize(packages: string[], prefix: string, fixed?: ReadonlyMap<string, string>): Categories {
  const counts = new Map<string, number>()
  for (const pkg of packages) counts.set(categoryOf(pkg, prefix), (counts.get(categoryOf(pkg, prefix)) ?? 0) + 1)
  const ranked = [...counts].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
  const top = ranked.slice(0, ranked.length > PALETTE.length ? MAX_CATEGORIES : PALETTE.length)
  const free = PALETTE.filter((color) => ![...(fixed?.values() ?? [])].includes(color))
  const colors = new Map(
    top.map(([name]) => [name, fixed?.get(name) ?? free.shift() ?? OTHER_COLOR] as [string, string]),
  )
  const groups: CategoryGroup[] = top.map(([name, count]) => ({ name, color: colors.get(name) ?? OTHER_COLOR, count }))
  const rest = ranked.slice(top.length).reduce((sum, [, count]) => sum + count, 0)
  if (rest > 0) groups.push({ name: OTHER_CATEGORY, color: OTHER_COLOR, count: rest })
  const groupOf = (pkg: string) => {
    const category = categoryOf(pkg, prefix)
    return colors.has(category) ? category : OTHER_CATEGORY
  }
  return { groups, groupOf, colorOf: (pkg) => colors.get(groupOf(pkg)) ?? OTHER_COLOR }
}

/** A folder box around the types of a package (and the folders below it). */
export interface FolderBox {
  /** The package whose types sit in the box */
  name: string
  /** The enclosing box, or null for a top-level box */
  parent: string | null
  /** The folder name; "a/b" when a folder that holds nothing itself was merged with the single folder inside it */
  label: string
  /** 0 for a top-level box */
  depth: number
  /** Types in the box and in the boxes inside it */
  count: number
}

/** The box and its enclosing boxes, outermost first: "src.core.store" -> src.core, src.core.store (prefix "src"). */
function boxChain(pkg: string, prefix: string): string[] {
  if (!pkg) return ['']
  const relative = relativePackage(pkg, prefix)
  if (!relative) return [pkg]
  const segments = relative.split('.')
  return segments.map((_, i) => (prefix ? prefix + '.' : '') + segments.slice(0, i + 1).join('.'))
}

/**
 * The nested folder boxes of a set of packages, so that a folder hierarchy looks like one: src.core.store sits in
 * the box "store", in the box "core". A folder that holds no types itself and has a single folder inside is merged
 * with it ("a/b") instead of adding an empty frame.
 * @param counts package -> number of types in it
 */
export function folderBoxes(counts: Map<string, number>, prefix: string): Map<string, FolderBox> {
  const parent = new Map<string, string | null>()
  const label = new Map<string, string>()
  for (const pkg of counts.keys()) {
    const chain = boxChain(pkg, prefix)
    chain.forEach((box, i) => {
      parent.set(box, i === 0 ? null : chain[i - 1])
      const segment = box ? (relativePackage(box, prefix).split('.').pop() || box.split('.').pop() || box) : '(root)'
      label.set(box, segment)
    })
  }

  // Merge empty single-child folders into their child, until nothing changes
  for (let changed = true; changed;) {
    changed = false
    for (const box of [...parent.keys()]) {
      if (counts.has(box)) continue
      const children = [...parent].filter(([, up]) => up === box).map(([name]) => name)
      if (children.length !== 1) continue
      const [child] = children
      parent.set(child, parent.get(box) ?? null)
      label.set(child, `${label.get(box)}/${label.get(child)}`)
      parent.delete(box)
      label.delete(box)
      changed = true
    }
  }

  const boxes = new Map<string, FolderBox>()
  const depthOf = (box: string): number => {
    const up = parent.get(box)
    return up == null ? 0 : depthOf(up) + 1
  }
  for (const [box, up] of parent) boxes.set(box, { name: box, parent: up, label: label.get(box) ?? box, depth: depthOf(box), count: 0 })
  for (const [pkg, count] of counts) {
    for (let box: string | null = pkg; box != null; box = parent.get(box) ?? null) {
      const entry = boxes.get(box)
      if (entry) entry.count += count
    }
  }
  return boxes
}
