export type AssistantState = 'listening' | 'thinking' | 'speaking'

export type AssistantEvent =
  | { type: 'state'; state: AssistantState }
  | { type: 'transcript'; text: string }
  | { type: 'partialTranscript'; text: string }
  | { type: 'response'; text: string }
  | { type: 'audioLevel'; level: number }
  | { type: 'error'; message: string }
  | { type: 'wakeWordStatus'; enabled: boolean; threshold: number; modelLoaded: boolean; selfTest?: number; error?: string }
  | { type: 'wakeWordConfidence'; value: number; featureMean?: number; featureMin?: number; featureMax?: number; featureStd?: number; melMean?: number; melMin?: number; melMax?: number; embMean?: number; embMin?: number; embMax?: number; error?: string | null }
  | { type: 'wakeWordAudioLevel'; rms: number }

export type AssistantEventHandler = (event: AssistantEvent) => void

/**
 * Commands the frontend sends to the native Android host (JS -> Kotlin).
 * These are validated on the native side; unknown/malformed commands are
 * ignored safely.
 */
export type NativeCommand =
  | { type: 'startListening' }
  | { type: 'stopListening' }
  | { type: 'speak'; text: string }
  | { type: 'setWakeWordEnabled'; enabled: boolean }
  | { type: 'setWakeWordThreshold'; threshold: number }
  | { type: 'getWakeWordStatus' }
