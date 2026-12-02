import type { AssistantState } from '../types/assistant'

const labels: Record<AssistantState, string> = {
  listening: 'I’m Listening',
  thinking: 'Thinking...',
  speaking: 'Speaking...',
}

export function StatusText({ state }: { state: AssistantState }) {
  return <p className="status-text" aria-live="polite">{labels[state]}</p>
}
