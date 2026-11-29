import type { NoteColor, PhotoWorkspace } from '../types/wall.ts'
import { NOTE_HEIGHT, NOTE_WIDTH } from '../utils/constants.ts'

// Diffuse paper colors compensate for the photograph-matched room lighting.
// Each stored color keeps the same pigment across all three rooms.
export const paperPigment = {
  yellow: '#ffeb8c',
  cream: '#ffefd7',
  pink: '#ffc3ca',
  blue: '#c9dff5',
  green: '#d9e6c0',
  violet: '#e8cdf1',
  mint: '#d7ecd8',
  white: '#faf4eb',
  grey: '#dfe4ea',
} satisfies Record<NoteColor, string>

const roomAttachments = {
  professor: ['brass-pin', 'tape', 'wood-pin'],
  teacher: ['red-pin', 'pastel-tape', 'paper-clip', 'blue-pin', 'pastel-tape', 'paper-clip'],
  scientist: ['steel-pin', 'paper-clip', 'binder-clip'],
} as const

export type PaperAttachment = typeof roomAttachments[PhotoWorkspace][number] | 'pastel-pin'

export function notePaperSeed(id: string) {
  let hash = 2166136261
  for (let i = 0; i < id.length; i++) hash = Math.imul(hash ^ id.charCodeAt(i), 16777619)
  return hash >>> 0
}

export function paperAttachment(id: string, workspace: PhotoWorkspace): { kind: PaperAttachment; x: number; y: number; angle: number } {
  // Mix adjacent IDs before assigning an attachment so related IDs disperse across the set.
  let hash = notePaperSeed(id)
  hash = Math.imul(hash ^ (hash >>> 16), 0x85ebca6b)
  hash = Math.imul(hash ^ (hash >>> 13), 0xc2b2ae35)
  const seed = (hash ^ (hash >>> 16)) >>> 0
  const choices = roomAttachments[workspace]
  const choice = choices[seed % choices.length]
  const kind = choice === 'red-pin' && (seed >>> 20) % 3 === 0 ? 'pastel-pin' : choice
  const variation = ((seed >>> 10) % 17 - 8) / 8
  const side = seed & 1 ? -1 : 1
  const clip = kind === 'paper-clip'
  const binder = kind === 'binder-clip'
  const tape = kind === 'tape' || kind === 'pastel-tape'
  return {
    kind,
    x: clip ? side * (NOTE_WIDTH / 2 - 0.15) : binder ? side * 0.52 : variation * 0.32,
    y: NOTE_HEIGHT / 2 + (clip ? 0.083 : binder ? 0.052 : 0.018),
    angle: clip ? side * -0.21 + variation * 0.04 : variation * (tape ? 0.075 : 0.045),
  }
}

export const roomPaperLight = {
  professor: { sky: '#fff8ec', bounce: '#ceb197', ambient: 1.29, key: '#fffaee', intensity: 2.17, keyX: -6, shadow: '#543723', shadowX: 0.087 },
  teacher: { sky: '#fffdf9', bounce: '#d6cac3', ambient: 1.35, key: '#fffdf7', intensity: 2.06, keyX: -7, shadow: '#544741', shadowX: 0.072 },
  scientist: { sky: '#f9fcff', bounce: '#c2cbd1', ambient: 1.29, key: '#f8fbff', intensity: 2.16, keyX: 6, shadow: '#353d45', shadowX: -0.080 },
} as const
