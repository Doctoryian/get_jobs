// Minimal ISO/IEC 18004 QR Code encoder (Byte mode, EC Level M, Versions 1–10)
// Renders scannable SVG matrices completely offline with zero external requests.

type VersionSpec = {
  version: number
  size: number
  dataCodewords: number
  ecPerBlock: number
  blocks: Array<[count: number, dataWords: number]>
  alignment: number[]
}

const VERSIONS_M: VersionSpec[] = [
  { version: 1, size: 21, dataCodewords: 16, ecPerBlock: 10, blocks: [[1, 16]], alignment: [] },
  { version: 2, size: 25, dataCodewords: 28, ecPerBlock: 16, blocks: [[1, 28]], alignment: [6, 18] },
  { version: 3, size: 29, dataCodewords: 44, ecPerBlock: 26, blocks: [[1, 44]], alignment: [6, 22] },
  { version: 4, size: 33, dataCodewords: 64, ecPerBlock: 18, blocks: [[2, 32]], alignment: [6, 26] },
  { version: 5, size: 37, dataCodewords: 86, ecPerBlock: 24, blocks: [[2, 43]], alignment: [6, 30] },
  { version: 6, size: 41, dataCodewords: 108, ecPerBlock: 16, blocks: [[4, 27]], alignment: [6, 34] },
  { version: 7, size: 45, dataCodewords: 124, ecPerBlock: 18, blocks: [[4, 31]], alignment: [6, 22, 38] },
  { version: 8, size: 49, dataCodewords: 154, ecPerBlock: 22, blocks: [[2, 38], [2, 39]], alignment: [6, 24, 42] },
  { version: 9, size: 53, dataCodewords: 182, ecPerBlock: 22, blocks: [[3, 36], [2, 37]], alignment: [6, 26, 46] },
  { version: 10, size: 57, dataCodewords: 216, ecPerBlock: 26, blocks: [[4, 43], [1, 44]], alignment: [6, 28, 50] },
]

const GF_EXP = new Uint8Array(512)
const GF_LOG = new Uint8Array(256)
{
  let x = 1
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x
    GF_LOG[x] = i
    x <<= 1
    if (x & 0x100) x ^= 0x11d
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255]
}

function gfMul(a: number, b: number): number {
  return a === 0 || b === 0 ? 0 : GF_EXP[GF_LOG[a] + GF_LOG[b]]
}

function rsGenerator(degree: number): Uint8Array {
  let poly = new Uint8Array([1])
  for (let i = 0; i < degree; i++) {
    const next = new Uint8Array(poly.length + 1)
    const root = GF_EXP[i]
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j]
      next[j + 1] ^= gfMul(poly[j], root)
    }
    poly = next
  }
  return poly
}

function rsRemainder(data: Uint8Array, ecCount: number): Uint8Array {
  const gen = rsGenerator(ecCount)
  const rem = new Uint8Array(ecCount)
  for (let i = 0; i < data.length; i++) {
    const factor = data[i] ^ rem[0]
    rem.copyWithin(0, 1)
    rem[ecCount - 1] = 0
    if (factor !== 0) {
      for (let j = 0; j < ecCount; j++) {
        rem[j] ^= gfMul(gen[j + 1], factor)
      }
    }
  }
  return rem
}

function formatBitsM(mask: number): number {
  const data = mask & 0x7 // EC level M = 00
  let rem = data << 10
  for (let i = 4; i >= 0; i--) {
    if ((rem >> (i + 10)) & 1) rem ^= 0x537 << i
  }
  return ((data << 10) | rem) ^ 0x5412
}

function versionBits(version: number): number {
  let rem = version << 12
  for (let i = 5; i >= 0; i--) {
    if ((rem >> (i + 12)) & 1) rem ^= 0x1f25 << i
  }
  return (version << 12) | rem
}

function buildDataCodewords(bytes: Uint8Array, spec: VersionSpec): Uint8Array {
  const bits: number[] = []
  const pushBits = (val: number, len: number) => {
    for (let i = len - 1; i >= 0; i--) bits.push((val >> i) & 1)
  }
  // Byte mode indicator 0100
  pushBits(0b0100, 4)
  pushBits(bytes.length, spec.version <= 9 ? 8 : 16)
  for (const b of bytes) pushBits(b, 8)

  const capacityBits = spec.dataCodewords * 8
  const terminator = Math.min(4, capacityBits - bits.length)
  for (let i = 0; i < terminator; i++) bits.push(0)
  while (bits.length % 8 !== 0) bits.push(0)

  const out = new Uint8Array(spec.dataCodewords)
  const byteLen = bits.length / 8
  for (let i = 0; i < byteLen; i++) {
    let v = 0
    for (let b = 0; b < 8; b++) v = (v << 1) | bits[i * 8 + b]
    out[i] = v
  }
  const padBytes = [0xec, 0x11]
  for (let i = byteLen, p = 0; i < spec.dataCodewords; i++, p = 1 - p) {
    out[i] = padBytes[p]
  }
  return out
}

function interleave(data: Uint8Array, spec: VersionSpec): Uint8Array {
  const dataBlocks: Uint8Array[] = []
  const ecBlocks: Uint8Array[] = []
  let offset = 0
  let maxDataLen = 0
  for (const [count, words] of spec.blocks) {
    maxDataLen = Math.max(maxDataLen, words)
    for (let i = 0; i < count; i++) {
      const slice = data.subarray(offset, offset + words)
      offset += words
      dataBlocks.push(slice)
      ecBlocks.push(rsRemainder(slice, spec.ecPerBlock))
    }
  }
  const total = data.length + ecBlocks.length * spec.ecPerBlock
  const out = new Uint8Array(total)
  let pos = 0
  for (let col = 0; col < maxDataLen; col++) {
    for (const blk of dataBlocks) {
      if (col < blk.length) out[pos++] = blk[col]
    }
  }
  for (let col = 0; col < spec.ecPerBlock; col++) {
    for (const blk of ecBlocks) out[pos++] = blk[col]
  }
  return out
}

function maskBit(mask: number, r: number, c: number): boolean {
  switch (mask) {
    case 0: return (r + c) % 2 === 0
    case 1: return r % 2 === 0
    case 2: return c % 3 === 0
    case 3: return (r + c) % 3 === 0
    case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0
    case 5: return ((r * c) % 2) + ((r * c) % 3) === 0
    case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0
    default: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0
  }
}

function penalty(grid: Uint8Array, size: number): number {
  let score = 0
  const at = (r: number, c: number) => grid[r * size + c]
  for (let r = 0; r < size; r++) {
    let run = 1
    for (let c = 1; c < size; c++) {
      if (at(r, c) === at(r, c - 1)) {
        run++
      } else {
        if (run >= 5) score += 3 + (run - 5)
        run = 1
      }
    }
    if (run >= 5) score += 3 + (run - 5)
  }
  for (let c = 0; c < size; c++) {
    let run = 1
    for (let r = 1; r < size; r++) {
      if (at(r, c) === at(r - 1, c)) {
        run++
      } else {
        if (run >= 5) score += 3 + (run - 5)
        run = 1
      }
    }
    if (run >= 5) score += 3 + (run - 5)
  }
  for (let r = 0; r < size - 1; r++) {
    for (let c = 0; c < size - 1; c++) {
      const v = at(r, c)
      if (v === at(r, c + 1) && v === at(r + 1, c) && v === at(r + 1, c + 1)) score += 3
    }
  }
  return score
}

export type QrMatrix = { size: number; modules: Uint8Array }

export function encodeQrMatrix(text: string): QrMatrix | null {
  const bytes = new TextEncoder().encode(text)
  const spec = VERSIONS_M.find((v) => {
    const headerBits = 4 + (v.version <= 9 ? 8 : 16)
    return headerBits + bytes.length * 8 <= v.dataCodewords * 8
  })
  if (!spec) return null

  const size = spec.size
  const base = new Uint8Array(size * size)
  const reserved = new Uint8Array(size * size)

  const setFn = (r: number, c: number, dark: boolean) => {
    if (r < 0 || c < 0 || r >= size || c >= size) return
    const idx = r * size + c
    base[idx] = dark ? 1 : 0
    reserved[idx] = 1
  }

  const drawFinder = (top: number, left: number) => {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const r = top + dr
        const c = left + dc
        if (r < 0 || c < 0 || r >= size || c >= size) continue
        const inBorder = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6
        const dark =
          inBorder &&
          (dr === 0 || dr === 6 || dc === 0 || dc === 6 || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4))
        setFn(r, c, dark)
      }
    }
  }

  drawFinder(0, 0)
  drawFinder(0, size - 7)
  drawFinder(size - 7, 0)

  for (let i = 8; i < size - 8; i++) {
    setFn(6, i, i % 2 === 0)
    setFn(i, 6, i % 2 === 0)
  }

  for (const r of spec.alignment) {
    for (const c of spec.alignment) {
      if (reserved[r * size + c]) continue
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) {
          const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1
          setFn(r + dr, c + dc, dark)
        }
      }
    }
  }

  // Reserve format info & dark module
  for (let i = 0; i <= 8; i++) {
    if (i !== 6) {
      reserved[8 * size + i] = 1
      reserved[i * size + 8] = 1
    }
  }
  for (let i = size - 8; i < size; i++) {
    reserved[8 * size + i] = 1
    reserved[i * size + 8] = 1
  }
  setFn(size - 8, 8, true)

  if (spec.version >= 7) {
    const bits = versionBits(spec.version)
    for (let i = 0; i < 18; i++) {
      const dark = ((bits >> i) & 1) === 1
      const a = Math.floor(i / 3)
      const b = size - 11 + (i % 3)
      setFn(a, b, dark)
      setFn(b, a, dark)
    }
  }

  const codewords = interleave(buildDataCodewords(bytes, spec), spec)
  let bitIndex = 0
  const totalBits = codewords.length * 8
  let upward = true
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5
    for (let step = 0; step < size; step++) {
      const r = upward ? size - 1 - step : step
      for (let dx = 0; dx < 2; dx++) {
        const c = right - dx
        const idx = r * size + c
        if (reserved[idx]) continue
        let dark = false
        if (bitIndex < totalBits) {
          dark = ((codewords[bitIndex >> 3] >> (7 - (bitIndex & 7))) & 1) === 1
          bitIndex++
        }
        base[idx] = dark ? 1 : 0
      }
    }
    upward = !upward
  }

  let bestGrid = base
  let bestPenalty = Number.POSITIVE_INFINITY
  for (let mask = 0; mask < 8; mask++) {
    const candidate = new Uint8Array(base)
    for (let r = 0; r < size; r++) {
      for (let c = 0; c < size; c++) {
        const idx = r * size + c
        if (!reserved[idx] && maskBit(mask, r, c)) {
          candidate[idx] ^= 1
        }
      }
    }
    const fmt = formatBitsM(mask)
    const bit = (i: number) => ((fmt >> i) & 1)
    // Around top-left finder
    for (let i = 0; i <= 5; i++) candidate[8 * size + i] = bit(14 - i)
    candidate[8 * size + 7] = bit(8)
    candidate[8 * size + 8] = bit(7)
    candidate[7 * size + 8] = bit(6)
    for (let i = 9; i < 15; i++) candidate[(14 - i) * size + 8] = bit(14 - i)
    // Split across top-right and bottom-left finders
    for (let i = 0; i < 8; i++) candidate[8 * size + (size - 1 - i)] = bit(i)
    for (let i = 0; i < 7; i++) candidate[(size - 1 - i) * size + 8] = bit(14 - i)

    const p = penalty(candidate, size)
    if (p < bestPenalty) {
      bestPenalty = p
      bestGrid = candidate
    }
  }

  return { size, modules: bestGrid }
}

export function qrSvgPath(matrix: QrMatrix, quietZone = 4): { viewBox: string; path: string } {
  const full = matrix.size + quietZone * 2
  const parts: string[] = []
  for (let r = 0; r < matrix.size; r++) {
    for (let c = 0; c < matrix.size; c++) {
      if (matrix.modules[r * matrix.size + c]) {
        parts.push(`M${c + quietZone},${r + quietZone}h1v1h-1z`)
      }
    }
  }
  return { viewBox: `0 0 ${full} ${full}`, path: parts.join('') }
}
