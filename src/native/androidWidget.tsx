import { useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Check } from 'lucide-react'
import { useStore } from 'zustand'
import { NoteEditor } from '../components/sticky-note/NoteEditor'
import { WidgetNotePreview } from './WidgetNotePreview'
import { createBoardStore } from '../stores/boardStore'
import type { StickyNoteData } from '../types/wall'
import { hasTaskDetails } from '../utils/noteTasks'
import { installVisibleViewport } from '../utils/visibleViewport'
import '../styles/globals.css'
import '../styles/mobile.css'
import '../styles/viewport.css'
import '../styles/dark.css'
import './androidWidget.css'

type WidgetMessage =
  | { type: 'account'; signedIn: boolean; dark: boolean; preview?: boolean; note?: StickyNoteData | null }
  | { type: 'error'; message: string }

interface WidgetPort {
  postMessage: (value: string) => void
  onmessage: ((event: MessageEvent<string>) => void) | null
}

const port = (window as Window & { WallflowWidget?: WidgetPort }).WallflowWidget
installVisibleViewport()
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
  const [preview, setPreview] = useState<StickyNoteData | null>(null)
  const [previewMode, setPreviewMode] = useState(false)
  const [editingPreview, setEditingPreview] = useState(false)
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
        setPreviewMode(response.preview === true)
        setPreview(response.note ?? null)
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

  function editPreview() {
    if (!preview) return
    draft.setState({ notes: [preview], editingId: null, editSession: null })
    draft.getState().editNote(preview.id, true)
    setEditingPreview(true)
  }

  function done(cancelEmpty = false) {
    if (saving || !signedIn) return
    const current = draft.getState().notes[0]
    if (anchor.current?.querySelector('[data-note-unapplied]')) {
      setError('Add the checklist item or save the reminder before tapping Done.')
      return
    }
    if (!previewMode && !hasNoteContent(current)) {
      if (cancelEmpty) cancel()
      else setError('Add some note content or task details first.')
      return
    }
    const { title, body, priority, dueDate, completed, checklist, reminder, doodle, inlineSketches } = current
    setSaving(true)
    setError('')
    port?.postMessage(JSON.stringify({
      type: 'save', note: { title, body, priority, dueDate, completed: completed || undefined,
        checklist: checklist?.length ? checklist : undefined, reminder, doodle, inlineSketches },
    }))
  }

  const reading = previewMode && preview && !editingPreview
  const editor = signedIn && (!previewMode || editingPreview)

  return <main className="widget-composer" onClick={(event) => {
    if (event.target === event.currentTarget && (reading || (!hasNoteContent(note) && !anchor.current?.querySelector('[data-note-unapplied]')))) cancel()
  }}>
    <section className="widget-note" aria-label={previewMode ? editingPreview ? 'Edit sticky note' : 'Note preview' : 'Add a quick note'} ref={card}>
      {reading ? <WidgetNotePreview note={preview} close={cancel} edit={editPreview} /> : editor
        ? <div className="widget-editor" inert={saving}>
          <NoteEditor note={note} anchor={anchor} registerAnchor={(element) => { anchor.current = element }}
            compact keepTaskDrafts store={draft} onFinish={done} />
        </div>
        : <p className="widget-account">{signedIn === null ? 'Opening WALLFLOW…' :
            previewMode ? 'This note is unavailable. Refresh the widget for your latest notes.' :
              'Sign in to WALLFLOW to save notes from this widget.'}</p>}
      {error && <p className="widget-error" role="alert">{error}</p>}
      {!reading && <footer className="inline-note-footer widget-footer">
        <button type="button" className="widget-cancel" onClick={() => {
          if (editingPreview) { setEditingPreview(false); setError('') }
          else cancel()
        }} disabled={saving}>{editor ? 'Cancel' : 'Close'}</button>
        {editor && <button type="button" className="widget-done" onClick={() => done()} disabled={saving}>
          <Check size={17} aria-hidden="true" /> {saving ? 'Saving…' : 'Done'}
        </button>}
      </footer>}
    </section>
  </main>
}

createRoot(document.getElementById('root')!).render(<WidgetComposer />)
