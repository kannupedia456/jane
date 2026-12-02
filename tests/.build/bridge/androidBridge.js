const listeners = new Set();
export function sendToAndroid(event) {
    window.JaneAndroid?.postMessage(JSON.stringify(event));
}
export function subscribeToAssistantEvents(handler) {
    listeners.add(handler);
    return () => {
        listeners.delete(handler);
    };
}
export function receiveFromAndroid(event) {
    listeners.forEach((listener) => listener(event));
}
export function setMockState(state) {
    receiveFromAndroid({ type: 'state', state });
}
export function isAndroidBridgeAvailable() {
    return typeof window !== 'undefined' && Boolean(window.JaneAndroid);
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
    const w = window;
    if (typeof w.receiveFromAndroid === 'function')
        return;
    w.receiveFromAndroid = (raw) => {
        try {
            const event = typeof raw === 'string' ? JSON.parse(raw) : raw;
            if (event && typeof event === 'object' && typeof event.type === 'string') {
                receiveFromAndroid(event);
            }
        }
        catch {
            // Ignore malformed messages from the native host.
        }
    };
}
