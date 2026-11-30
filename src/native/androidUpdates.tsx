import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import { Download, RefreshCw } from 'lucide-react'
import { Modal } from '../components/ui/Modal'
import { persistAccountDraft } from '../stores/linkedBoard'
import { useWallStore } from '../stores/wallStore'
import { androidWorkspaceBridge } from './androidWorkspace'
import './androidUpdates.css'

type UpdateState = {
  status: 'disabled' | 'idle' | 'checking' | 'current' | 'available' | 'downloading' | 'verifying' | 'ready' | 'installing' | 'canceled' | 'error'
  installedVersion: string
  latestVersion: string | null
  updateVersion: string | null
  releaseNotes: string[]
  size: number
  bytes: number
  permission: boolean
  canInstall: boolean
  prompt: boolean
  message: string | null
}

const labels: Record<UpdateState['status'], string> = {
  disabled: 'APK updates are unavailable in this build.',
  idle: 'Check for a new APK release.',
  checking: 'Checking for updates…',
  current: 'WALLFLOW is up to date.',
  available: 'An optional update is available.',
  downloading: 'Downloading update…',
  verifying: 'Verifying the APK…',
  ready: 'The verified update is ready to install.',
  installing: 'Waiting for Android’s installation confirmation…',
  canceled: 'Update canceled.',
  error: 'The update couldn’t finish.',
}

const isTransferring = (status: UpdateState['status']) => status === 'downloading' || status === 'verifying'
const megabytes = (bytes: number) => `${(bytes / (1024 * 1024)).toFixed(1)} MB`

type Action = 'check' | 'later' | 'download' | 'cancel' | 'install' | 'permission'

const UpdateContext = createContext<{
  state: UpdateState
  error: string
  act: (action: Action) => Promise<void>
} | null>(null)

function UpdateActions({ dialog = false }: { dialog?: boolean }) {
  const update = useContext(UpdateContext)
  if (!update) return null
  const { state, act } = update
  const { status } = state
  const busy = status === 'checking' || isTransferring(status) || status === 'installing'
  return <div className="android-update-actions">
    {!dialog && status !== 'disabled' &&
      <button type="button" className="text-button" disabled={busy || state.canInstall} onClick={() => { void act('check') }}>
        <RefreshCw size={16} /> Check for Updates
      </button>}
    {isTransferring(status) && <button type="button" className="text-button" onClick={() => { void act('cancel') }}>Cancel Download</button>}
    {state.canInstall && !state.permission && <button type="button" className="primary-button" onClick={() => { void act('permission') }}>Open Android Settings</button>}
    {state.canInstall && state.permission && <button type="button" className="primary-button" onClick={() => { void act('install') }}>Continue to Install</button>}
    {state.canInstall && !busy && <button type="button" className="text-button" onClick={() => { void act('cancel') }}>Cancel Update</button>}
    {!busy && !state.canInstall && state.updateVersion && status !== 'disabled' &&
      <button type="button" className="primary-button" onClick={() => { void act('download') }}>
        <Download size={16} /> {status === 'error' || status === 'canceled' ? 'Retry Download' : 'Update Now'}
      </button>}
    {dialog && !busy && <button type="button" className="text-button" onClick={() => { void act('later') }}>Later</button>}
  </div>
}

function UpdateStatus({ includeNotes = false }: { includeNotes?: boolean }) {
  const update = useContext(UpdateContext)
  if (!update) return null
  const { state, error } = update
  return <>
    <p className="android-update-status" role={error || state.status === 'error' ? 'alert' : 'status'}>
      {error || state.message || labels[state.status]}
    </p>
    {state.canInstall && !state.permission && <p className="android-update-help">
      In Android Settings, allow installations from WALLFLOW. Return here, then choose Continue to Install.
    </p>}
    {isTransferring(state.status) && state.size > 0 &&
      <div className="android-update-progress">
        <progress aria-label="APK download progress" value={state.bytes} max={state.size} />
        <span>{megabytes(state.bytes)} of {megabytes(state.size)}</span>
      </div>}
    {includeNotes && state.releaseNotes.length > 0 && <div className="android-update-notes">
      <h3>What’s new</h3><ul>{state.releaseNotes.map((note, index) => <li key={index}>{note}</li>)}</ul>
    </div>}
  </>
}

export function AndroidUpdateSettings() {
  const update = useContext(UpdateContext)
  if (!update) return null
  const { state } = update
  return <section className="settings-account android-update-settings" aria-label="Android app updates">
    <h3>Android app updates</h3>
    <dl>
      <div><dt>Installed</dt><dd>{state.installedVersion}</dd></div>
      <div><dt>Latest available</dt><dd>{state.latestVersion ?? '—'}</dd></div>
    </dl>
    <UpdateStatus includeNotes={Boolean(state.updateVersion) && !state.prompt} />
    <UpdateActions />
  </section>
}

export function AndroidUpdateProvider({ children }: { children: ReactNode }) {
  const native = androidWorkspaceBridge()
  return native ? <NativeUpdateProvider native={native}>{children}</NativeUpdateProvider> : children
}

type NativeBridge = NonNullable<ReturnType<typeof androidWorkspaceBridge>>

function NativeUpdateProvider({ native, children }: { native: NativeBridge; children: ReactNode }) {
  const wallBusy = useWallStore((wall) => Boolean(wall.editingId || wall.draggingId))
  const [state, setState] = useState<UpdateState | null>(null)
  const [error, setError] = useState('')
  const installAfterDownload = useRef(false)
  const requestingInstall = useRef(false)

  useEffect(() => {
    let active = true
    const unsubscribe = native.subscribe((message) => {
      if (message.type === 'apk-update' && message.state) setState(message.state as UpdateState)
    })
    void native.request('update-state').then((value) => { if (active && value) setState(value as UpdateState) }).catch(() => {})
    return () => { active = false; unsubscribe() }
  }, [native])

  const act = useCallback(async (action: Action) => {
    setError('')
    if (action === 'later' || action === 'cancel') installAfterDownload.current = false
    if (action === 'download') installAfterDownload.current = true
    if (action === 'install') {
      if (requestingInstall.current) return
      requestingInstall.current = true
    }
    try {
      if (action === 'install') {
        const saved = await persistAccountDraft()
        const wall = useWallStore.getState()
        if (wall.editingId || wall.draggingId || document.querySelector('.capture-dialog[open]')) {
          setError('Finish editing before installing the update.')
          return
        }
        if (!saved) {
          setError('WALLFLOW couldn’t save your current draft on this device. Recover your draft, then try the update again.')
          return
        }
      }
      await native.request(`update-${action}`)
    } catch {
      if (action === 'download') installAfterDownload.current = false
      setError('WALLFLOW Android couldn’t complete this action. Try again.')
    } finally {
      if (action === 'install') requestingInstall.current = false
    }
  }, [native])

  useEffect(() => {
    if (!state || !installAfterDownload.current) return
    if (state.status === 'error' || state.status === 'canceled') installAfterDownload.current = false
    if (state.status === 'ready') {
      installAfterDownload.current = false
      if (state.permission && document.visibilityState === 'visible') void act('install')
    }
  }, [state, act])

  const showPrompt = state?.prompt && !wallBusy

  useEffect(() => {
    if (!showPrompt) return
    const back = (event: Event) => {
      event.preventDefault()
      event.stopImmediatePropagation()
      void act('later')
    }
    window.addEventListener('wallflow:android-back', back, true)
    return () => window.removeEventListener('wallflow:android-back', back, true)
  }, [showPrompt, act])

  if (!state) return children
  return <UpdateContext.Provider value={{ state, error, act }}>
    {children}
    {showPrompt && state.updateVersion && <Modal title="WALLFLOW update available"
      className="android-update-dialog" onClose={() => { void act('later') }}>
      <p className="android-update-version">Version {state.updateVersion}</p>
      <UpdateStatus includeNotes />
      <UpdateActions dialog />
    </Modal>}
  </UpdateContext.Provider>
}
