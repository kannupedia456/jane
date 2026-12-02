import React from 'react'
import ReactDOM from 'react-dom/client'
import App from './App'
import { installNativeEventHook } from './bridge/androidBridge'
import './index.css'

// Expose window.receiveFromAndroid so the native Android host can push events
// into React. Safe to call before render; idempotent.
installNativeEventHook()

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
)
