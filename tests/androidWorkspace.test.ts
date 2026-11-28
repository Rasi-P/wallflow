import assert from 'node:assert/strict'
import test from 'node:test'
import { createAndroidAuthApi, createWorkspaceBridge } from '../src/native/androidWorkspace.ts'

function fixture(handle: (message: Record<string, unknown>) => unknown, back = () => true) {
  const sent: Record<string, unknown>[] = []
  const port = {
    onmessage: null as ((event: MessageEvent<string>) => void) | null,
    postMessage(text: string) {
      const message = JSON.parse(text)
      sent.push(message)
      if (message.type !== 'back-result' && typeof message.id === 'number') {
        receive({ type: 'reply', id: message.id, ok: true, value: handle(message) })
      }
    },
  }
  const receive = (message: unknown) => port.onmessage?.({ data: JSON.stringify(message) } as MessageEvent<string>)
  return { bridge: createWorkspaceBridge(port, back), receive, sent }
}

test('the Android workspace holds no refresh token and rejects expired or different-project credentials', async () => {
  const project = 'https://workspace.example'
  let session = { project, owner: 'owner-a', accessToken: 'access-fixture', expiresAt: Date.now() / 1000 + 60 }
  const { bridge, sent } = fixture(() => session)
  const { auth, accessToken } = createAndroidAuthApi(bridge, project)
  assert.deepEqual(await Promise.all([auth.currentAccount(), accessToken()]), [
    { id: 'owner-a', displayName: null, email: null }, 'access-fixture',
  ])
  assert.equal(sent.length, 1)
  session = { ...session, expiresAt: 1 }
  assert.equal(await auth.offlineAccount?.(), null)
  session = { ...session, project: 'https://other.example' }
  await assert.rejects(accessToken(), /could not be verified/)
})

test('the Android bridge delegates sign-in and sign-out and separates native navigation and permissions', async () => {
  const { bridge, receive, sent } = fixture(() => 'granted')
  const { auth } = createAndroidAuthApi(bridge, 'https://workspace.example')
  const changes: (string | null)[] = []
  const unsubscribe = auth.subscribe((_event, owner) => changes.push(owner))
  await auth.signInWithGoogle('https://unused.example/auth/callback')
  receive({ type: 'session-changed', owner: 'owner-a' })
  await auth.signOut()
  receive({ type: 'session-changed', owner: null })
  unsubscribe()
  receive({ type: 'session-changed', owner: 'ignored' })
  assert.deepEqual(changes, ['owner-a', null])
  assert.deepEqual(sent.map(({ type }) => type), ['sign-in', 'sign-out'])
  assert.equal(await bridge.notifications.requestPermission(), 'granted')
  receive({ type: 'back', id: -1 })
  assert.deepEqual(sent.at(-1), { type: 'back-result', id: -1, handled: true })
})
