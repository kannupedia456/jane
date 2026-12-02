import { Orb } from './Orb'
import { useAssistantState } from '../hooks/useAssistantState'
import './overlay-widget.css'

export function OverlayWidget() {
  const { state, audioLevel, error, partialTranscript, wakeConfidence, wakeAudioRms, toggleListening } = useAssistantState()
  const status = state === 'listening' ? 'Listening…' : state === 'thinking' ? 'Thinking…' : 'Speaking…'
  const compactError = error?.includes('No speech detected') ? 'Didn’t catch that. Tap to try again.' : error

  return (
    <main className="overlay-widget" aria-label="Jane floating assistant">
      <section className="overlay-widget-card">
        <div className="overlay-orb-wrap">
          <Orb state={state} audioLevel={audioLevel} onToggle={toggleListening} size={160} />
        </div>
        <p className="overlay-status" aria-live="polite">{compactError ?? partialTranscript ?? status}</p>
        <div className="overlay-diagnostics" aria-live="polite">
          <div className="overlay-confidence" aria-label="Hey Nova confidence">
            <span className="overlay-confidence-label">Hey Nova</span>
            <div className="overlay-confidence-bar">
              <div
                className="overlay-confidence-fill"
                style={{ width: `${Math.max(0, Math.min(100, (wakeConfidence ?? 0) * 100))}%` }}
              />
            </div>
            <span className="overlay-confidence-value">
              {wakeConfidence === null ? 'waiting' : wakeConfidence.toFixed(6)}
            </span>
          </div>
          <p className="overlay-audio-level">
            Mic RMS <strong>{wakeAudioRms === null ? 'waiting for audio' : wakeAudioRms.toFixed(5)}</strong>
          </p>
        </div>
      </section>
    </main>
  )
}
