import { Orb } from './Orb'
import { StatusText } from './StatusText'
import { useAssistantState } from '../hooks/useAssistantState'

export function AssistantWidget() {
  const { state, audioLevel, error, toggleListening } = useAssistantState()

  return (
    <main className="assistant-widget">
      <section className="assistant-card" aria-label="Jane voice assistant">
        <Orb state={state} audioLevel={audioLevel} onToggle={toggleListening} />
        <StatusText state={state} />
        {error ? (
          <p className="error-text" role="status">
            {error}
          </p>
        ) : null}
      </section>
    </main>
  )
}
