// Redirects the compiled hook's `import ... from 'react'` to the test harness's
// React hooks shim (defined in tests/lifecycle.test.mjs as globalThis.__ReactShim).
export function useRef(initial) {
  return globalThis.__ReactShim.useRef(initial)
}
export function useState(initial) {
  return globalThis.__ReactShim.useState(initial)
}
export function useCallback(fn) {
  return globalThis.__ReactShim.useCallback(fn)
}
export function useEffect(fn) {
  return globalThis.__ReactShim.useEffect(fn)
}
export function useMemo(fn) {
  return fn()
}
export default {
  useRef,
  useState,
  useCallback,
  useEffect,
  useMemo,
}
