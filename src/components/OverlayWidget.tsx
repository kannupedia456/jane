import { Orb } from './Orb'
import { useAssistantState } from '../hooks/useAssistantState'
import './overlay-widget.css'

export function OverlayWidget() {
  const {
    state,
    audioLevel,
    error,
    partialTranscript,
    wakeConfidence,
    wakeAudioRms,
    wakeFeatures,
    wakeMel,
    wakeEmb,
    wakeSelfTest,
    wakeInferenceError,
    toggleListening,
  } = useAssistantState()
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
          {typeof wakeSelfTest === 'number' ? (
            <p className="overlay-selftest">
              Self-test (zero input):{' '}
              <strong className={wakeSelfTest > 0 ? 'ok' : 'bad'}>
                {Number.isFinite(wakeSelfTest) ? wakeSelfTest.toFixed(6) : 'NaN'}
              </strong>
              {wakeSelfTest > 0 ? ' — inference OK' : ' — inference BROKEN (0/NaN)'}
            </p>
          ) : null}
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
          {wakeMel ? (
            <p className="overlay-features">
              Mel mean <strong>{wakeMel.mean.toFixed(2)}</strong> · min{' '}
              <strong>{wakeMel.min.toFixed(2)}</strong> · max{' '}
              <strong>{wakeMel.max.toFixed(2)}</strong>
            </p>
          ) : null}
          {wakeEmb ? (
            <p className="overlay-features">
              Emb mean <strong>{wakeEmb.mean.toFixed(3)}</strong> · min{' '}
              <strong>{wakeEmb.min.toFixed(3)}</strong> · max{' '}
              <strong>{wakeEmb.max.toFixed(3)}</strong>
            </p>
          ) : null}
          {wakeFeatures ? (
            <p className="overlay-features">
              Feat mean <strong>{wakeFeatures.mean.toFixed(2)}</strong> · min{' '}
              <strong>{wakeFeatures.min.toFixed(2)}</strong> · max{' '}
              <strong>{wakeFeatures.max.toFixed(2)}</strong>
            </p>
          ) : null}
          {wakeInferenceError ? (
            <p className="overlay-inference-error">Inference error: {wakeInferenceError}</p>
          ) : null}
        </div>
      </section>
    </main>
  )
}
