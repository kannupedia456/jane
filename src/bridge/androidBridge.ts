import type { AssistantEvent, AssistantEventHandler, AssistantState, NativeCommand } from '../types/assistant'

type JaneAndroidBridge = {
  postMessage: (message: string) => void
}

declare global {
  interface Window {
    JaneAndroid?: JaneAndroidBridge
  }
}

const listeners = new Set<AssistantEventHandler>()

export function sendToAndroid(event: AssistantEvent | NativeCommand) {
  window.JaneAndroid?.postMessage(JSON.stringify(event))
}

export function subscribeToAssistantEvents(handler: AssistantEventHandler) {
  listeners.add(handler)
  return () => {
    listeners.delete(handler)
  }
}

export function receiveFromAndroid(event: AssistantEvent) {
  listeners.forEach((listener) => {
    try {
      listener(event)
    } catch {
      // A single bad listener must never bring down the page.
    }
  })
}

export function setMockState(state: AssistantState) {
  receiveFromAndroid({ type: 'state', state })
}

export function isAndroidBridgeAvailable() {
  return typeof window !== 'undefined' && Boolean(window.JaneAndroid)
}

/**
 * Install the native -> React event hook on `window.receiveFromAndroid`.
 *
 * The Android host calls this function (via evaluateJavascript) to push
 * structured events into the React app. It accepts either a JSON string or an
 * already-parsed object, and silently ignores malformed input so a bad native
 * message can never crash the page.
 */
export function installNativeEventHook() {
  const w = window as unknown as Record<string, unknown>
  if (typeof w.receiveFromAndroid === 'function') return
  w.receiveFromAndroid = (raw: string | AssistantEvent) => {
    try {
      const event = typeof raw === 'string' ? JSON.parse(raw) : raw
      if (event && typeof event === 'object' && typeof (event as AssistantEvent).type === 'string') {
        receiveFromAndroid(event as AssistantEvent)
      }
    } catch {
      // Ignore malformed messages from the native host.
    }
  }
}
