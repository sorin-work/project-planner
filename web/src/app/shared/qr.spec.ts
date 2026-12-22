import { TestBed } from '@angular/core/testing';
import { errorCorrection, formatBits, qrCode, qrPath, versionBits, versionFor } from './qr';
import { QrCode } from './qr-code';

const text = (modules: boolean[][]) => modules.map((row) => row.map((dark) => (dark ? '#' : '.')).join('')).join('\n');

async function hash(value: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('').slice(0, 16);
}

/** What the app really draws: 112 bytes, version 7, four blocks, alignment patterns and version information. */
const URI = 'otpauth://totp/project-planner:demo%40example.com?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=project-planner';

describe('QR codes', () => {
  it('works out the error correction of the example in the standard', () => {
    // ISO/IEC 18004, annex I: "01234567" as version 1-M.
    const data = [0x10, 0x20, 0x0c, 0x56, 0x61, 0x80, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11];
    expect(errorCorrection(data, 10)).toEqual([0xa5, 0x24, 0xd4, 0xc1, 0xed, 0x36, 0xc7, 0x87, 0x2c, 0x55]);
  });

  it('works out the format and version information of the examples in the standard', () => {
    // Annex C: level M with mask 5. Annex D: version 7.
    expect(formatBits(5)).toBe(0b100000011001110);
    expect(versionBits(7)).toBe(0b000111110010010100);
  });

  it('takes the smallest version that fits, by the capacities of the standard', () => {
    // Table 7, bytes at level M.
    const capacities: [number, number][] = [[1, 14], [2, 26], [6, 106], [7, 122], [9, 180], [10, 213], [20, 666], [40, 2331]];
    for (const [version, bytes] of capacities) {
      expect(versionFor(bytes)).toBe(version);
      if (version < 40) {
        expect(versionFor(bytes + 1)).toBe(version + 1);
      }
    }
    expect(() => qrCode('x'.repeat(2332))).toThrow();
  });

  it('draws the same code as other encoders', () => {
    // As python-qrcode 8 and segno 1.6 draw it, both told to take mask 2.
    expect(text(qrCode('otpauth://totp', 2))).toBe(
      `
#######..#.##.#######
#.....#..##.#.#.....#
#.###.#.#.#...#.###.#
#.###.#.#####.#.###.#
#.###.#.##..#.#.###.#
#.....#.#.#.#.#.....#
#######.#.#.#.#######
........##..#........
#.#####.....#.#####..
#.###....#.#..#.#####
..#.####...##.##..##.
.####...#...#..#.####
###..###.####.####.##
........##.#.####.#.#
#######..######...##.
#.....#.#..#...#.##.#
#.###.#.##.#..#....##
#.###.#.#....##.#.#..
#.###.#.#..####..##..
#.....#..##.##...##..
#######.#..####..#.#.`.trim(),
    );
  });

  it('draws an address for an authenticator app the same as another encoder, with every mask', async () => {
    // The hashes of what python-qrcode 8 draws, in the notation above.
    const known = [
      'b8dc419250ae9e65', '7c257d311744a180', '02c3753f30349488', '310e27e841c4e7cc',
      '6da85eb8fecdf401', '09988810e9a12712', 'ab7107e7e7730fe0', '744b87280d5f970b',
    ];
    const drawn = await Promise.all(known.map((_, mask) => hash(text(qrCode(URI, mask)))));
    expect(drawn).toEqual(known);
    expect(known).toContain(await hash(text(qrCode(URI))));
  });

  it('draws one path over the dark modules', () => {
    expect(qrPath([[true, true, false, true], [false, false, false, false], [false, true, true, true]])).toBe(
      'M0 0h2v1h-2zM3 0h1v1h-1zM1 2h3v1h-3z',
    );
  });

  it('shows it dark on white with the quiet border and a name', async () => {
    const fixture = TestBed.createComponent(QrCode);
    fixture.componentRef.setInput('text', URI);
    fixture.componentRef.setInput('label', 'QR code');
    await fixture.whenStable();
    const svg = (fixture.nativeElement as HTMLElement).querySelector('svg')!;
    expect(svg.getAttribute('viewBox')).toBe('0 0 53 53');
    expect(svg.getAttribute('aria-label')).toBe('QR code');
    expect(svg.querySelector('path')!.getAttribute('transform')).toBe('translate(4 4)');
    expect(svg.querySelector('path')!.getAttribute('d')).toMatch(/^M0 0h7v1h-7z/);
  });
});
