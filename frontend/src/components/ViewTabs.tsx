import { ChatIcon, GraphIcon } from './icons'

export type View = 'chat' | 'graph'

interface Props {
  view: View
  onChange: (view: View) => void
}

/** Switches the main area between the chat and the code graph. */
export function ViewTabs({ view, onChange }: Props) {
  return (
    <div className="view-tabs" role="tablist" aria-label="View">
      <button role="tab" aria-selected={view === 'chat'} className={view === 'chat' ? 'active' : ''} onClick={() => onChange('chat')}>
        <ChatIcon /> Chat
      </button>
      <button role="tab" aria-selected={view === 'graph'} className={view === 'graph' ? 'active' : ''} onClick={() => onChange('graph')}>
        <GraphIcon /> Graph
      </button>
    </div>
  )
}
