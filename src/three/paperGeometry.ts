import { Float32BufferAttribute, PlaneGeometry } from 'three'
import { NOTE_HEIGHT, NOTE_WIDTH } from '../utils/constants.ts'
import { notePaperSeed } from './paperStyle.ts'

const paperShapes = [
  { side: 1, reach: 0.39, bend: 0.036, angle: 2.16, phase: 0 },
  { side: -1, reach: 0.36, bend: 0.035, angle: 2.08, phase: 1.15 },
  { side: 1, reach: 0.43, bend: 0.039, angle: 2.22, phase: 2.5 },
]
export const PAPER_SHAPE_COUNT = paperShapes.length

export function paperShapeForId(id: string) {
  return notePaperSeed(id) % PAPER_SHAPE_COUNT
}

// Concentrate the existing vertices at the perimeter, where the paper bends most.
function paperGridCoordinate(t: number) {
  return t - 0.112 * Math.sin(t * Math.PI * 2)
}

export function createPaperGeometry(variant = 0) {
  const columns = 20
  const rows = 24
  const stride = columns + 1
  const thickness = 0.009
  const geometry = new PlaneGeometry(NOTE_WIDTH, NOTE_HEIGHT, columns, rows)
  const positions = geometry.attributes.position
  const faceUvs = geometry.attributes.uv
  const shape = paperShapes[variant] ?? paperShapes[0]
  const faceColors: number[] = []
  for (let i = 0; i < positions.count; i++) {
    const x = paperGridCoordinate(faceUvs.getX(i))
    const down = paperGridCoordinate(1 - faceUvs.getY(i))
    const curlSide = shape.side === 1 ? x : 1 - x
    const diagonal = ((1 - curlSide) * NOTE_WIDTH + (1 - down) * NOTE_HEIGHT) * Math.SQRT1_2
    const curl = Math.max(0, 1 - diagonal / shape.reach)
    const angle = curl * shape.angle
    // Roll the corner back along a diagonal cylinder. Near the tip the normal
    // turns past vertical, so the lifted paper shows its own shaded underside.
    const inset = shape.reach * (curl - Math.sin(angle) / shape.angle) * Math.SQRT1_2
    const freeEdge = down ** 4
    const softSide = (1 - curlSide) ** 7 * freeEdge
    const across = 4 * x * (1 - x)
    const edgeX = (2 * x - 1) ** 7 * (0.009 * Math.sin(down * 15 + shape.phase) + 0.002 * Math.sin(down * 44))
    const edgeY = (1 - 2 * down) ** 7 * (0.006 * Math.sin(x * 15 + shape.phase) + 0.002 * Math.sin(x * 48))
    const bow = down ** 2 * (shape.bend + 0.012 * across + 0.004 * Math.sin(x * 7 + shape.phase))
    positions.setXYZ(i, (x - 0.5) * NOTE_WIDTH + edgeX - shape.side * inset,
      (0.5 - down) * NOTE_HEIGHT + edgeY + (0.014 + 0.036 * (1 - across)) * freeEdge + 0.043 * softSide + inset,
      bow + 0.035 * softSide + 0.055 * (1 - Math.cos(angle)))
    faceUvs.setXY(i, x, 1 - down)
    const light = 1.035 - 0.037 * (1 - down) ** 16 + 0.036 * freeEdge +
      0.09 * Math.sin(Math.PI * curl) ** 2 - 0.26 * curl ** 3
    faceColors.push(light, light, light)
  }

  // A single strip follows the curved perimeter. Separate vertices keep its normals
  // from shading the paper face, and the mesh still uses the same material and draw.
  const edge: number[] = []
  for (let x = 0; x <= columns; x++) edge.push(x)
  for (let y = 1; y <= rows; y++) edge.push(y * stride + columns)
  for (let x = columns - 1; x >= 0; x--) edge.push(rows * stride + x)
  for (let y = rows - 1; y > 0; y--) edge.push(y * stride)
  const vertices = Array.from(positions.array)
  const uvs = Array.from(geometry.attributes.uv.array)
  const indices = Array.from(geometry.index!.array)
  const colors = faceColors
  const first = positions.count
  geometry.computeVertexNormals()
  const normals = geometry.attributes.normal
  for (const index of edge) {
    const x = positions.getX(index), y = positions.getY(index), z = positions.getZ(index)
    vertices.push(x, y, z, x - thickness * normals.getX(index), y - thickness * normals.getY(index), z - thickness * normals.getZ(index))
    const u = geometry.attributes.uv.getX(index), v = geometry.attributes.uv.getY(index)
    uvs.push(u, v, u, v)
    // The edge is a thin paper lip with a lighter face and shaded underside.
    colors.push(1.06, 1.06, 1.06, 0.70, 0.70, 0.70)
  }
  for (let i = 0; i < edge.length; i++) {
    const a = first + i * 2
    const b = first + ((i + 1) % edge.length) * 2
    indices.push(a, b, a + 1, b, b + 1, a + 1)
  }
  geometry.setAttribute('position', new Float32BufferAttribute(vertices, 3))
  geometry.setAttribute('uv', new Float32BufferAttribute(uvs, 2))
  geometry.setAttribute('color', new Float32BufferAttribute(colors, 3))
  geometry.setAttribute('normal', new Float32BufferAttribute(new Float32Array(vertices.length), 3))
  geometry.setIndex(indices)
  geometry.computeVertexNormals()
  return geometry
}
