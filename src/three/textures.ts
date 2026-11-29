import { CanvasTexture, SRGBColorSpace } from 'three'
import type { StickyNoteData } from '../types/wall.ts'
import { NOTE_COLORS } from '../utils/constants.ts'
import type { TaskInk } from '../utils/noteTasks.ts'
import { NOTE_BODY_FONT, NOTE_TITLE_FONTS } from '../utils/appearance.ts'
import { inlineNoteParts, noteGraphemes, sketchMarker } from '../utils/noteText.ts'
import { isSketchId, SKETCHES, SKETCH_DETAIL_WIDTH, SKETCH_OUTLINE_WIDTH } from '../utils/sketches.ts'
import type { SketchId } from '../utils/sketches.ts'
import { paperPigment } from './paperStyle.ts'

function canvas(size: number) {
  const element = document.createElement('canvas')
  element.width = size
  element.height = size
  const context = element.getContext('2d')
  if (!context) throw new Error('Canvas is unavailable in this browser.')
  return { element, context }
}

// Seeded grain stays stable between renders and does not require remote assets.
function random(seed: number) {
  let value = seed
  return () => { value = (value * 16807) % 2147483647; return value / 2147483647 }
}

const sketchPaths = new Map<SketchId, readonly [Path2D, Path2D]>()

function sketchSize(size: number, aspect: number) {
  return { width: size * Math.min(1, 1 / aspect), height: size * Math.min(1, aspect) }
}

function paintSketch(ctx: CanvasRenderingContext2D, id: SketchId, x: number, y: number, width: number, height: number) {
  let paths = sketchPaths.get(id)
  if (!paths) {
    paths = [new Path2D(SKETCHES[id].outline), new Path2D(SKETCHES[id].detail)]
    sketchPaths.set(id, paths)
  }
  ctx.save()
  ctx.translate(x, y)
  ctx.scale(width / 64, height / 64)
  ctx.globalAlpha = 0.82
  ctx.lineWidth = SKETCH_OUTLINE_WIDTH
  ctx.stroke(paths[0])
  ctx.globalAlpha = 0.66
  ctx.lineWidth = SKETCH_DETAIL_WIDTH
  ctx.stroke(paths[1])
  ctx.translate(0.66, -0.4)
  ctx.globalAlpha = 0.19
  ctx.lineWidth = 0.81
  ctx.stroke(paths[0])
  ctx.restore()
}

function lineWriter(ctx: CanvasRenderingContext2D, fontSize: number, inline?: true, aspect = 1) {
  const { width, height } = sketchSize(fontSize * 0.94, aspect)
  const advance = width + fontSize * 0.17
  const measure = (text: string) => inline && text.includes('[[sketch:')
    ? inlineNoteParts(text).reduce((sum, part) => sum + (typeof part === 'string' ? ctx.measureText(part).width : advance), 0)
    : ctx.measureText(text).width
  return {
    measure,
    units: (text: string) => inline && text.includes('[[sketch:')
      ? inlineNoteParts(text).flatMap((part) => typeof part === 'string' ? noteGraphemes(part) : [sketchMarker(part.sketch)])
      : noteGraphemes(text),
    fill(text: string, x: number, y: number, maxWidth: number) {
      if (!inline || !text.includes('[[sketch:')) {
        ctx.fillText(text, x, y, maxWidth)
        return
      }
      for (const part of inlineNoteParts(text)) {
        if (typeof part === 'string') {
          ctx.fillText(part, x, y)
          x += ctx.measureText(part).width
        } else {
          paintSketch(ctx, part.sketch, x + (advance - width) / 2, y - height * 0.84, width, height)
          x += advance
        }
      }
    },
  }
}

function wrap(writer: ReturnType<typeof lineWriter>, text: string, maxWidth: number) {
  const lines: string[] = []
  for (const paragraph of text.split('\n')) {
    let line = ''
    for (const word of paragraph.split(' ')) {
      const candidate = line ? `${line} ${word}` : word
      if (writer.measure(candidate) > maxWidth && line) { lines.push(line); line = word }
      else line = candidate
      // Split long unbroken words so user text stays on the paper.
      while (writer.measure(line) > maxWidth) {
        const characters = writer.units(line)
        if (characters.length <= 1) break
        let end = characters.length - 1
        while (end > 1 && writer.measure(characters.slice(0, end).join('')) > maxWidth) end--
        lines.push(characters.slice(0, end).join(''))
        line = characters.slice(end).join('')
      }
    }
    lines.push(line)
  }
  return lines
}

function ellipsize(writer: ReturnType<typeof lineWriter>, line: string, width: number) {
  const characters = writer.units(line.trimEnd())
  while (characters.length && writer.measure(`${characters.join('')}…`) > width) characters.pop()
  return `${characters.join('')}…`
}

export const NOTE_TEXTURE_SIZE = 1024
export const COMPACT_NOTE_TEXTURE_SIZE = 512
export const DEFAULT_NOTE_TITLE = 'A fresh little thought.'
export const DEFAULT_NOTE_BODY = 'Double-click to make it yours.'
export type NoteInk = Pick<StickyNoteData, 'title' | 'body' | 'doodle' | 'typography' | 'inlineSketches'> & {
  task?: TaskInk; sketchAspect?: number; phone?: true; largerInk?: boolean
}
export type NoteArtwork = NoteInk & Pick<StickyNoteData, 'color'>
let paperFinish: HTMLCanvasElement | undefined

function paintPaperGrain(ctx: CanvasRenderingContext2D, grain: () => number) {
  const size = NOTE_TEXTURE_SIZE
  const fields = [16, 128].map((cells) => ({
    cells, stride: cells + 1, values: Float32Array.from({ length: (cells + 1) ** 2 }, () => grain() - 0.5),
  }))
  const pixels = ctx.createImageData(size, size)
  const weights = fields.map(({ cells }) => Float32Array.from({ length: size }, (_, i) => {
    const part = (i % (size / cells)) / (size / cells)
    return part * part * (3 - 2 * part)
  }))
  const [cloud, pulp] = fields
  const [cloudWeights, pulpWeights] = weights
  const sample = ({ cells, stride, values }: typeof cloud, weight: Float32Array, x: number, y: number) => {
    const point = Math.floor(y * cells / size) * stride + Math.floor(x * cells / size)
    const upper = values[point] + (values[point + 1] - values[point]) * weight[x]
    const lower = values[point + stride] + (values[point + stride + 1] - values[point + stride]) * weight[x]
    return upper + (lower - upper) * weight[y]
  }
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      // Fine tooth survives downsampling, while the lower-frequency variation
      // stays quiet enough to avoid visible patches across the sheet.
      const value = 0.033 * sample(cloud, cloudWeights, x, y) +
        0.116 * sample(pulp, pulpWeights, x, y) + 0.041 * (grain() - grain())
      const pixel = (y * size + x) * 4
      const level = value >= 0 ? 253 : 73
      pixels.data[pixel] = level
      pixels.data[pixel + 1] = level - 2
      pixels.data[pixel + 2] = level - 5
      pixels.data[pixel + 3] = Math.abs(value) * 255
    }
  }
  ctx.putImageData(pixels, 0, 0)
}

export function getPaperFinish() {
  if (paperFinish) return paperFinish
  const { element, context: ctx } = canvas(NOTE_TEXTURE_SIZE)
  const grain = random(19)
  paintPaperGrain(ctx, grain)
  const fibers = Array.from({ length: 3000 }, () => {
    const x = grain() * NOTE_TEXTURE_SIZE
    const y = grain() * NOTE_TEXTURE_SIZE
    const length = 3 + grain() ** 1.9 * 15
    const direction = (grain() - 0.5) * Math.PI * 1.28
    return { x, y, dx: Math.cos(direction) * length, dy: Math.sin(direction) * length }
  })
  // Adjacent light and dark strands suggest shallow fibers in the pulp.
  for (const { tint, offset, width } of [
    { tint: '#655d4d30', offset: 0.65, width: 1.6 },
    { tint: '#fffdf346', offset: -0.65, width: 1.85 },
  ]) {
    ctx.beginPath()
    for (const { x, y, dx, dy } of fibers) {
      ctx.moveTo(x, y + offset)
      ctx.quadraticCurveTo(x + dx * 0.5, y + dy * 0.5 + dx * 0.11 + offset, x + dx, y + dy + offset)
    }
    ctx.strokeStyle = tint
    ctx.lineWidth = width
    ctx.stroke()
  }
  const weight = ctx.createLinearGradient(0, 0, 0, NOTE_TEXTURE_SIZE)
  weight.addColorStop(0, '#776b5618')
  weight.addColorStop(0.032, '#776b5600')
  weight.addColorStop(0.9, '#fffdf000')
  weight.addColorStop(0.988, '#fffdf01c')
  weight.addColorStop(1, '#8b745726')
  ctx.fillStyle = weight
  ctx.fillRect(0, 0, NOTE_TEXTURE_SIZE, NOTE_TEXTURE_SIZE)
  paperFinish = element
  return element
}

function paintNote(ctx: CanvasRenderingContext2D, note: NoteArtwork) {
  const { ink } = NOTE_COLORS[note.color]
  ctx.fillStyle = paperPigment[note.color]
  ctx.fillRect(0, 0, NOTE_TEXTURE_SIZE, NOTE_TEXTURE_SIZE)
  ctx.drawImage(getPaperFinish(), 0, 0)
  if (note.phone) {
    const light = ctx.createLinearGradient(0, 0, NOTE_TEXTURE_SIZE, NOTE_TEXTURE_SIZE)
    light.addColorStop(0, '#fff9e624')
    light.addColorStop(0.6, '#fff9e600')
    light.addColorStop(1, '#764c1611')
    ctx.fillStyle = light
    ctx.fillRect(0, 0, NOTE_TEXTURE_SIZE, NOTE_TEXTURE_SIZE)
  }
  paintNoteInk(ctx, note, ink)
}

export function paintNoteInk(ctx: CanvasRenderingContext2D, note: NoteInk, ink: string) {
  ctx.fillStyle = ink
  ctx.strokeStyle = ink
  ctx.lineCap = 'round'
  ctx.lineJoin = 'round'
  const titleFont = NOTE_TITLE_FONTS[note.typography ?? 'handwritten']
  const bodyFont = note.typography === 'sans' ? NOTE_BODY_FONT : titleFont
  const title = note.title || DEFAULT_NOTE_TITLE
  const width = 800
  const corner = isSketchId(note.doodle) ? note.doodle : undefined
  const aspect = note.sketchAspect ?? 1
  const titleSize = note.largerInk ? 124 : note.phone ? 111 : 95
  ctx.font = `700 ${titleSize}px ${titleFont}`
  let titleWriter = lineWriter(ctx, titleSize, note.inlineSketches, aspect)
  let titleLines = wrap(titleWriter, title, width)
  if (titleLines.length > 2) {
    const reduced = note.largerInk ? 97 : note.phone ? 89 : 77
    ctx.font = `700 ${reduced}px ${titleFont}`
    titleWriter = lineWriter(ctx, reduced, note.inlineSketches, aspect)
    titleLines = wrap(titleWriter, title, width)
  }
  let y = note.phone ? 171 : 175
  for (const [index, line] of titleLines.slice(0, 3).entries()) {
    titleWriter.fill(index === 2 && titleLines.length > 3 ? ellipsize(titleWriter, line, width) : line, 108, y, width)
    y += note.largerInk ? 119 : note.phone ? 111 : 105
  }
  y += 25
  const body = note.body || (note.task ? '' : DEFAULT_NOTE_BODY)
  const bodySize = note.largerInk ? 91 : note.phone ? 84 : 62
  const bodyWeight = 600
  ctx.font = `${bodyWeight} ${bodySize}px ${bodyFont}`
  let bodyWriter = lineWriter(ctx, bodySize, note.inlineSketches, aspect)
  let bodyLines = wrap(bodyWriter, body, width)
  let lineHeight = note.phone ? 94 : 79
  const bodyLimit = note.task?.rows.length ? (note.largerInk ? 552 : 590) : corner ? 736 : 846
  if (y + (bodyLines.length - 1) * lineHeight > bodyLimit) {
    const reduced = note.phone ? 67 : 52
    ctx.font = `${bodyWeight} ${reduced}px ${bodyFont}`
    bodyWriter = lineWriter(ctx, reduced, note.inlineSketches, aspect)
    bodyLines = wrap(bodyWriter, body, width)
    lineHeight = note.phone ? 82 : 67
  }
  const linesThatFit = Math.max(0, 1 + Math.floor((bodyLimit - y) / lineHeight))
  for (const [index, line] of (body ? bodyLines.slice(0, linesThatFit) : []).entries()) {
    bodyWriter.fill(index === linesThatFit - 1 && bodyLines.length > linesThatFit ? ellipsize(bodyWriter, line, width) : line, 108, y, width)
    y += lineHeight
  }
  if (note.task) {
    if (note.doodle && !corner && !note.task.rows.length && y < 690) drawDoodle(ctx, note.doodle, 750, 730)
    const firstRow = Math.min(note.phone ? 630 : 657, Math.max(335, y + 20))
    paintTaskInk(ctx, note.task, bodyFont, width, Boolean(corner), firstRow, note)
  } else if (note.doodle && !corner && y < 770) {
    drawDoodle(ctx, note.doodle, 750, 805)
  }
  if (corner) {
    const dimensions = sketchSize(150, aspect)
    paintSketch(ctx, corner, 910 - dimensions.width, 914 - dimensions.height, dimensions.width, dimensions.height)
  }
}

function paintTaskInk(ctx: CanvasRenderingContext2D, task: TaskInk, font: string, width: number, corner: boolean, firstRow: number, { phone, largerInk }: NoteInk) {
  const fontSize = largerInk ? 93 : phone ? 86 : 59
  const boxSize = phone ? 39 : 32
  ctx.font = `600 ${fontSize}px ${font}`
  ctx.lineWidth = 5
  for (const [index, row] of task.rows.entries()) {
    const y = firstRow + index * (largerInk ? 96 : phone ? 86 : 68)
    ctx.strokeRect(110, y - boxSize - 2, boxSize, boxSize)
    if (row.done) {
      ctx.beginPath()
      ctx.moveTo(116, y - 17)
      ctx.lineTo(123, y - 9)
      ctx.lineTo(134, y - 24)
      ctx.stroke()
    }
    const text = row.text || 'Untitled item'
    const limit = (corner && y > 751 ? 632 : width) - 52
    ctx.fillText(ctx.measureText(text).width > limit ? ellipsize(lineWriter(ctx, fontSize), text, limit) : text, 160, y, limit)
  }
  const summaryY = task.due ? 886 : 927
  if (task.summary) {
    ctx.font = `600 37px ${font}`
    ctx.fillText(task.summary, 108, summaryY, corner ? 632 : width)
  }
  if (task.due) {
    ctx.font = `${task.overdue ? 700 : 500} ${task.overdue ? 43 : 39}px ${font}`
    ctx.fillText(task.due, 108, 944, corner ? 632 : width)
  }
}

function paintTexture(context: CanvasRenderingContext2D, note: NoteArtwork, size: number) {
  if (size !== NOTE_TEXTURE_SIZE) {
    const scale = size / NOTE_TEXTURE_SIZE
    context.setTransform(scale, 0, 0, scale, 0, 0)
  }
  paintNote(context, note)
}

export function createNoteTexture(note: NoteArtwork, size = NOTE_TEXTURE_SIZE) {
  const { element, context } = canvas(size)
  paintTexture(context, note, size)
  const texture = new CanvasTexture(element)
  texture.colorSpace = SRGBColorSpace
  texture.anisotropy = 8
  return texture
}

export function repaintNoteTexture(texture: CanvasTexture<HTMLCanvasElement>, note: NoteArtwork) {
  const context = texture.image.getContext('2d')
  if (!context) throw new Error('Canvas is unavailable in this browser.')
  paintTexture(context, note, texture.image.width)
  texture.needsUpdate = true
}

function drawDoodle(ctx: CanvasRenderingContext2D, doodle: NonNullable<NoteInk['doodle']>, x: number, y: number) {
  ctx.save()
  ctx.translate(x, y)
  ctx.lineWidth = 5
  ctx.globalAlpha = 0.8
  if (doodle === 'spark') {
    for (const [a, b, c, d] of [[-55, 0, 55, 0], [0, -55, 0, 55], [-36, -36, 36, 36], [-36, 36, 36, -36]]) {
      ctx.beginPath(); ctx.moveTo(a, b); ctx.lineTo(c, d); ctx.stroke()
    }
    ctx.beginPath(); ctx.arc(75, -55, 4, 0, Math.PI * 2); ctx.fill()
  } else if (doodle === 'flower') {
    for (let i = 0; i < 6; i++) {
      const angle = i * Math.PI / 3
      ctx.beginPath(); ctx.ellipse(Math.cos(angle) * 32, Math.sin(angle) * 32, 30, 17, angle, 0, Math.PI * 2); ctx.stroke()
    }
    ctx.beginPath(); ctx.arc(0, 0, 12, 0, Math.PI * 2); ctx.stroke()
    ctx.beginPath(); ctx.moveTo(0, 65); ctx.quadraticCurveTo(10, 95, -4, 120); ctx.stroke()
  } else {
    ctx.rotate(-0.35)
    ctx.beginPath(); ctx.moveTo(-5, 80); ctx.quadraticCurveTo(20, 10, 0, -70); ctx.stroke()
    for (let i = 0; i < 3; i++) {
      const dy = -42 + i * 38
      ctx.beginPath(); ctx.moveTo(5, dy + 18); ctx.quadraticCurveTo(-60, dy + 10, -35, dy - 18); ctx.quadraticCurveTo(0, dy - 15, 5, dy + 18); ctx.stroke()
      ctx.beginPath(); ctx.moveTo(7, dy + 30); ctx.quadraticCurveTo(65, dy + 8, 40, dy - 8); ctx.quadraticCurveTo(10, dy + 1, 7, dy + 30); ctx.stroke()
    }
  }
  ctx.restore()
}

export function createContactShadow() {
  const { element, context: ctx } = canvas(256)
  const shade = (radius: number, fill: string, contour: string) => {
    ctx.filter = `blur(${radius}px)`
    ctx.fillStyle = fill
    ctx.fill(new Path2D(contour))
  }
  // The pressed edge stays close to the paper. The lower half casts a wider
  // shadow to the side opposite the key light, with a denser core under it.
  shade(11.5, '#ffffff63', 'M42 44 Q133 33 218 42 Q224 141 240 203 Q244 217 237 231 Q141 244 37 225 Q40 144 42 44Z')
  shade(5.4, '#ffffff71', 'M42 41 Q133 35 218 39 Q219 133 232 198 Q235 214 225 224 Q139 236 47 220 Q40 197 42 41Z')
  shade(2.2, '#ffffff5c', 'M37 35 Q128 33 219 36 L219 45 Q127 43 38 47Z')
  shade(4.0, '#ffffff52', 'M47 207 Q122 222 227 209 L227 218 Q135 238 44 220Z')
  const texture = new CanvasTexture(element)
  texture.colorSpace = SRGBColorSpace
  return texture
}
