import { test } from 'node:test'
import assert from 'node:assert/strict'
import type { PhotoWorkspace } from '../src/types/wall.ts'
import { NOTE_HEIGHT, NOTE_WIDTH, SAMPLE_NOTES } from '../src/utils/constants.ts'
import { PHOTO_WORKSPACES, photoPaperColors } from '../src/utils/photoWorkspaces.ts'
import { paperAttachment } from '../src/three/paperStyle.ts'
import { createPaperGeometry, PAPER_SHAPE_COUNT, paperShapeForId } from '../src/three/paperGeometry.ts'
import { createBoardStore } from '../src/stores/boardStore.ts'

const rooms = Object.keys(PHOTO_WORKSPACES) as PhotoWorkspace[]

test('every note gets a stable room attachment along the top outside the writing area', () => {
  const expected = {
    professor: ['brass-pin', 'tape', 'wood-pin'],
    teacher: ['blue-pin', 'paper-clip', 'pastel-pin', 'pastel-tape', 'red-pin'],
    scientist: ['binder-clip', 'paper-clip', 'steel-pin'],
  }
  for (const room of rooms) {
    const kinds = new Set<string>()
    for (const id of [...SAMPLE_NOTES.map(({ id }) => id), ...Array.from({ length: 60 }, (_, index) => `fixture-${index}`)]) {
      const attachment = paperAttachment(id, room)
      assert.deepEqual(attachment, paperAttachment(id, room))
      assert.ok(Math.abs(attachment.x) < NOTE_WIDTH / 2)
      assert.ok(attachment.y >= NOTE_HEIGHT / 2)
      assert.ok(Math.abs(attachment.angle) <= 0.25)
      assert.ok(paperShapeForId(id) >= 0 && paperShapeForId(id) < PAPER_SHAPE_COUNT)
      kinds.add(attachment.kind)
    }
    assert.deepEqual([...kinds].sort(), expected[room])
  }
})

test('shared paper meshes keep the attached edge flush and lift the free edge', () => {
  for (let variant = 0; variant < PAPER_SHAPE_COUNT; variant++) {
    const geometry = createPaperGeometry(variant)
    geometry.computeBoundingBox()
    const box = geometry.boundingBox!
    assert.ok(box.max.z > 0.10 && box.max.z < 0.25)
    assert.ok(box.min.z > -0.02)
    assert.ok(box.max.x - box.min.x < NOTE_WIDTH + 0.04)
    assert.ok(box.max.y - box.min.y < NOTE_HEIGHT + 0.04)
    assert.ok(Math.abs(geometry.attributes.position.getZ(0)) < 0.001)
    assert.equal(geometry.attributes.position.count, geometry.attributes.uv.count)
    assert.equal(geometry.attributes.position.count, geometry.attributes.color.count)
    assert.ok(geometry.attributes.color.getX(geometry.attributes.color.count - 1) < geometry.attributes.color.getX(0))
    const { position, normal, uv } = geometry.attributes
    const lifted = Array.from({ length: position.count }, (_, index) => index).filter((index) =>
      position.getZ(index) > 0.08 && normal.getZ(index) < 0)
    assert.ok(lifted.length > 0, 'the corner rolls far enough to show the underside')
    assert.ok(lifted.every((index) => uv.getY(index) < 0.1 && (uv.getX(index) < 0.13 || uv.getX(index) > 0.87)))
    geometry.dispose()
  }
})

test('room defaults update future notes only and keep custom colors available', () => {
  const store = createBoardStore()
  const state = store.getState()
  state.setNoteDefaults({ color: 'mint' })
  state.setPhotoWorkspace('scientist', false)
  assert.equal(store.getState().noteDefaults.color, 'mint')
  for (const room of rooms) {
    state.setPhotoWorkspace(room, true)
    const current = store.getState()
    const color = PHOTO_WORKSPACES[room].defaultColor
    assert.equal(current.noteDefaults.color, color)
    assert.ok(photoPaperColors(room, 'grey').includes('grey'))
    assert.ok(photoPaperColors(room, color).includes(color))
    assert.equal(current.notes, state.notes)
    assert.equal(current.past, state.past)
  }
  state.addNote()
  assert.equal(store.getState().notes.at(-1)?.color, PHOTO_WORKSPACES.scientist.defaultColor)
  assert.deepEqual(store.getState().notes.slice(0, SAMPLE_NOTES.length), SAMPLE_NOTES)
})
