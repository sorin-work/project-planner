import { CsvReader } from './csv-reader';

const cells = (text: string) => new CsvReader(text).rows.map((row) => row.cells);

describe('CsvReader', () => {
  it('reads cells and rows', () => {
    expect(cells('Title,Start\nDesign,2026-03-02\nBuild,2026-03-09')).toEqual([
      ['Title', 'Start'],
      ['Design', '2026-03-02'],
      ['Build', '2026-03-09'],
    ]);
  });

  it('reads quoted cells with delimiters, doubled quotes and line breaks in them', () => {
    expect(cells('Title,Notes\n"Design, build","He said ""soon"""\n"Two\nlines","a\r\nb"\n""""," "" "')).toEqual([
      ['Title', 'Notes'],
      ['Design, build', 'He said "soon"'],
      ['Two\nlines', 'a\nb'],
      ['"', ' " '],
    ]);
  });

  it('takes a quote in the middle of a cell as a character', () => {
    expect(cells('Title,Size\nScreen,24" wide\n"a"b,c')).toEqual([['Title', 'Size'], ['Screen', '24" wide'], ['ab', 'c']]);
  });

  it('tells which row a quote was opened in that is never closed', () => {
    const reader = new CsvReader('Title,Notes\nA,fine\nB,"not closed\nC,lost');
    expect(reader.unclosedQuote).toBe(3);
    expect(reader.rows).toHaveLength(3);
    expect(new CsvReader('Title\n"closed"').unclosedQuote).toBeNull();
  });

  it('reads every kind of line end', () => {
    const expected = [['a', 'b'], ['c', 'd']];
    expect(cells('a,b\r\nc,d\r\n')).toEqual(expected);
    expect(cells('a,b\nc,d\n')).toEqual(expected);
    expect(cells('a,b\rc,d\r')).toEqual(expected);
    expect(cells('a,b\nc,d')).toEqual(expected);
  });

  it('leaves out empty rows but keeps the numbers of the others', () => {
    const reader = new CsvReader('Title;Due\n\nA;1\n;\n"B\nb";2\n;;;\n\n\n');
    expect(reader.rows).toEqual([
      { number: 1, cells: ['Title', 'Due'] },
      { number: 3, cells: ['A', '1'] },
      // The line break in the row above does not make it two.
      { number: 5, cells: ['B\nb', '2'] },
    ]);
  });

  it('keeps rows that are shorter or longer than the first', () => {
    expect(cells('a,b,c\n1\n1,2,3,4\n1,,3\n1,2,')).toEqual([['a', 'b', 'c'], ['1'], ['1', '2', '3', '4'], ['1', '', '3'], ['1', '2', '']]);
  });

  it('finds the delimiter by what makes even rows', () => {
    const delimiter = (text: string) => new CsvReader(text).delimiter;
    expect(delimiter('Title,Due\nA,1')).toBe(',');
    expect(delimiter('Title;Estimate\nA;1,5\nB;2,5')).toBe(';');
    expect(delimiter('Title;Notes, remarks;Due\nA;one, two, three;1\nB;;2')).toBe(';');
    expect(delimiter('Title\tNotes\nA\tone, two; three\nB\t')).toBe('\t');
    // The semicolons are inside quotes and do not count.
    expect(delimiter('Title,Notes\n"a;b;c",x\n"d;e;f",y')).toBe(',');
    expect(delimiter('Just one column\nA\nB, with a comma')).toBe(',');
    expect(delimiter('')).toBe(',');
  });

  it("follows Excel's line that names the delimiter", () => {
    const reader = new CsvReader('sep=;\r\nTitle;Due\r\nA;1');
    expect(reader.delimiter).toBe(';');
    expect(reader.rows[0]).toEqual({ number: 1, cells: ['Title', 'Due'] });
  });

  it('gives back what our own export put an apostrophe before', () => {
    // As CsvWriter writes "=1+1", "-5 degrees", "@tom, please" and a text that starts with an apostrophe of its own.
    expect(cells(`'=1+1,'-5 degrees,"'@tom, please",'+49,'tis fine,'`)).toEqual([['=1+1', '-5 degrees', '@tom, please', '+49', "'tis fine", "'"]]);
  });

  it('finds nothing in nothing', () => {
    expect(cells('')).toEqual([]);
    expect(cells('\uFEFF\r\n \r\n')).toEqual([]);
  });
});

describe('CsvReader.decode', () => {
  const read = (...bytes: number[]) => new CsvReader(CsvReader.decode(new Uint8Array(bytes))).rows[0].cells;

  it('reads UTF-8 with and without a byte order mark', () => {
    expect(read(0xc3, 0xa9, 0x2c, 0x61)).toEqual(['é', 'a']);
    expect(read(0xef, 0xbb, 0xbf, 0xc3, 0xa9, 0x2c, 0x61)).toEqual(['é', 'a']);
  });

  it('reads Windows-1252 when the bytes are not UTF-8', () => {
    // "é;€;ü" as Excel saves it.
    expect(read(0xe9, 0x3b, 0x80, 0x3b, 0xfc)).toEqual(['é', '€', 'ü']);
  });

  it('reads UTF-16, which Excel calls Unicode text', () => {
    expect(read(0xff, 0xfe, 0x61, 0x00, 0x09, 0x00, 0xe9, 0x00)).toEqual(['a', 'é']);
    expect(read(0xfe, 0xff, 0x00, 0x61, 0x00, 0x09, 0x00, 0xe9)).toEqual(['a', 'é']);
  });
});
