/** What a CSV file can put between its cells. Excel writes the semicolon where the comma is the decimal sign, and a copied range has tabs. */
export type Delimiter = ',' | ';' | '\t';

export interface CsvRow {
  /** The number a spreadsheet shows beside the row, counted from 1. A cell with line breaks is still one row. */
  number: number;
  cells: string[];
}

const DELIMITERS: Delimiter[] = [',', ';', '\t'];
/** How many rows are looked at to find the delimiter. */
const SAMPLE = 25;

/**
 * Reads CSV text as other programs write it: quoted cells with doubled quotes and line
 * breaks in them, a comma, a semicolon or a tab between the cells, any kind of line
 * end, a byte order mark. Rows with nothing in them are left out, but keep their number, so
 * that "row 12" is row 12 in the spreadsheet too. Rows can have different lengths.
 */
export class CsvReader {
  readonly delimiter: Delimiter;
  readonly rows: CsvRow[];
  /** The row a quote was opened in and never closed, which swallows the rest of the file. Null when all is well. */
  readonly unclosedQuote: number | null;

  constructor(text: string, delimiter?: Delimiter) {
    // Neither a byte order mark nor a zero character is part of what somebody wrote, and PostgreSQL refuses the latter.
    let source = text.replace(/^\uFEFF/, '').replaceAll('\u0000', '');
    // Excel's own way to name the delimiter. It is not a row, and Excel does not count it.
    const hint = /^sep=([,;\t])(?:\r\n|\r|\n|$)/i.exec(source);
    if (hint) {
      source = source.slice(hint[0].length);
    }
    this.delimiter = delimiter ?? (hint?.[1] as Delimiter | undefined) ?? CsvReader.detect(source);
    const { rows, unclosedQuote } = parse(source, this.delimiter);
    this.rows = rows
      .map((cells, i) => ({ number: i + 1, cells: cells.map(asWritten) }))
      .filter((row) => row.cells.some((cell) => cell.trim() !== ''));
    this.unclosedQuote = unclosedQuote;
  }

  /**
   * The delimiter that cuts most of the first rows into as many cells as the very first one.
   * Counting characters would be fooled by the commas in "1,5" and in descriptions.
   */
  static detect(text: string): Delimiter {
    let best: Delimiter = ',';
    let bestScore = 0;
    for (const delimiter of DELIMITERS) {
      const rows = parse(text, delimiter, SAMPLE).rows.filter((cells) => cells.some((cell) => cell.trim() !== ''));
      const columns = rows[0]?.length ?? 0;
      if (columns < 2) {
        continue;
      }
      const alike = rows.filter((cells) => cells.length === columns).length / rows.length;
      // More columns only decide between two that fit equally well.
      const score = alike + Math.min(columns, 99) / 1000;
      if (score > bestScore) {
        best = delimiter;
        bestScore = score;
      }
    }
    return best;
  }

  /**
   * The text of a file. UTF-8, or UTF-16 when a byte order mark says so. Bytes that are not
   * UTF-8 are read as Windows-1252, which is what Excel's plain "CSV" is in western Europe.
   */
  static decode(bytes: Uint8Array): string {
    if (bytes[0] === 0xff && bytes[1] === 0xfe) {
      return new TextDecoder('utf-16le').decode(bytes);
    }
    if (bytes[0] === 0xfe && bytes[1] === 0xff) {
      return new TextDecoder('utf-16be').decode(bytes);
    }
    try {
      return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
    } catch {
      return new TextDecoder('windows-1252').decode(bytes);
    }
  }
}

/** Our own CSV files put an apostrophe before a cell that a spreadsheet would run as a formula. It was not in the text. */
function asWritten(cell: string): string {
  return /^'[=+\-@\t\r]/.test(cell) ? cell.slice(1) : cell;
}

function parse(text: string, delimiter: Delimiter, limit = Infinity): { rows: string[][]; unclosedQuote: number | null } {
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let quoted = false;
  let at = 0;
  const endRow = () => {
    row.push(cell);
    rows.push(row);
    row = [];
    cell = '';
  };
  while (at < text.length && rows.length < limit) {
    const char = text[at];
    if (quoted) {
      if (char !== '"') {
        // A line break inside a quote belongs to the cell. Windows writes it as two characters.
        if (char === '\r') {
          cell += '\n';
          at += text[at + 1] === '\n' ? 2 : 1;
          continue;
        }
        cell += char;
      } else if (text[at + 1] === '"') {
        cell += '"';
        at++;
      } else {
        quoted = false;
      }
    } else if (char === '"' && cell === '') {
      quoted = true;
    } else if (char === delimiter) {
      row.push(cell);
      cell = '';
    } else if (char === '\n' || char === '\r') {
      if (char === '\r' && text[at + 1] === '\n') {
        at++;
      }
      endRow();
    } else {
      // A quote in the middle of a cell is only a character: 24" screen.
      cell += char;
    }
    at++;
  }
  const unclosedQuote = quoted ? rows.length + 1 : null;
  // The last row has no line break after it, unless the file ends with one.
  if (rows.length < limit && (cell !== '' || row.length > 0 || quoted)) {
    endRow();
  }
  return { rows, unclosedQuote };
}
