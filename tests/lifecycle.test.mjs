// Maintained speech-recognition lifecycle tests for the Jane assistant.
//
// Runs against the REAL compiled hook (src/hooks/useAssistantState.ts) with a
// mocked browser SpeechRecognition API, so the lifecycle is exercised
// deterministically without a microphone.
//
// Run: `npm test` (compiles src to tests/.build, then runs node:test).

import { test } from 'node:test'
import assert from 'node:assert'
import { useAssistantState } from './.build/hooks/useAssistantState.js'

const STUCK_MESSAGE = 'Speech recognition did not stop. Reload the page to continue.'

// ---------------------------------------------------------------------------
// Fake SpeechRecognition
// ---------------------------------------------------------------------------
class FakeRecognition {
  static instances = []
  static throwOnNextStart = false
  static throwOnNextStop = false
  static throwOnNextAbort = false

  constructor() {
    this.continuous = false
    this.interimResults = false
    this.lang = ''
    this.onstart = null
    this.onresult = null
    this.onerror = null
    this.onend = null
    this.started = false
    this.startCount = 0
    this.stopCount = 0
    this.abortCount = 0
    FakeRecognition.instances.push(this)
  }
  start() {
    if (FakeRecognition.throwOnNextStart) {
      FakeRecognition.throwOnNextStart = false
      throw new Error('InvalidStateError')
    }
    this.started = true
    this.startCount++
  }
  stop() {
    if (FakeRecognition.throwOnNextStop) {
      FakeRecognition.throwOnNextStop = false
      throw new Error('stop failed')
    }
    this.stopCount++
  }
  abort() {
    if (FakeRecognition.throwOnNextAbort) {
      FakeRecognition.throwOnNextAbort = false
      throw new Error('abort failed')
    }
    this.abortCount++
  }
}

// ---------------------------------------------------------------------------
// Timers
// ---------------------------------------------------------------------------
let timerQueue = []
let nextTimerId = 1

globalThis.window = {
  setTimeout(fn, ms) {
    const id = nextTimerId++
    timerQueue.push({ id, fn })
    return id
  },
  clearTimeout(id) {
    timerQueue = timerQueue.filter((t) => t.id !== id)
  },
}
globalThis.setTimeout = globalThis.window.setTimeout
globalThis.clearTimeout = globalThis.window.clearTimeout
globalThis.window.SpeechRecognition = FakeRecognition
globalThis.window.webkitSpeechRecognition = FakeRecognition

function flushTimers() {
  const pending = timerQueue.splice(0, timerQueue.length)
  for (const t of pending) t.fn()
}

// ---------------------------------------------------------------------------
// React hooks shim
// ---------------------------------------------------------------------------
let stateCells = []
let refCells = []
let currentCellIndex = 0
let effectCleanup = null
let effectRan = false

function resetHooks() {
  stateCells = []
  refCells = []
  currentCellIndex = 0
  effectCleanup = null
  effectRan = false
}

globalThis.__ReactShim = {
  useRef(initial) {
    if (refCells[currentCellIndex] === undefined) refCells[currentCellIndex] = { current: initial }
    return refCells[currentCellIndex++]
  },
  useState(initial) {
    if (stateCells[currentCellIndex] === undefined) stateCells[currentCellIndex] = initial
    const idx = currentCellIndex
    currentCellIndex++
    return [
      stateCells[idx],
      (v) => {
        stateCells[idx] = typeof v === 'function' ? v(stateCells[idx]) : v
      },
    ]
  },
  useCallback(fn) {
    return fn
  },
  useEffect(fn) {
    if (!effectRan) {
      effectCleanup = fn()
      effectRan = true
    }
    return fn
  },
}

// ---------------------------------------------------------------------------
// Harness helpers
// ---------------------------------------------------------------------------
let lastResult = null

function mount() {
  resetHooks()
  FakeRecognition.instances = []
  timerQueue = []
  lastResult = useAssistantState()
  return lastResult
}

// Re-run the hook to read fresh state after an action. Returns the latest api.
function render() {
  currentCellIndex = 0
  lastResult = useAssistantState()
  return lastResult
}

function emitResult(instance, text) {
  instance.onresult({ results: { length: 1, 0: { length: 1, 0: { transcript: text } } } })
}

// ---------------------------------------------------------------------------
// 1. Starting & stopping
// ---------------------------------------------------------------------------
test('1. initial state does not activate the microphone', () => {
  mount()
  assert.strictEqual(lastResult.state, 'listening')
  assert.strictEqual(FakeRecognition.instances.length, 0)
})

test('2. explicit listening activation creates one recognition instance', () => {
  const api = mount()
  api.toggleListening()
  assert.strictEqual(FakeRecognition.instances.length, 1)
})

test('3. rapid repeated clicks do not create duplicate instances', () => {
  const api = mount()
  api.toggleListening() // start -> starting
  api.toggleListening() // stop -> stopping
  api.toggleListening() // still stopping -> no new instance
  api.toggleListening()
  assert.strictEqual(FakeRecognition.instances.length, 1)
})

test('4. stopping recognition enters the stopping lifecycle', () => {
  const api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  api.toggleListening() // stop active -> stopping
  assert.strictEqual(inst.stopCount, 1)
  api.toggleListening() // cannot start while stopping
  assert.strictEqual(FakeRecognition.instances.length, 1)
})

test('5. a new session cannot start before the previous session onend', () => {
  const api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  api.toggleListening() // stop -> stopping
  api.toggleListening() // attempt new session
  assert.strictEqual(FakeRecognition.instances.length, 1)
  inst.onend() // confirm termination
  api.toggleListening()
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

// ---------------------------------------------------------------------------
// 2. Events
// ---------------------------------------------------------------------------
test('6. normal onend releases the old instance', () => {
  const api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  api.toggleListening() // stop
  inst.onend() // confirm
  api.toggleListening() // now allowed
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

test('7. delayed onend does not create overlapping sessions', () => {
  let api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  api.toggleListening() // stop -> stopping
  flushTimers() // watchdog fires but must NOT release the lock
  api = render()
  assert.strictEqual(lastResult.error, STUCK_MESSAGE)
  assert.strictEqual(FakeRecognition.instances.length, 1)
  inst.onend() // termination confirmed later
  api = render()
  assert.strictEqual(lastResult.error, null)
  api.toggleListening()
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

test('8. missing onend keeps the session blocked', () => {
  let api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  api.toggleListening() // stop
  flushTimers() // watchdog fires
  api = render()
  assert.strictEqual(lastResult.error, STUCK_MESSAGE)
  api.toggleListening() // still blocked
  assert.strictEqual(FakeRecognition.instances.length, 1)
})

test('9. stale onend cannot affect a newer session', () => {
  let api = mount()
  api.toggleListening()
  const inst1 = FakeRecognition.instances[0]
  inst1.onstart()
  const staleEnd = inst1.onend
  api.toggleListening() // stop inst1
  inst1.onend() // confirm inst1 termination
  api.toggleListening() // start inst2
  const inst2 = FakeRecognition.instances[1]
  inst2.onstart()
  staleEnd() // stale onend must not clear inst2
  api = render()
  assert.strictEqual(lastResult.state, 'listening')
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

test('10. stale onerror cannot affect a newer session', () => {
  let api = mount()
  api.toggleListening()
  const inst1 = FakeRecognition.instances[0]
  inst1.onstart()
  const staleError = inst1.onerror
  api.toggleListening() // stop inst1
  inst1.onend() // confirm
  api.toggleListening() // start inst2
  const inst2 = FakeRecognition.instances[1]
  inst2.onstart()
  staleError({ error: 'network' })
  api = render()
  assert.strictEqual(lastResult.state, 'listening')
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

// ---------------------------------------------------------------------------
// 3. Exceptions
// ---------------------------------------------------------------------------
test('11. synchronous start() exception is caught and allows retry', () => {
  FakeRecognition.throwOnNextStart = true
  let api = mount()
  api.toggleListening()
  api = render()
  assert.ok(lastResult.error && lastResult.error.includes('could not start'))
  assert.strictEqual(lastResult.state, 'listening')
  api.toggleListening() // retry works
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

test('12. synchronous stop() exception attempts alternative abort, keeps lock', () => {
  const api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  FakeRecognition.throwOnNextStop = true
  api.toggleListening() // stop -> stop() throws -> alternative abort()
  assert.strictEqual(inst.abortCount, 1)
  api.toggleListening() // lock still held
  assert.strictEqual(FakeRecognition.instances.length, 1)
  inst.onend()
  api.toggleListening()
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

test('13. synchronous abort() exception attempts alternative stop, keeps lock', () => {
  const api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  FakeRecognition.throwOnNextAbort = true
  api.setMockState('thinking') // releaseRecognition(true) -> abort throws -> alternative stop()
  assert.strictEqual(inst.stopCount, 1)
  api.setMockState('listening')
  api.toggleListening()
  assert.strictEqual(FakeRecognition.instances.length, 1)
  inst.onend()
  api.toggleListening()
  assert.strictEqual(FakeRecognition.instances.length, 2)
})

// ---------------------------------------------------------------------------
// 4. State transitions
// ---------------------------------------------------------------------------
test('14. transcript transitions to thinking', () => {
  let api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  emitResult(inst, 'hello')
  api = render()
  assert.strictEqual(lastResult.state, 'thinking')
})

test('15. thinking transitions to speaking', () => {
  let api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  emitResult(inst, 'hello')
  inst.onend() // confirm termination, clears watchdog
  api = render()
  assert.strictEqual(lastResult.state, 'thinking')
  flushTimers()
  api = render()
  assert.strictEqual(lastResult.state, 'speaking')
})

test('16. speaking returns to visual idle', () => {
  let api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  emitResult(inst, 'hello')
  inst.onend()
  flushTimers() // thinking -> speaking
  flushTimers() // speaking -> listening
  api = render()
  assert.strictEqual(lastResult.state, 'listening')
})

test('17. recognition events do not override thinking or speaking', () => {
  let api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  const staleResult = inst.onresult
  const staleError = inst.onerror
  emitResult(inst, 'hello')
  inst.onend()
  api = render()
  assert.strictEqual(lastResult.state, 'thinking')
  staleResult({ results: { length: 1, 0: { length: 1, 0: { transcript: 'again' } } } })
  staleError({ error: 'network' })
  api = render()
  assert.strictEqual(lastResult.state, 'thinking')
  flushTimers()
  api = render()
  assert.strictEqual(lastResult.state, 'speaking')
})

test('18. microphone remains inactive after speaking', () => {
  let api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  emitResult(inst, 'hello')
  inst.onend()
  flushTimers()
  flushTimers()
  api = render()
  assert.strictEqual(lastResult.state, 'listening')
  assert.strictEqual(FakeRecognition.instances.length, 1) // no auto-restart
})

// ---------------------------------------------------------------------------
// 5. Cleanup
// ---------------------------------------------------------------------------
test('19. component unmount during recognition aborts safely', () => {
  const api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  effectCleanup() // unmount
  assert.strictEqual(inst.abortCount, 1)
})

test('20. watchdog timer is cleared on confirmed termination', () => {
  const api = mount()
  api.toggleListening()
  const inst = FakeRecognition.instances[0]
  inst.onstart()
  api.toggleListening() // stop -> watchdog scheduled
  inst.onend() // finalize clears watchdog
  assert.strictEqual(timerQueue.length, 0)
})

test('21. old timer cannot modify a newer session', () => {
  let api = mount()
  api.toggleListening()
  const inst1 = FakeRecognition.instances[0]
  inst1.onstart()
  emitResult(inst1, 'hello') // schedules thinking -> speaking timer
  inst1.onend()
  api.toggleListening() // state=thinking -> stopListening (clears old timer)
  api.toggleListening() // state=listening -> start session 2
  assert.strictEqual(FakeRecognition.instances.length, 2)
  flushTimers() // old timer was cleared; must not force speaking
  api = render()
  assert.strictEqual(lastResult.state, 'listening')
})
