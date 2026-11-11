import { Component, type ReactNode } from 'react'

interface Props {
  /** Rendered instead of the children after an error; "retry" renders the children again */
  fallback: (error: Error, retry: () => void) => ReactNode
  children: ReactNode
}

/** Keeps a crash in one part of the page (e.g. the graph) from blanking the whole app. */
export class ErrorBoundary extends Component<Props, { error: Error | null }> {
  state = { error: null as Error | null }

  static getDerivedStateFromError(error: Error) {
    return { error }
  }

  render() {
    const { error } = this.state
    return error ? this.props.fallback(error, () => this.setState({ error: null })) : this.props.children
  }
}
