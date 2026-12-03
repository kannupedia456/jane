import { useCallback, useEffect, useRef, useState } from 'react'
import {
  isAndroidBridgeAvailable,
  receiveFromAndroid,
  sendToAndroid,
  subscribeToAssistantEvents,
} from '../bridge/androidBridge'
import type { AssistantState } from '../types/assistant'

type RecognitionErrorCode =
  | 'not-allowed'
  | 'service-not-allowed'
  | 'audio-capture'
  | 'network'
  | 'no-speech'
  | 'aborted'
  | 'language-not-supported'
  | string

type RecognitionResult = { transcript: string }
type RecognitionResultList = { length: number; [index: number]: RecognitionResult }
type RecognitionEvent = { results: { length: number; [index: number]: RecognitionResultList } }
type RecognitionErrorEvent = { error: RecognitionErrorCode; message?: string }

type SpeechRecognitionInstance = {
  continuous: boolean
  interimResults: boolean
  lang: string
  onstart: (() => void) | null
  onresult: ((event: RecognitionEvent) => void) | null
  onerror: ((event: RecognitionErrorEvent) => void) | null
  onend: (() => void) | null
  start: () => void
  stop: () => void
  abort: () => void
  terminationRequested?: boolean
}

type SpeechRecognitionConstructor = new () => SpeechRecognitionInstance

declare global {
  interface Window {
    SpeechRecognition?: SpeechRecognitionConstructor
    webkitSpeechRecognition?: SpeechRecognitionConstructor
  }
}

const ERROR_MESSAGES: Record<string, string> = {
  'not-allowed': 'Microphone permission denied.',
  'service-not-allowed': 'Speech recognition is not permitted.',
  'audio-capture': 'No microphone was found.',
  network: 'Network error. Check your connection.',
  'no-speech': 'No speech detected. Tap to try again.',
  'language-not-supported': 'Speech language is not supported.',
}

const STUCK_MESSAGE = 'Speech recognition did not stop. Reload the page to continue.'

const THINKING_MS = 1100
const SPEAKING_MS = 1400

/**
 * Internal recognition lifecycle. This is NOT a primary UI state — the UI
 * always uses one of `listening | thinking | speaking`.
 */
type Lifecycle = 'idle' | 'starting' | 'active' | 'stopping'

export function useAssistantState() {
  const [state, setState] = useState<AssistantState>('listening')
  const [audioLevel, setAudioLevel] = useState(0)
  const [error, setError] = useState<string | null>(null)
  const [partialTranscript, setPartialTranscript] = useState<string | null>(null)
  const [wakeConfidence, setWakeConfidence] = useState<number | null>(null)
  const [wakeAudioRms, setWakeAudioRms] = useState<number | null>(null)
  const [wakeFeatures, setWakeFeatures] = useState<{ mean: number; min: number; max: number } | null>(null)
  const [wakeMel, setWakeMel] = useState<{ mean: number; min: number; max: number } | null>(null)
  const [wakeEmb, setWakeEmb] = useState<{ mean: number; min: number; max: number } | null>(null)
  const [wakeSelfTest, setWakeSelfTest] = useState<number | null>(null)
  const [wakeInferenceError, setWakeInferenceError] = useState<string | null>(null)

  const stateRef = useRef<AssistantState>('listening')
  const recognitionRef = useRef<SpeechRecognitionInstance | null>(null)
  const lifecycleRef = useRef<Lifecycle>('idle')
  const timersRef = useRef<number[]>([])
  const stopFallbackRef = useRef<number | null>(null)
  const sessionRef = useRef(0)
  const mountedRef = useRef(true)

  const applyState = useCallback((next: AssistantState, notifyAndroid = true) => {
    stateRef.current = next
    if (!mountedRef.current) return
    setState(next)
    if (notifyAndroid) sendToAndroid({ type: 'state', state: next })
  }, [])

  const clearTimers = useCallback(() => {
    timersRef.current.forEach((id) => window.clearTimeout(id))
    timersRef.current = []
  }, [])

  const clearStopFallback = useCallback(() => {
    if (stopFallbackRef.current !== null) {
      window.clearTimeout(stopFallbackRef.current)
      stopFallbackRef.current = null
    }
  }, [])

  const schedule = useCallback((callback: () => void, delay: number) => {
    const id = window.setTimeout(() => {
      timersRef.current = timersRef.current.filter((timer) => timer !== id)
      callback()
    }, delay)
    timersRef.current.push(id)
  }, [])

  /**
   * Transition the session to `stopping` and request the browser to stop.
   * The lifecycle stays `stopping` until the browser CONFIRMS termination via
   * `onend` — a timeout or exception is never treated as proof that the
   * session stopped, so a new session cannot start while the previous one is
   * still tearing down. Safe to call repeatedly; never throws.
   */
  const releaseRecognition = useCallback((abort: boolean) => {
    const instance = recognitionRef.current
    if (!instance) return

    // Invalidate every handler of this instance so stale events are ignored.
    sessionRef.current++
    instance.onstart = null
    instance.onresult = null
    instance.onerror = null
    lifecycleRef.current = 'stopping'

    // Confirm actual termination. Called ONLY by `onend` — never by a timeout
    // or an exception. Releases the lock only when the browser confirms stop.
    const finalize = () => {
      clearStopFallback()
      if (recognitionRef.current !== instance) return
      recognitionRef.current = null
      lifecycleRef.current = 'idle'
      if (mountedRef.current) {
        if (stateRef.current === 'listening') setAudioLevel(0)
        // Clear the stuck-session warning once termination is confirmed.
        setError((prev) => (prev === STUCK_MESSAGE ? null : prev))
      }
    }

    instance.onend = finalize

    // Watchdog: if `onend` never arrives, report a stuck session. It NEVER
    // releases the recognition lock — the lifecycle stays `stopping`, so no
    // overlapping instance can start.
    clearStopFallback()
    stopFallbackRef.current = window.setTimeout(() => {
      stopFallbackRef.current = null
      if (recognitionRef.current !== instance) return
      if (mountedRef.current) {
        setError(STUCK_MESSAGE)
        receiveFromAndroid({ type: 'error', message: STUCK_MESSAGE })
      }
    }, 2000)

    // Request termination. If the browser throws, attempt a safe alternative.
    // We never finalize here — the lock stays held until `onend` confirms.
    if (!instance.terminationRequested) {
      instance.terminationRequested = true
      try {
        if (abort) instance.abort()
        else instance.stop()
      } catch {
        try {
          if (abort) instance.stop()
          else instance.abort()
        } catch {
          // Both termination paths failed. Keep the lifecycle locked; the
          // watchdog will report the stuck session.
        }
      }
    }
  }, [clearStopFallback])

  const finishSession = useCallback(() => {
    clearTimers()
    releaseRecognition(false)
    setAudioLevel(0)
    applyState('listening')
  }, [applyState, clearTimers, releaseRecognition])

  const stopListening = useCallback(() => {
    clearTimers()
    if (isAndroidBridgeAvailable()) {
      lifecycleRef.current = 'idle'
      setAudioLevel(0)
      setError(null)
      applyState('listening')
      sendToAndroid({ type: 'stopListening' })
      return
    }
    if (lifecycleRef.current === 'starting' || lifecycleRef.current === 'active') {
      lifecycleRef.current = 'stopping'
    }
    releaseRecognition(false)
    setAudioLevel(0)
    setError(null)
    applyState('listening')
  }, [applyState, clearTimers, releaseRecognition])

  const startListening = useCallback(() => {
    // Synchronous guard: prevents a second instance while one is starting or
    // active, before the browser has fired `onstart`.
    if (lifecycleRef.current !== 'idle') return

    // Native Android mode: delegate recognition to the Kotlin host instead of
    // the browser SpeechRecognition API (which is unavailable in WebView).
    if (isAndroidBridgeAvailable()) {
      lifecycleRef.current = 'starting'
      clearTimers()
      setError(null)
      setAudioLevel(0)
      applyState('listening')
      sendToAndroid({ type: 'startListening' })
      return
    }

    const Recognition = window.SpeechRecognition ?? window.webkitSpeechRecognition
    if (!Recognition) {
      setError('Speech recognition is unavailable in this browser.')
      return
    }
    // If an unconfirmed instance already exists, release it and stop. Never
    // create a new instance in the same execution — a new session is only
    // allowed after the previous one confirms termination via `onend`.
    if (recognitionRef.current) {
      releaseRecognition(true)
      return
    }
    clearTimers()
    setError(null)
    setPartialTranscript(null)
    setAudioLevel(0)

    // Mark as starting synchronously, BEFORE creating/starting the instance.
    lifecycleRef.current = 'starting'

    let instance: SpeechRecognitionInstance
    try {
      instance = new Recognition()
    } catch {
      lifecycleRef.current = 'idle'
      setError('Speech recognition could not start.')
      receiveFromAndroid({ type: 'error', message: 'Speech recognition could not start.' })
      return
    }

    recognitionRef.current = instance
    instance.continuous = false
    instance.interimResults = false
    instance.lang = 'en-US'

    const session = ++sessionRef.current

    instance.onstart = () => {
      if (session !== sessionRef.current) return
      if (recognitionRef.current !== instance) return
      lifecycleRef.current = 'active'
      applyState('listening')
    }

    instance.onresult = (event) => {
      if (session !== sessionRef.current) return
      if (recognitionRef.current !== instance) return
      if (stateRef.current !== 'listening') return
      const first = event.results?.[0]
      const transcript = first?.[0]?.transcript?.trim() ?? ''
      if (!transcript) return
      clearTimers()
      releaseRecognition(false)
      setAudioLevel(0)
      receiveFromAndroid({ type: 'transcript', text: transcript })
      sendToAndroid({ type: 'transcript', text: transcript })
      applyState('thinking')
      schedule(() => {
        if (stateRef.current !== 'thinking') return
        applyState('speaking')
        setAudioLevel(0.55)
        schedule(() => {
          if (stateRef.current !== 'speaking') return
          finishSession()
        }, SPEAKING_MS)
      }, THINKING_MS)
    }

    instance.onerror = (event) => {
      if (session !== sessionRef.current) return
      if (recognitionRef.current !== instance) return
      const code = event?.error ?? 'unknown'
      clearTimers()
      // `aborted` is a normal consequence of us cancelling; clean up silently.
      releaseRecognition(code === 'aborted')
      setAudioLevel(0)
      if (code === 'aborted') return
      const message = ERROR_MESSAGES[code] ?? 'Speech recognition stopped unexpectedly.'
      setError(message)
      receiveFromAndroid({ type: 'error', message })
      if (stateRef.current !== 'thinking' && stateRef.current !== 'speaking') {
        applyState('listening')
      }
    }

    instance.onend = () => {
      // Never clear a newer instance, never reset state, never restart.
      if (recognitionRef.current !== instance) return
      recognitionRef.current = null
      lifecycleRef.current = 'idle'
      if (stateRef.current === 'listening') setAudioLevel(0)
    }

    applyState('listening')
    try {
      instance.start()
    } catch {
      // The session never started; finalize immediately so the user can retry.
      clearStopFallback()
      if (recognitionRef.current === instance) {
        recognitionRef.current = null
        lifecycleRef.current = 'idle'
      }
      instance.onstart = null
      instance.onresult = null
      instance.onerror = null
      instance.onend = null
      setError('Speech recognition could not start.')
      receiveFromAndroid({ type: 'error', message: 'Speech recognition could not start.' })
    }
  }, [applyState, clearTimers, clearStopFallback, finishSession, releaseRecognition, schedule])

  const toggleListening = useCallback(() => {
    const busy = stateRef.current === 'thinking' || stateRef.current === 'speaking'
    const inSession = lifecycleRef.current === 'starting' || lifecycleRef.current === 'active'
    if (inSession || busy) stopListening()
    else startListening()
  }, [startListening, stopListening])

  const setMockState = useCallback((next: AssistantState) => {
    clearTimers()
    releaseRecognition(true)
    setAudioLevel(next === 'speaking' ? 0.55 : 0)
    setError(null)
    applyState(next, false)
  }, [applyState, clearTimers, releaseRecognition])

  useEffect(() => {
    mountedRef.current = true
    const unsubscribe = subscribeToAssistantEvents((event) => {
      if (event.type === 'state') applyState(event.state, false)
      else if (event.type === 'audioLevel') setAudioLevel(Math.max(0, Math.min(1, Number.isFinite(event.level) ? event.level : 0)))
      else if (event.type === 'transcript') {
        if (isAndroidBridgeAvailable()) {
          // Native mode: the host owns recognition, but React drives the UI
          // transition sequence (thinking -> speaking -> listening) so the
          // timing stays identical to the browser flow.
          clearTimers()
          applyState('thinking', false)
          schedule(() => {
            if (stateRef.current !== 'thinking') return
            applyState('speaking', false)
            setAudioLevel(0.55)
            schedule(() => {
              if (stateRef.current !== 'speaking') return
              applyState('listening')
              setAudioLevel(0)
              lifecycleRef.current = 'idle'
            }, SPEAKING_MS)
          }, THINKING_MS)
        } else {
          applyState('thinking', false)
        }
      } else if (event.type === 'partialTranscript') {
        setPartialTranscript(event.text)
        setError(null)
      } else if (event.type === 'response') applyState('speaking', false)
      else if (event.type === 'wakeWordConfidence') {
        setWakeConfidence(Number.isFinite(event.value) ? Math.max(0, Math.min(1, event.value)) : 0)
        setWakeInferenceError(event.error ?? null)
        if (typeof event.featureMean === 'number') {
          setWakeFeatures({
            mean: event.featureMean,
            min: event.featureMin ?? 0,
            max: event.featureMax ?? 0,
          })
        }
        if (typeof event.melMean === 'number') {
          setWakeMel({ mean: event.melMean, min: event.melMin ?? 0, max: event.melMax ?? 0 })
        }
        if (typeof event.embMean === 'number') {
          setWakeEmb({ mean: event.embMean, min: event.embMin ?? 0, max: event.embMax ?? 0 })
        }
      } else if (event.type === 'wakeWordStatus') {
        if (typeof event.selfTest === 'number') setWakeSelfTest(event.selfTest)
      } else if (event.type === 'wakeWordAudioLevel') {
        setWakeAudioRms(Number.isFinite(event.rms) ? Math.max(0, event.rms) : 0)
      } else if (event.type === 'error') {
        setError(event.message)
        if (isAndroidBridgeAvailable()) {
          // A native failure (e.g. permission denied) ends the session: return
          // the UI to the resting listening state instead of leaving it stuck
          // in thinking/speaking.
          lifecycleRef.current = 'idle'
          applyState('listening', false)
        }
      }
    })
    return () => {
      unsubscribe()
      mountedRef.current = false
      clearTimers()
      releaseRecognition(true)
      clearStopFallback()
    }
  }, [applyState, clearTimers, clearStopFallback, releaseRecognition])

  return { state, audioLevel, error, partialTranscript, wakeConfidence, wakeAudioRms, wakeFeatures, wakeMel, wakeEmb, wakeSelfTest, wakeInferenceError, toggleListening, setMockState }
}
