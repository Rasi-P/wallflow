import type { Account, AuthSessionTransport } from '../types/auth'
import type { UiThemePreference } from '../utils/uiTheme'

const workspaceOrigin = 'https://appassets.androidplatform.net'

type NativePort = {
  postMessage(message: string): void
  onmessage: ((event: MessageEvent<string>) => void) | null
}

export const isAndroidWorkspace = () => typeof window !== 'undefined' && window.location?.origin === workspaceOrigin

export function createWorkspaceBridge(port: NativePort, back: () => boolean) {
  const pending = new Map<number, (message: Record<string, unknown>) => void>()
  const listeners = new Set<(message: Record<string, unknown>) => void>()
  let id = 0
  let permission: NotificationPermission = 'default'

  port.onmessage = ({ data }) => {
    try {
      const message = JSON.parse(data) as Record<string, unknown>
      if (message.type === 'back') {
        port.postMessage(JSON.stringify({ type: 'back-result', id: message.id, handled: back() }))
      } else if (message.type === 'reply' && typeof message.id === 'number') pending.get(message.id)?.(message)
      else {
        if (message.type === 'permission') setPermission(message.permission)
        for (const listener of listeners) listener(message)
      }
    } catch { /* Ignore malformed platform messages. */ }
  }

  function setPermission(value: unknown) {
    if (value === 'granted' || value === 'denied' || value === 'default') permission = value
  }

  function request(type: string, values: Record<string, unknown> = {}, timeout = 25_000): Promise<unknown> {
    const sequence = ++id
    return new Promise((resolve, reject) => {
      const done = () => { clearTimeout(timer); pending.delete(sequence) }
      const timer = setTimeout(() => { done(); reject(new Error('WALLFLOW Android did not respond.')) }, timeout)
      pending.set(sequence, (reply) => {
        done()
        if (reply.ok === true) resolve(reply.value)
        else reject(new Error('WALLFLOW Android could not complete this action.'))
      })
      try { port.postMessage(JSON.stringify({ ...values, type, id: sequence })) }
      catch (error) { done(); reject(error) }
    })
  }

  return {
    request,
    appearance(preference: UiThemePreference) {
      try { port.postMessage(JSON.stringify({ type: 'appearance', preference })) } catch { /* The workspace may be closing. */ }
    },
    workspaceRevision(revision: string) {
      port.postMessage(JSON.stringify({ type: 'workspace-revision', revision }))
    },
    subscribe(listener: (message: Record<string, unknown>) => void) {
      listeners.add(listener)
      return () => { listeners.delete(listener) }
    },
    notifications: {
      get permission() { return permission },
      async requestPermission() {
        setPermission(await request('request-notifications', {}, 120_000))
        return permission
      },
      show(title: string, options: NotificationOptions) {
        if (permission !== 'granted') throw new Error('Notifications are disabled.')
        port.postMessage(JSON.stringify({ type: 'notification', title, tag: options.tag }))
      },
    },
  }
}

let bridge: ReturnType<typeof createWorkspaceBridge> | undefined
export function androidWorkspaceBridge() {
  if (!isAndroidWorkspace()) return undefined
  const port = (window as Window & { WallflowAndroid?: NativePort }).WallflowAndroid
  if (!port) return undefined
  return bridge ??= createWorkspaceBridge(port, () => !window.dispatchEvent(new Event('wallflow:android-back', { cancelable: true })))
}

type NativeCredential = { project: string; owner: string; accessToken: string; expiresAt: number }

export function createAndroidAuthApi(native: ReturnType<typeof createWorkspaceBridge>, project: string) {
  let pending: Promise<NativeCredential | null> | undefined
  function credential() {
    return pending ??= native.request('session').then((value) => {
      const session = value as NativeCredential | null
      if (session === null) return null
      if (session?.project !== project || typeof session.owner !== 'string' || !session.owner
        || typeof session.accessToken !== 'string' || !session.accessToken || !Number.isFinite(session.expiresAt)) {
        throw new Error('The Android session could not be verified.')
      }
      return session.expiresAt > Date.now() / 1000 ? session : null
    }).finally(() => { pending = undefined })
  }

  async function currentAccount(): Promise<Account | null> {
    const session = await credential()
    return session ? { id: session.owner, email: null, displayName: null } : null
  }

  const auth: AuthSessionTransport = {
    externalSession: true,
    currentAccount,
    offlineAccount: currentAccount,
    async signInWithGoogle() { await native.request('sign-in') },
    async exchangeCode() { throw new Error('Android handles Google sign-in.') },
    async signOut() { await native.request('sign-out') },
    subscribe(onChange) {
      return native.subscribe(({ type, owner }) => {
        if (type !== 'session-changed') return
        if (typeof owner === 'string' && owner) onChange('SIGNED_IN', owner)
        else if (owner === null) onChange('SIGNED_OUT', null)
      })
    },
  }

  return { auth, async accessToken() { return (await credential())?.accessToken ?? null } }
}
