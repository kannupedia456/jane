import { Orb as OrbUI } from 'orb-ui'
import type { AssistantState } from '../types/assistant'

type Props = {
  state: AssistantState
  audioLevel: number
  onToggle: () => void
  size?: number
}

export function Orb({ state, audioLevel, onToggle, size = 340 }: Props) {
  const label = state === 'listening' ? 'Start listening' : 'Stop Jane'

  return (
    <div
      className={`orb-shell${size !== 340 ? ' orb-shell-compact' : ''}`}
      role="button"
      tabIndex={0}
      aria-label={label}
      onClick={onToggle}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault()
          onToggle()
        }
      }}
    >
      <OrbUI
        className="jane-orb"
        interactive={false}
        signal={{
          state,
          inputVolume: state === 'listening' ? audioLevel : 0,
          outputVolume: state === 'speaking' ? audioLevel : 0,
        }}
        size={size}
        theme="cloud"
      />
    </div>
  )
}
