import { Bell, CalendarDays, Flag, Pencil, Square, SquareCheck, X } from 'lucide-react'
import type { StickyNoteData } from '../types/wall'
import { NoteSketch } from '../components/sticky-note/NoteSketch'
import { NOTE_COLORS } from '../utils/constants'
import { inlineNoteParts } from '../utils/noteText'
import { PRIORITY_LABELS } from '../utils/noteTasks'
import { formatDueDate, localDay } from '../utils/taskDates'
import { formatReminder } from '../utils/reminders'

function written(text: string, symbols: boolean) {
  return symbols ? inlineNoteParts(text).map((part, index) =>
    typeof part === 'string' ? part : <NoteSketch key={index} id={part.sketch} size={19} />) : text
}

export function WidgetNotePreview({ note, close, edit }: {
  note: StickyNoteData; close: () => void; edit: () => void
}) {
  const palette = NOTE_COLORS[note.color] ?? NOTE_COLORS.cream
  const symbols = note.inlineSketches === true
  return <>
    <header className="widget-preview-close">
      <button type="button" aria-label="Close note preview" onClick={close}><X size={22} /></button>
    </header>
    <div className="widget-preview-scroll">
      <article className="widget-preview-paper" style={{ backgroundColor: palette.paper, color: palette.ink }}>
        <h1 className={note.typography === 'sans' ? 'widget-preview-sans' : undefined}>
          {written(note.title.trim() ? note.title : 'Untitled note', symbols)}
        </h1>
        {note.body && <p>{written(note.body, symbols)}</p>}
        {note.doodle && <span className="widget-preview-doodle"><NoteSketch id={note.doodle} size={30} /></span>}
      </article>
      {note.checklist?.length ? <ul className="widget-preview-checklist" aria-label="Checklist">
        {note.checklist.map((item) => <li key={item.id}>
          <span role="img" aria-label={item.done ? 'Complete' : 'Incomplete'}>
            {item.done ? <SquareCheck size={17} /> : <Square size={17} />}
          </span>
          <span className={item.done ? 'checked' : undefined}>{item.text}</span>
        </li>)}
      </ul> : null}
      {(note.priority || note.dueDate || note.reminder || note.completed) && <ul className="widget-preview-tasks" aria-label="Task details">
        {note.priority && <li><Flag size={15} />{PRIORITY_LABELS[note.priority]} priority</li>}
        {note.dueDate && <li><CalendarDays size={15} />{formatDueDate(note.dueDate, localDay())}</li>}
        {note.reminder && <li><Bell size={15} />{formatReminder(note.reminder.at)}</li>}
        {note.completed && <li><SquareCheck size={15} />Note complete</li>}
      </ul>}
    </div>
    <footer className="inline-note-footer widget-footer">
      <button type="button" className="widget-done" onClick={edit}><Pencil size={17} /> Edit</button>
    </footer>
  </>
}
