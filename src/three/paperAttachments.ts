import { CanvasTexture, MeshBasicMaterial, PlaneGeometry, SRGBColorSpace } from 'three'
import type { PaperAttachment } from './paperStyle.ts'

type Paint = (ink: CanvasRenderingContext2D) => void

type PinFinish = {
  tones: readonly [string, string, string, string]
  cap: readonly [number, number]
  texture: 'brushed' | 'wood' | 'enamel'
  cool?: boolean
}

const pinFinishes = {
  'brass-pin': { tones: ['#fff8cc', '#dba64d', '#946021', '#593610'], cap: [23, 16], texture: 'brushed' },
  'wood-pin': { tones: ['#f8d9ae', '#cc935e', '#996038', '#632f17'], cap: [24, 13], texture: 'wood' },
  'red-pin': { tones: ['#ffe7c8', '#eb5140', '#b21e24', '#601318'], cap: [20, 16], texture: 'enamel' },
  'blue-pin': { tones: ['#e4f7ff', '#669ccc', '#2e6499', '#213956'], cap: [20, 16], texture: 'enamel' },
  'pastel-pin': { tones: ['#fff3f4', '#d7add0', '#9b6c93', '#654363'], cap: [20, 16], texture: 'enamel' },
  'steel-pin': { tones: ['#ffffff', '#cad4d9', '#727f89', '#353e47'], cap: [23, 15], texture: 'brushed', cool: true },
} satisfies Record<string, PinFinish>

const painters: Record<PaperAttachment, Paint> = {
  'brass-pin': (ink) => drawPin(ink, pinFinishes['brass-pin']),
  'wood-pin': (ink) => drawPin(ink, pinFinishes['wood-pin']),
  'red-pin': (ink) => drawPin(ink, pinFinishes['red-pin']),
  'blue-pin': (ink) => drawPin(ink, pinFinishes['blue-pin']),
  'pastel-pin': (ink) => drawPin(ink, pinFinishes['pastel-pin']),
  'steel-pin': (ink) => drawPin(ink, pinFinishes['steel-pin']),
  tape: (ink) => drawTape(ink, false),
  'pastel-tape': (ink) => drawTape(ink, true),
  'paper-clip': drawClip,
  'binder-clip': drawBinder,
}

export function createPaperAttachments() {
  const geometry = new PlaneGeometry(0.92, 0.58)
  const materials = Object.fromEntries(
    Object.entries(painters).map(([kind, paint]) => [kind, drawAttachment(paint)]),
  ) as Record<PaperAttachment, MeshBasicMaterial>
  return {
    geometry,
    materials,
    dispose() {
      geometry.dispose()
      for (const material of Object.values(materials)) {
        material.map?.dispose()
        material.dispose()
      }
    },
  }
}

function drawAttachment(paint: Paint) {
  const canvas = document.createElement('canvas')
  canvas.width = 180
  canvas.height = 112
  const ink = canvas.getContext('2d')
  if (!ink) throw new Error('Canvas is unavailable in this browser.')
  paint(ink)
  const texture = new CanvasTexture(canvas)
  texture.colorSpace = SRGBColorSpace
  return new MeshBasicMaterial({ map: texture, transparent: true, alphaTest: 0.009, depthWrite: false, toneMapped: false })
}

function drawTape(ink: CanvasRenderingContext2D, pastel: boolean) {
  const shape = new Path2D('M14 33 Q38 33 70 32 Q113 32 162 28 L158 35 L163 41 L158 45 L164 50 L161 54 L165 59 L160 64 L163 70 L159 77 Q118 78 88 81 Q46 83 12 82 L16 76 L11 71 L16 66 L10 60 L14 55 L10 51 L15 45 L12 39Z')
  ink.save()
  ink.filter = 'blur(2.8px)'
  ink.translate(1.7, 3.6)
  ink.fillStyle = pastel ? '#69536667' : '#61411e69'
  ink.fill(shape)
  ink.restore()
  const paper = ink.createLinearGradient(24, 29, 38, 86)
  paper.addColorStop(0, pastel ? '#f6dcdde5' : '#f7deb1e0')
  paper.addColorStop(0.47, pastel ? '#e4b6c5d2' : '#ebc17ecb')
  paper.addColorStop(0.67, pastel ? '#efd0d9d3' : '#f2cd8cce')
  paper.addColorStop(1, pastel ? '#cb94acd0' : '#d5a769dc')
  ink.fillStyle = paper
  ink.fill(shape)
  ink.save()
  ink.clip(shape)
  for (let i = 0; i < 150; i++) {
    const x = (37 * i) % 171, y = (23 * i) % 65 + 22
    ink.fillStyle = i % 3 ? '#fff8e02e' : '#73543f23'
    ink.fillRect(x, y, 1 + i % 15, 0.85)
  }
  ink.strokeStyle = '#fff7dd95'
  ink.lineWidth = 1.7
  ink.stroke(new Path2D('M14 33 Q85 34 162 29 M18 55 Q65 48 108 51 M112 75 Q129 70 161 71'))
  ink.strokeStyle = '#8d654343'
  ink.stroke(new Path2D('M18 57 Q63 51 108 53 M13 81 Q75 83 161 76'))
  ink.restore()
}

function oval(ink: CanvasRenderingContext2D, x: number, y: number, rx: number, ry: number, angle = 0) {
  ink.beginPath()
  ink.ellipse(x, y, rx, ry, angle, 0, 2 * Math.PI)
  ink.fill()
}

function drawPin(ink: CanvasRenderingContext2D, finish: PinFinish) {
  const [highlight, polish, edge, base] = finish.tones
  const [radius, height] = finish.cap
  const capX = finish.cool ? 100 : finish.texture === 'wood' ? 81 : 83
  const capY = finish.texture === 'wood' ? 33 : 32
  const tilt = finish.cool ? 0.31 : -0.27
  const lightX = capX + (finish.cool ? 9 : -8)
  ink.save()
  ink.filter = 'blur(5.2px)'
  ink.fillStyle = finish.cool ? '#29313a88' : '#402c1d85'
  oval(ink, finish.cool ? 77 : 105, 71, 24, 12, finish.cool ? -0.4 : 0.36)
  ink.filter = 'blur(1.5px)'
  ink.fillStyle = '#2a231e8b'
  oval(ink, 91, 63, 17, 8)
  ink.restore()

  // The foot and neck make the tack read as an attachment from the front.
  const stem = ink.createLinearGradient(79, 51, 106, 65)
  stem.addColorStop(0, polish)
  stem.addColorStop(0.48, edge)
  stem.addColorStop(1, base)
  ink.fillStyle = base
  oval(ink, 91, 61, finish.texture === 'wood' ? 15 : 17, 8, -tilt * 0.5)
  ink.fillStyle = stem
  ink.fill(new Path2D(`M${capX - 9} 37 Q${capX - 4} 56 81 58 Q90 66 102 59 Q95 53 ${capX + 11} 39Z`))
  ink.strokeStyle = finish.texture === 'wood' ? '#ecd1a36e' : '#fff4d89e'
  ink.lineWidth = 2.3
  ink.stroke(new Path2D('M78 60 Q87 54 96 58'))

  const rim = ink.createLinearGradient(capX - 17, capY - 9, capX + 17, capY + 19)
  rim.addColorStop(0, polish)
  rim.addColorStop(0.44, edge)
  rim.addColorStop(1, base)
  ink.fillStyle = rim
  oval(ink, capX, capY + 5, radius + 1.2, height + 0.3, tilt)
  const face = ink.createRadialGradient(lightX, capY - 8, 1, capX, capY, radius + 4)
  face.addColorStop(0, highlight)
  face.addColorStop(0.43, polish)
  face.addColorStop(0.9, edge)
  face.addColorStop(1, base)
  ink.fillStyle = face
  oval(ink, capX, capY, radius, height, tilt)

  if (finish.texture === 'wood') {
    ink.strokeStyle = '#70422683'
    ink.lineWidth = 1.13
    for (const y of [24, 29, 34, 39]) {
      const inset = Math.abs(y - capY) * 0.49
      ink.beginPath()
      ink.moveTo(capX - 19 + inset, y + 2)
      ink.bezierCurveTo(capX - 10, y - 4, capX + 7, y + 4, capX + 20 - inset, y - 4)
      ink.stroke()
    }
  } else {
    ink.fillStyle = finish.texture === 'enamel' ? '#fffaf0c2' : '#fffbeaaf'
    oval(ink, lightX, capY - 7, finish.texture === 'enamel' ? 5.6 : 8.2, 2.5, tilt)
    if (finish.texture === 'brushed') {
      for (const inset of [2, 4, 6]) {
        ink.strokeStyle = inset === 2 ? '#fff7de94' : '#fffdf264'
        ink.lineWidth = inset === 2 ? 1.2 : 0.85
        ink.beginPath()
        ink.ellipse(capX, capY, radius - inset, height - inset, tilt, Math.PI * 0.92, Math.PI * 1.72)
        ink.stroke()
      }
    }
  }
}

function drawClip(ink: CanvasRenderingContext2D) {
  const wire = new Path2D('M73 86 L73 31 C73 11 107 11 107 31 L107 85 C107 105 82 106 82 85 L82 33 C82 22 98 22 98 33 L98 79')
  ink.lineCap = 'round'
  ink.save()
  ink.filter = 'blur(1.8px)'
  ink.translate(1.8, 3)
  ink.strokeStyle = '#32323886'
  ink.lineWidth = 6.9
  ink.stroke(wire)
  ink.restore()
  ink.strokeStyle = '#444d51'
  ink.lineWidth = 7.3
  ink.stroke(wire)
  const steel = ink.createLinearGradient(70, 25, 110, 62)
  steel.addColorStop(0, '#858f92')
  steel.addColorStop(0.19, '#f3f5ef')
  steel.addColorStop(0.43, '#849094')
  steel.addColorStop(0.71, '#f2f4f1')
  steel.addColorStop(1, '#a0abb1')
  ink.strokeStyle = steel
  ink.lineWidth = 4.7
  ink.stroke(wire)
  ink.strokeStyle = '#fbfffbab'
  ink.lineWidth = 1.2
  ink.stroke(new Path2D('M75 54 L75 31 Q75 19 90 18 M105 54 L105 85 Q105 95 98 97 M84 55 L84 34'))
}

function drawBinder(ink: CanvasRenderingContext2D) {
  const body = new Path2D('M57 54 Q57 49 63 48 L113 47 Q122 47 122 53 L115 76 Q114 80 109 80 L70 82 Q65 82 64 78Z')
  ink.save()
  ink.filter = 'blur(4px)'
  ink.translate(-2.8, 4.1)
  ink.fillStyle = '#2628307c'
  ink.fill(body)
  ink.restore()
  const enamel = ink.createLinearGradient(0, 48, 0, 82)
  enamel.addColorStop(0, '#62686b')
  enamel.addColorStop(0.19, '#393e40')
  enamel.addColorStop(0.77, '#25292c')
  enamel.addColorStop(1, '#191c20')
  ink.fillStyle = enamel
  ink.fill(body)
  ink.strokeStyle = '#babbb1a0'
  ink.lineWidth = 1.9
  ink.stroke(new Path2D('M61 51 L117 49 M69 79 L112 77'))
  const rear = new Path2D('M100 70 C96 55 101 42 110 31 C117 23 100 18 90 25 C86 29 90 36 88 46')
  const handle = new Path2D('M72 74 C77 61 76 48 66 34 C55 19 103 16 99 30 C96 43 91 60 100 72')
  ink.lineCap = 'round'
  ink.lineWidth = 5.3
  ink.strokeStyle = '#626969'
  ink.stroke(rear)
  ink.strokeStyle = '#555751'
  ink.stroke(handle)
  ink.lineWidth = 3.0
  ink.strokeStyle = '#d7e2dd'
  ink.stroke(handle)
}
