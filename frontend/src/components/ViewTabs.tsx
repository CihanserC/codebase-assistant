import type { ReactNode } from 'react'
import { VIEWS, type View } from '../views'
import { BranchIcon, ChatIcon, GraphIcon, OverviewIcon, TourIcon } from './icons'


const TABS: Record<View, { label: string; icon: ReactNode }> = {
  chat: { label: 'Chat', icon: <ChatIcon /> },
  overview: { label: 'Overview', icon: <OverviewIcon /> },
  tour: { label: 'Tour', icon: <TourIcon /> },
  graph: { label: 'Graph', icon: <GraphIcon /> },
  changes: { label: 'Changes', icon: <BranchIcon /> },
}

interface Props {
  view: View
  onChange: (view: View) => void
}

/** Switches the main area between the chat, the overview, the tour, the code graph and the changes of a branch. */
export function ViewTabs({ view, onChange }: Props) {
  return (
    <div className="view-tabs" role="tablist" aria-label="View">
      {VIEWS.map((name) => (
        <button
          key={name}
          role="tab"
          aria-selected={view === name}
          aria-label={TABS[name].label}
          title={TABS[name].label}
          className={view === name ? 'active' : ''}
          onClick={() => onChange(name)}
        >
          {TABS[name].icon} <span className="tab-label">{TABS[name].label}</span>
        </button>
      ))}
    </div>
  )
}
