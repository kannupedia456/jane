import { AssistantWidget } from './components/AssistantWidget'
import { OverlayWidget } from './components/OverlayWidget'

export default function App() {
  const params = new URLSearchParams(window.location.search)
  const isOverlay = params.get('overlay') === '1' || window.location.hash === '#overlay'
  return isOverlay ? <OverlayWidget /> : <AssistantWidget />
}
