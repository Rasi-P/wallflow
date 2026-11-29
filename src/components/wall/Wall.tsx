import { useEffect, useMemo } from 'react'
import type { RefObject } from 'react'
import { useFrame, useThree } from '@react-three/fiber'
import { MeshBasicMaterial, PlaneGeometry } from 'three'
import type { Group } from 'three'
import { useWallStore } from '../../stores/wallStore'
import { COMPACT_NOTE_TEXTURE_SIZE, createContactShadow } from '../../three/textures'
import { createPaperGeometry, PAPER_SHAPE_COUNT, paperShapeForId } from '../../three/paperGeometry'
import { photoNoteLayerDepth } from '../../three/noteLayers'
import { CONTACT_SHADOW_OPACITY } from '../../three/paperMotion'
import type { PaperMotionFrame } from '../../three/paperMotion'
import { createBakedNoteSurface, keepColorEmoji } from '../../three/noteSurface'
import type { BindNoteSurface } from '../../three/noteSurface'
import { NOTE_HEIGHT, NOTE_WIDTH } from '../../utils/constants'
import { StickyNote } from '../sticky-note/StickyNote'
import { hasWallFilters, matchesFilters } from '../../utils/noteSearch'
import { SECTION_HEIGHT, SECTION_WIDTH } from '../../utils/wallSections'
import { SectionMarker } from './SectionMarker'
import { createPaperAttachments } from '../../three/paperAttachments'
import { paperAttachment, roomPaperLight } from '../../three/paperStyle'
import { studyNoteFitsOpening, studySectionFitsOpening } from '../../three/mobileStudyFrame'
import type { StudyOpening } from '../../three/mobileStudyFrame'
import type { PhotoWorkspace } from '../../types/wall'

export function Wall({ group, prototypeSurface, phone, compact, studyOpening, workspace }: {
  group: RefObject<Group | null>; prototypeSurface?: BindNoteSurface | null; phone?: boolean; compact: boolean; studyOpening: StudyOpening | null; workspace: PhotoWorkspace
}) {
  const invalidate = useThree((state) => state.invalidate)
  const allNotes = useWallStore((s) => s.notes)
  const notes = useMemo(() => allNotes.filter((note) => !note.archived), [allNotes])
  const sections = useWallStore((s) => s.sections)
  const filters = useWallStore((s) => s.filters)
  const today = useWallStore((s) => s.filters.due === 'any' ? '' : s.today)
  const editingId = useWallStore((s) => studyOpening || hasWallFilters(s.filters) ? s.editingId : null)
  const selectedId = useWallStore((s) => studyOpening ? s.selectedId : null)
  const foregroundId = useWallStore((s) => s.editingId ?? s.draggingId ?? s.selectedId)
  const visibleNotes = useMemo(() => {
    const filtered = hasWallFilters(filters)
      ? notes.filter((note) => note.id === editingId || matchesFilters(note, filters, today))
      : notes
    return studyOpening ? filtered.filter((note) => note.id === editingId || note.id === selectedId ||
      studyNoteFitsOpening(note, studyOpening)) : filtered
  }, [notes, filters, editingId, selectedId, studyOpening, today])
  const visibleSections = useMemo(() => studyOpening
    ? sections.filter((section) => studySectionFitsOpening(section, studyOpening)) : sections, [sections, studyOpening])
  const visibleIds = useMemo(() => new Set(visibleNotes.map(({ id }) => id)), [visibleNotes])
  const bakedSurface = useMemo(() => createBakedNoteSurface(compact ? COMPACT_NOTE_TEXTURE_SIZE : undefined), [compact])
  const bindSurface = useMemo(() => keepColorEmoji(prototypeSurface, bakedSurface), [prototypeSurface, bakedSurface])
  const paperShapes = useMemo(() => Array.from({ length: PAPER_SHAPE_COUNT }, (_, index) => createPaperGeometry(index)), [])
  const sectionGeometry = useMemo(() => new PlaneGeometry(SECTION_WIDTH, SECTION_HEIGHT), [])
  const paperMotions = useMemo(() => new Set<PaperMotionFrame>(), [])
  const attachments = useMemo(createPaperAttachments, [])
  const contactGeometries = useMemo(() => {
    const right = new PlaneGeometry(NOTE_WIDTH + 0.99, NOTE_HEIGHT + 1.07)
    const left = right.clone()
    const uv = left.attributes.uv
    for (let i = 0; i < uv.count; i++) uv.setX(i, 1 - uv.getX(i))
    return { right, left }
  }, [])
  const contacts = useMemo(() => {
    const map = createContactShadow()
    const material = (color: string) => new MeshBasicMaterial({ map, color, opacity: CONTACT_SHADOW_OPACITY,
      transparent: true, depthWrite: false, toneMapped: false })
    const materials = {
      professor: material(roomPaperLight.professor.shadow),
      teacher: material(roomPaperLight.teacher.shadow),
      scientist: material(roomPaperLight.scientist.shadow),
    }
    return { map, materials }
  }, [])
  useEffect(() => () => {
    paperShapes.forEach((shape) => shape.dispose())
    sectionGeometry.dispose()
    contactGeometries.right.dispose()
    contactGeometries.left.dispose()
    contacts.map.dispose()
    Object.values(contacts.materials).forEach((material) => material.dispose())
    attachments.dispose()
  }, [paperShapes, sectionGeometry, contactGeometries, contacts, attachments])
  useEffect(() => { invalidate() }, [invalidate, notes, visibleNotes, visibleSections, workspace])
  useFrame((_, delta) => {
    for (const step of paperMotions) if (!step(delta)) paperMotions.delete(step)
    if (paperMotions.size) invalidate()
  })
  const shadowX = roomPaperLight[workspace].shadowX
  const contactGeometry = shadowX < 0 ? contactGeometries.left : contactGeometries.right

  return (
    <group ref={group} name="wall-and-attached-notes">
      {visibleSections.map((section) => <SectionMarker key={section.id} section={section} geometry={sectionGeometry} />)}
      {notes.map((note, index) => {
        const shape = paperShapeForId(note.id)
        const attachment = paperAttachment(note.id, workspace)
        return <StickyNote key={note.id} note={note} visible={visibleIds.has(note.id)} depth={photoNoteLayerDepth(index, note.id === foregroundId)} paperGeometry={paperShapes[shape]}
          contactGeometry={contactGeometry} contactMaterial={contacts.materials[workspace]} shadowX={shadowX}
          paperMotions={paperMotions} bindSurface={bindSurface}
          compact={compact} phone={phone} largerInk={phone && workspace !== 'professor'}
          attachmentGeometry={attachments.geometry} attachmentMaterial={attachments.materials[attachment.kind]}
          attachmentX={attachment.x} attachmentY={attachment.y} attachmentAngle={attachment.angle} />
      })}
    </group>
  )
}
