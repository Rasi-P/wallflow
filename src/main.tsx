import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './styles/globals.css'
import './styles/auth.css'
import './styles/mobile.css'
import './styles/dark.css'
import './styles/viewport.css'
import { rememberCaptureLink } from './pwa/captureLink'
import { PwaUpdates } from './pwa/PwaControls'
import SupabaseGate from './app/SupabaseGate.tsx'
import { androidWorkspaceBridge, isAndroidWorkspace } from './native/androidWorkspace'
import { AndroidUpdateProvider } from './native/androidUpdates'
import { installUiTheme } from './utils/uiTheme'
import { installVisibleViewport } from './utils/visibleViewport'

rememberCaptureLink()
installUiTheme((preference) => androidWorkspaceBridge()?.appearance(preference))
installVisibleViewport()

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <AndroidUpdateProvider><SupabaseGate /></AndroidUpdateProvider>
    {!isAndroidWorkspace() && <PwaUpdates />}
  </StrictMode>,
)
