import { useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Check } from 'lucide-react'
import { useStore } from 'zustand'
import { NoteEditor } from '../components/sticky-note/NoteEditor'
import { createBoardStore } from '../stores/boardStore'
import type { StickyNoteData } from '../types/wall'
import { hasTaskDetails } from '../utils/noteTasks'
import '../styles/globals.css'
import '../styles/mobile.css'
import './androidWidget.css'

type WidgetMessage =
  | { type: 'account'; signedIn: boolean; dark: boolean }
  | { type: 'error'; message: string }

interface WidgetPort {
  postMessage: (value: string) => void
  onmessage: ((event: MessageEvent<string>) => void) | null
}

const port = (window as Window & { WallflowWidget?: WidgetPort }).WallflowWidget
const draft = createBoardStore({ blank: true })
draft.getState().setNoteDefaults({ color: 'cream' })
draft.getState().addNote()
draft.setState({ showTaskDetails: true })

function hasNoteContent(note: StickyNoteData) {
  return Boolean(note.title.trim() || note.body.trim() || hasTaskDetails(note) || note.reminder || note.doodle)
}

function WidgetComposer() {
  const anchor = useRef<HTMLDivElement>(null)
  const card = useRef<HTMLElement>(null)
  const note = useStore(draft, (state) => state.notes[0])
  const [signedIn, setSignedIn] = useState<boolean | null>(null)
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)

  useEffect(() => {
    if (!port) {
      setSignedIn(false)
      return
    }
    port.onmessage = (event) => {
      const response = JSON.parse(event.data) as WidgetMessage
      if (response.type === 'account') {
        document.documentElement.dataset.widgetTheme = response.dark ? 'dark' : 'light'
        setSignedIn(response.signedIn)
      } else if (response.type === 'error') {
        setError(response.message)
        setSaving(false)
      }
    }
    port.postMessage(JSON.stringify({ type: 'ready' }))
    return () => { port.onmessage = null }
  }, [])

  useEffect(() => {
    if (signedIn === null || !card.current) return
    const { x, y, width, height } = card.current.getBoundingClientRect()
    port?.postMessage(JSON.stringify({ type: 'show', x, y, width, height }))
  }, [signedIn])

  function cancel() {
    if (!saving) port?.postMessage(JSON.stringify({ type: 'cancel' }))
  }

  function done(cancelEmpty = false) {
    if (saving || !signedIn) return
    const current = draft.getState().notes[0]
    if (anchor.current?.querySelector('[data-note-unapplied]')) {
      setError('Add the checklist item or save the reminder before tapping Done.')
      return
    }
    if (!hasNoteContent(current)) {
      if (cancelEmpty) cancel()
      else setError('Add some note content or task details first.')
      return
    }
    const { title, body, priority, dueDate, completed, checklist, reminder, doodle, inlineSketches } = current
    setSaving(true)
    setError('')
    port?.postMessage(JSON.stringify({
      type: 'save', note: { title, body, priority, dueDate, completed, checklist, reminder, doodle, inlineSketches },
    }))
  }

  return <main className="widget-composer" onClick={(event) => {
    if (event.target === event.currentTarget && !hasNoteContent(note) && !anchor.current?.querySelector('[data-note-unapplied]')) cancel()
  }}>
    <section className="widget-note" aria-label="Add a quick note" ref={card}>
      {signedIn
        ? <div className="widget-editor" inert={saving}>
          <NoteEditor note={note} anchor={anchor} registerAnchor={(element) => { anchor.current = element }}
            compact keepTaskDrafts store={draft} onFinish={done} />
        </div>
        : <p className="widget-account">{signedIn === null ? 'Opening Quick Capture…' : 'Sign in to WALLFLOW to save notes from this widget.'}</p>}
      {error && <p className="widget-error" role="alert">{error}</p>}
      <footer className="inline-note-footer widget-footer">
        <button type="button" className="widget-cancel" onClick={cancel} disabled={saving}>{signedIn ? 'Cancel' : 'Close'}</button>
        {signedIn && <button type="button" className="widget-done" onClick={() => done()} disabled={saving}>
          <Check size={17} aria-hidden="true" /> {saving ? 'Saving…' : 'Done'}
        </button>}
      </footer>
    </section>
  </main>
}

createRoot(document.getElementById('root')!).render(<WidgetComposer />)
