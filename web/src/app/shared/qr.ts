/**
 * QR codes, ISO/IEC 18004: text as bytes (UTF-8), error correction level M, versions 1 to
 * 40. Our own, because the only QR code the app draws holds a secret that must not go to a
 * server that draws pictures, and because a library is a lot for one picture.
 */

/** Error correction codewords in each block at level M, by version (table 9 of the standard). */
const EC_PER_BLOCK = [
  10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26,
  26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
];
/** How many blocks the codewords are split into at level M, by version. */
const BLOCKS = [
  1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16,
  17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49,
];
/** The two bits for level M in the format information. */
const LEVEL_M = 0b00;

const MASKS: ((x: number, y: number) => boolean)[] = [
  (x, y) => (x + y) % 2 === 0,
  (_x, y) => y % 2 === 0,
  (x) => x % 3 === 0,
  (x, y) => (x + y) % 3 === 0,
  (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0,
  (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
  (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0,
  (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
];

/** The modules of the code, row by row, true for dark. The quiet zone around it is left to whoever draws it. */
export function qrCode(text: string, mask?: number): boolean[][] {
  const bytes = new TextEncoder().encode(text);
  const version = versionFor(bytes.length);
  const codewords = interleave(dataCodewords(bytes, version), version);
  if (mask !== undefined) {
    return draw(codewords, version, mask);
  }
  const drawn = MASKS.map((_, i) => draw(codewords, version, i));
  return drawn.reduce((best, next) => (penalty(next) < penalty(best) ? next : best));
}

/** One path for all dark modules, a run of them in a row at a time. */
export function qrPath(modules: boolean[][]): string {
  let path = '';
  modules.forEach((row, y) => {
    for (let x = 0; x < row.length; x++) {
      let run = 0;
      while (row[x + run]) {
        run++;
      }
      if (run) {
        path += `M${x} ${y}h${run}v1h-${run}z`;
        x += run;
      }
    }
  });
  return path;
}

/** Codewords of a version, data and error correction together. */
function totalCodewords(version: number): number {
  let modules = (16 * version + 128) * version + 64;
  if (version >= 2) {
    const align = Math.floor(version / 7) + 2;
    modules -= (25 * align - 10) * align - 55;
    if (version >= 7) {
      modules -= 36;
    }
  }
  return Math.floor(modules / 8);
}

function dataCapacity(version: number): number {
  return totalCodewords(version) - EC_PER_BLOCK[version - 1] * BLOCKS[version - 1];
}

/** The length field of the byte mode is longer from version 10 on. */
function lengthBits(version: number): number {
  return version < 10 ? 8 : 16;
}

/** The smallest version that holds so many bytes. */
export function versionFor(length: number): number {
  for (let version = 1; version <= 40; version++) {
    if (4 + lengthBits(version) + length * 8 <= dataCapacity(version) * 8) {
      return version;
    }
  }
  throw new Error('Too long for a QR code');
}

function dataCodewords(bytes: Uint8Array, version: number): number[] {
  const bits: number[] = [];
  const push = (value: number, length: number) => {
    for (let i = length - 1; i >= 0; i--) {
      bits.push((value >>> i) & 1);
    }
  };
  const capacity = dataCapacity(version) * 8;
  push(0b0100, 4);
  push(bytes.length, lengthBits(version));
  bytes.forEach((b) => push(b, 8));
  push(0, Math.min(4, capacity - bits.length));
  push(0, (8 - (bits.length % 8)) % 8);
  for (let pad = 0xec; bits.length < capacity; pad ^= 0xec ^ 0x11) {
    push(pad, 8);
  }
  const words: number[] = [];
  for (let i = 0; i < bits.length; i += 8) {
    words.push(bits.slice(i, i + 8).reduce((word, bit) => (word << 1) | bit, 0));
  }
  return words;
}

/** Splits the data into blocks, works out each one's error correction and takes a codeword of each in turn. */
function interleave(data: number[], version: number): number[] {
  const count = BLOCKS[version - 1];
  const short = Math.floor(data.length / count);
  const shortBlocks = count - (data.length % count);
  const blocks: number[][] = [];
  let from = 0;
  for (let i = 0; i < count; i++) {
    const length = i < shortBlocks ? short : short + 1;
    blocks.push(data.slice(from, from + length));
    from += length;
  }
  const corrections = blocks.map((block) => errorCorrection(block, EC_PER_BLOCK[version - 1]));
  const result: number[] = [];
  for (let i = 0; i <= short; i++) {
    blocks.forEach((block) => i < block.length && result.push(block[i]));
  }
  for (let i = 0; i < EC_PER_BLOCK[version - 1]; i++) {
    corrections.forEach((words) => result.push(words[i]));
  }
  return result;
}

/** Multiplication in the field of 256 elements the standard uses (x^8 + x^4 + x^3 + x^2 + 1). */
function multiply(a: number, b: number): number {
  let product = 0;
  for (let i = 7; i >= 0; i--) {
    product = (product << 1) ^ ((product >>> 7) * 0x11d);
    product ^= ((b >>> i) & 1) * a;
  }
  return product;
}

/** Reed-Solomon: the remainder of the data divided by the generator polynomial of that degree. */
export function errorCorrection(data: number[], degree: number): number[] {
  const generator = new Array<number>(degree).fill(0);
  generator[degree - 1] = 1;
  let root = 1;
  for (let i = 0; i < degree; i++) {
    for (let j = 0; j < degree; j++) {
      generator[j] = multiply(generator[j], root) ^ (generator[j + 1] ?? 0);
    }
    root = multiply(root, 2);
  }
  const remainder = new Array<number>(degree).fill(0);
  for (const word of data) {
    const factor = word ^ remainder.shift()!;
    remainder.push(0);
    generator.forEach((g, i) => (remainder[i] ^= multiply(g, factor)));
  }
  return remainder;
}

/** The five bits of level and mask with their ten check bits. */
export function formatBits(mask: number): number {
  const data = (LEVEL_M << 3) | mask;
  let check = data;
  for (let i = 0; i < 10; i++) {
    check = (check << 1) ^ ((check >>> 9) * 0x537);
  }
  return ((data << 10) | check) ^ 0x5412;
}

/** The six bits of the version with their twelve check bits, drawn from version 7 on. */
export function versionBits(version: number): number {
  let check = version;
  for (let i = 0; i < 12; i++) {
    check = (check << 1) ^ ((check >>> 11) * 0x1f25);
  }
  return (version << 12) | check;
}

/** The rows and columns the centres of the alignment patterns are on. */
function alignmentPositions(version: number): number[] {
  if (version === 1) {
    return [];
  }
  const count = Math.floor(version / 7) + 2;
  // The standard spaces them evenly from the right, in even steps. Version 32 is its one exception.
  const step = version === 32 ? 26 : Math.ceil((version * 4 + 4) / (count * 2 - 2)) * 2;
  const last = version * 4 + 10;
  return [6, ...Array.from({ length: count - 1 }, (_, i) => last - (count - 2 - i) * step)];
}

function draw(codewords: number[], version: number, mask: number): boolean[][] {
  const size = version * 4 + 17;
  const modules = Array.from({ length: size }, () => new Array<boolean>(size).fill(false));
  /** What is no data: the patterns to find the code by, and the format and version information. */
  const fixed = Array.from({ length: size }, () => new Array<boolean>(size).fill(false));
  const set = (x: number, y: number, dark: boolean) => {
    if (x >= 0 && y >= 0 && x < size && y < size) {
      modules[y][x] = dark;
      fixed[y][x] = true;
    }
  };

  for (let i = 0; i < size; i++) {
    set(6, i, i % 2 === 0);
    set(i, 6, i % 2 === 0);
  }
  for (const [cx, cy] of [[3, 3], [size - 4, 3], [3, size - 4]]) {
    for (let dy = -4; dy <= 4; dy++) {
      for (let dx = -4; dx <= 4; dx++) {
        const ring = Math.max(Math.abs(dx), Math.abs(dy));
        set(cx + dx, cy + dy, ring !== 2 && ring !== 4);
      }
    }
  }
  const positions = alignmentPositions(version);
  const last = positions.length - 1;
  positions.forEach((cx, i) =>
    positions.forEach((cy, j) => {
      const onFinder = (i === 0 && j === 0) || (i === 0 && j === last) || (i === last && j === 0);
      for (let dy = -2; dy <= 2 && !onFinder; dy++) {
        for (let dx = -2; dx <= 2; dx++) {
          set(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
        }
      }
    }),
  );

  // Both copies of the format information, the lowest bit first.
  const format = formatBits(mask);
  for (let i = 0; i < 15; i++) {
    const dark = ((format >>> i) & 1) === 1;
    if (i < 8) {
      set(8, i < 6 ? i : i + 1, dark);
      set(size - 1 - i, 8, dark);
    } else {
      set(i === 8 ? 7 : 14 - i, 8, dark);
      set(8, size - 15 + i, dark);
    }
  }
  set(8, size - 8, true);
  if (version >= 7) {
    const bits = versionBits(version);
    for (let i = 0; i < 18; i++) {
      const dark = ((bits >>> i) & 1) === 1;
      const near = Math.floor(i / 3);
      const far = size - 11 + (i % 3);
      set(far, near, dark);
      set(near, far, dark);
    }
  }

  // The data, two columns at a time from the right, up and down in turn, around what is fixed.
  let bit = 0;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) {
      right = 5;
    }
    const up = ((right + 1) & 2) === 0;
    for (let i = 0; i < size; i++) {
      const y = up ? size - 1 - i : i;
      for (const x of [right, right - 1]) {
        if (!fixed[y][x]) {
          const dark = bit < codewords.length * 8 && ((codewords[bit >>> 3] >>> (7 - (bit & 7))) & 1) === 1;
          modules[y][x] = dark !== MASKS[mask](x, y);
          bit++;
        }
      }
    }
  }
  return modules;
}

/** How hard the code is to read, by the four rules of the standard. The mask with the least is taken. */
function penalty(modules: boolean[][]): number {
  const size = modules.length;
  const columns = modules.map((_, x) => modules.map((row) => row[x]));
  let points = 0;
  let dark = 0;
  for (const line of [...modules, ...columns]) {
    const text = line.map((m) => (m ? '1' : '0')).join('');
    for (const run of text.match(/0{5,}|1{5,}/g) ?? []) {
      points += run.length - 2;
    }
    // What looks like a finder pattern, with light on either side of it.
    for (let i = 0; i + 11 <= size; i++) {
      const part = text.slice(i, i + 11);
      if (part === '10111010000' || part === '00001011101') {
        points += 40;
      }
    }
  }
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      dark += modules[y][x] ? 1 : 0;
      if (y > 0 && x > 0 && modules[y][x] === modules[y - 1][x] && modules[y][x] === modules[y][x - 1] && modules[y][x] === modules[y - 1][x - 1]) {
        points += 3;
      }
    }
  }
  return points + Math.floor(Math.abs((dark * 20) / (size * size) - 10)) * 10;
}
