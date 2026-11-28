import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { RefObject } from 'react'
import { Check, ChevronDown, ListChecks, Smile } from 'lucide-react'
import type { StickyNoteData } from '../../types/wall'
import { useStore } from 'zustand'
import type { StoreApi } from 'zustand'
import type { WallStore } from '../../stores/boardStore'
import { MAX_BODY_LENGTH, MAX_TITLE_LENGTH, NOTE_COLORS } from '../../utils/constants'
import { getEditorKeyAction } from '../../utils/noteEditorKeys'
import { getChecklistProgress } from '../../utils/noteTasks'
import { NoteTaskDetails } from './NoteTaskDetails'
import { NOTE_BODY_FONT, NOTE_TITLE_FONTS } from '../../utils/appearance'
import { insertNoteText, sketchMarker } from '../../utils/noteText'
import { isSketchId, SKETCHES } from '../../utils/sketches'
import type { SketchId } from '../../utils/sketches'
import { NoteArtworkPicker } from './NoteArtworkPicker'
import type { ArtworkPickerKind, SketchPlacement } from './NoteArtworkPicker'
import { NoteSketch } from './NoteSketch'

type TextField = 'title' | 'body'
type Cursor = { field: TextField; start: number; end: number }

export function NoteEditor({ note, anchor, registerAnchor, store, compact = false, keepTaskDrafts = false, onFinish = store.getState().finishEditing }: {
  note: StickyNoteData; anchor: RefObject<HTMLDivElement | null>; registerAnchor: (node: HTMLDivElement | null) => void
  store: StoreApi<WallStore>; compact?: boolean; keepTaskDrafts?: boolean; onFinish?: (cancelEmpty?: boolean) => void
}) {
  const titleInput = useRef<HTMLTextAreaElement>(null)
  const bodyInput = useRef<HTMLTextAreaElement>(null)
  const taskToggle = useRef<HTMLButtonElement>(null)
  const [tasksExpanded, setTasksExpanded] = useState(() => store.getState().showTaskDetails)
  const [picker, setPicker] = useState<ArtworkPickerKind | null>(null)
  const [feedback, setFeedback] = useState('')
  const savedCursor = useRef<Cursor>({ field: 'title', start: note.title.length, end: note.title.length })
  const nextCursor = useRef<Cursor | null>(null)
  const { paper, ink } = NOTE_COLORS[note.color]
  const usePhotoPaperLettering = useStore(store, (state) => state.appearance.photoWorkspace !== undefined)
  const titleFont = NOTE_TITLE_FONTS[note.typography ?? 'handwritten']
  const sketchName = isSketchId(note.doodle) ? SKETCHES[note.doodle].name : note.doodle
  const taskDetails = <NoteTaskDetails note={note} store={store} />

  function remember(field: TextField, element: HTMLTextAreaElement) {
    savedCursor.current = { field, start: element.selectionStart, end: element.selectionEnd }
  }

  function closePicker(cursor = savedCursor.current) {
    nextCursor.current = cursor
    setPicker(null)
  }

  function insert(insertion: string, name: string, isSketch = false) {
    const { field, start, end } = savedCursor.current
    const label = field === 'title' ? 'title' : 'description'
    const current = store.getState().notes.find(({ id }) => id === note.id)
    if (!current) return
    const result = insertNoteText(current[field], start, end, insertion, field === 'title' ? MAX_TITLE_LENGTH : MAX_BODY_LENGTH)
    if (!result) {
      setFeedback(`The ${label} has no room for ${name}.`)
      closePicker()
      return
    }
    store.getState().writeNoteText(note.id, { [field]: result.value, ...(isSketch ? { inlineSketches: true } : {}) })
    setFeedback(`Added ${name} to the ${label}.`)
    closePicker({ field, start: result.cursor, end: result.cursor })
  }

  function selectSketch(id: SketchId, placement: SketchPlacement) {
    const { name } = SKETCHES[id]
    if (placement === 'inline') {
      insert(sketchMarker(id), name, true)
      return
    }
    store.getState().setNoteDoodle(note.id, id)
    setFeedback(`Placed ${name} in the corner.`)
    closePicker()
  }

  useLayoutEffect(() => {
    if (compact) return
    if (store.getState().showTaskDetails) {
      taskToggle.current?.focus({ preventScroll: true })
      return
    }
    const input = titleInput.current
    input?.focus({ preventScroll: true })
    if (input) input.setSelectionRange(input.value.length, input.value.length)
  }, [compact, store])
  useLayoutEffect(() => {
    const cursor = nextCursor.current
    if (picker || !cursor) return
    nextCursor.current = null
    const input = cursor.field === 'title' ? titleInput.current : bodyInput.current
    input?.focus({ preventScroll: true })
    input?.setSelectionRange(cursor.start, cursor.end)
    savedCursor.current = cursor
  }, [picker, note.title, note.body])

  useLayoutEffect(() => {
    if (!compact) return
    const dialog = anchor.current?.closest('dialog')
    const viewport = window.visualViewport
    if (!dialog || !viewport) return
    const measure = () => {
      dialog.style.setProperty('--note-viewport-height', `${viewport.height}px`)
      dialog.style.setProperty('--note-viewport-centre', `${viewport.offsetTop + viewport.height / 2}px`)
    }
    measure()
    viewport.addEventListener('resize', measure)
    viewport.addEventListener('scroll', measure)
    return () => { viewport.removeEventListener('resize', measure); viewport.removeEventListener('scroll', measure) }
  }, [anchor, compact])

  useEffect(() => {
    if (compact) return
    function finishOutside(event: PointerEvent) {
      if (event.target instanceof Node && !anchor.current?.contains(event.target) && store.getState().editingId === note.id) {
        onFinish()
      }
    }
    window.addEventListener('pointerdown', finishOutside, true)
    return () => window.removeEventListener('pointerdown', finishOutside, true)
  }, [anchor, compact, note.id, onFinish, store])

  return <div ref={registerAnchor} className={compact ? "inline-note-editor inline-note-editor--compact" : "inline-note-editor"} role="group" aria-label="Edit sticky note"
    style={{ backgroundColor: paper, color: ink }}
    onPointerDown={(event) => {
      if (picker && event.target instanceof Element && !event.target.closest('[data-note-artwork-panel], [data-note-artwork-trigger]')) setPicker(null)
    }}
    onBlur={(event) => {
      if (!compact && event.relatedTarget && !event.currentTarget.contains(event.relatedTarget) && store.getState().editingId === note.id) {
        onFinish()
      }
    }}
    onKeyDown={(event) => {
      const target = event.target as HTMLElement
      if (picker && event.key === 'Escape' && !event.nativeEvent.isComposing) {
        event.preventDefault()
        event.stopPropagation()
        closePicker()
        return
      }
      if (event.key === 'Enter' && !event.metaKey && !event.ctrlKey && target.tagName !== 'TEXTAREA') return
      const action = getEditorKeyAction(event.nativeEvent)
      if (!action || (compact && action === 'finish' && !event.metaKey && !event.ctrlKey)) return
      event.preventDefault()
      event.stopPropagation()
      onFinish(action === 'cancel-empty')
    }}>
    <textarea ref={titleInput} data-initial-focus={compact && !tasksExpanded ? true : undefined} aria-label="Note title" className="inline-note-title" rows={2} maxLength={MAX_TITLE_LENGTH}
      style={{ fontFamily: titleFont }}
      onFocus={(event) => remember('title', event.currentTarget)}
      onSelect={(event) => remember('title', event.currentTarget)}
      onBlur={(event) => remember('title', event.currentTarget)}
      placeholder="Note title" value={note.title} onChange={(event) => store.getState().writeNoteText(note.id, { title: event.target.value })} />
    <textarea ref={bodyInput} aria-label="Note description" className="inline-note-body" rows={4} maxLength={MAX_BODY_LENGTH}
      style={{ fontFamily: usePhotoPaperLettering ? titleFont : NOTE_BODY_FONT }}
      onFocus={(event) => remember('body', event.currentTarget)}
      onSelect={(event) => remember('body', event.currentTarget)}
      onBlur={(event) => remember('body', event.currentTarget)}
      placeholder="Add a description" value={note.body} onChange={(event) => store.getState().writeNoteText(note.id, { body: event.target.value })} />
    <div className="note-artwork-tools" role="group" aria-label="Decorate note">
      <button data-note-artwork-trigger type="button" aria-expanded={picker === 'emoji'}
        onClick={() => picker === 'emoji' ? closePicker() : setPicker('emoji')}><Smile size={15} aria-hidden="true" /> Emoji</button>
      <button data-note-artwork-trigger type="button" aria-expanded={picker === 'symbols'}
        onClick={() => picker === 'symbols' ? closePicker() : setPicker('symbols')}><NoteSketch id="sparkles" size={17} /> Symbols</button>
    </div>
    {picker && <NoteArtworkPicker key={picker} kind={picker} doodle={note.doodle} close={() => closePicker()}
      insertEmoji={insert} selectSketch={selectSketch} removeSketch={() => {
        store.getState().setNoteDoodle(note.id)
        setFeedback('Removed the corner illustration.')
        closePicker()
      }} />}
    <button ref={taskToggle} data-initial-focus={compact && tasksExpanded ? true : undefined} type="button" className="note-task-toggle" aria-expanded={tasksExpanded} onClick={() => setTasksExpanded(!tasksExpanded)}>
      <ListChecks size={15} /><span>Task details</span>{note.checklist?.length ? <small>{getChecklistProgress(note.checklist)}</small> : null}<ChevronDown size={13} />
    </button>
    {keepTaskDrafts ? <div hidden={!tasksExpanded}>{taskDetails}</div> : tasksExpanded && taskDetails}
    <div className="note-artwork-preview">
      <span role="status">{feedback}</span>
      {note.doodle && <span className="note-corner-preview" role="img" aria-label={`Corner illustration, ${sketchName}`}>
        <NoteSketch id={note.doodle} size={43} />
      </span>}
    </div>
    {!compact && <div className="inline-note-footer"><span className="editor-key-hint">Shift+Enter for a new line</span>
      <button type="button" onClick={() => onFinish()}><Check size={15} /> Done</button>
    </div>}
  </div>
}
