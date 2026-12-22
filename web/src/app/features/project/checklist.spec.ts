import { MAX_ITEMS, linesOf, moved, progressText, refusal } from './checklist';

describe('linesOf', () => {
  it('makes one item of each line that says something', () => {
    expect(linesOf('Send the invoice\r\n\r\n  Tell the client  \n\t\nArchive\n')).toEqual(['Send the invoice', 'Tell the client', 'Archive']);
    expect(linesOf(' \n ')).toEqual([]);
  });

  it('strips bullets, numbers and boxes', () => {
    expect(linesOf('- one\n* two\n• three\n+ four\n1. five\n12) six\n[ ] seven\n- [ ] eight\n* [x] nine\n3. [X] ten\n[] eleven\n☐ twelve'))
      .toEqual(['one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine', 'ten', 'eleven', 'twelve']);
  });

  it('drops a marker with nothing after it', () => {
    expect(linesOf('-\n- \n2.\n- [ ]\n[ ]\nreal')).toEqual(['real']);
  });

  it('leaves alone what only looks like a marker', () => {
    const lines = ['3.5 hours of testing', '2026. A good year', '-5 degrees', '*important*', '[x](a link)', '[draft] letter', 'a - b', '10 cards'];
    expect(linesOf(lines.join('\n'))).toEqual(lines);
  });
});

describe('refusal', () => {
  it('says how many still fit and names a text that is too long', () => {
    expect(refusal(['a', 'b'], MAX_ITEMS - 2)).toBeNull();
    expect(refusal(['a', 'b'], MAX_ITEMS - 1)).toContain('room for 1 more');
    expect(refusal(['a'], MAX_ITEMS)).toContain('this one is full');
    expect(refusal(['a', 'x'.repeat(500)], 0)).toBeNull();
    expect(refusal(['a', 'x'.repeat(501)], 0)).toContain('longer than 500 characters');
  });
});

describe('moved', () => {
  const ids = (id: number, place: number) => moved([{ id: 1 }, { id: 2 }, { id: 3 }], id, place).map((i) => i.id);

  it('puts an item in its place among the others', () => {
    expect(ids(1, 1)).toEqual([2, 1, 3]);
    expect(ids(1, 2)).toEqual([2, 3, 1]);
    expect(ids(3, 0)).toEqual([3, 1, 2]);
    expect(ids(2, 1)).toEqual([1, 2, 3]);
    expect(ids(9, 0)).toEqual([1, 2, 3]);
  });
});

describe('progressText', () => {
  it('says what is open', () => {
    expect(progressText(0, 0)).toBe('');
    expect(progressText(2, 5)).toBe('2/5 done, 3 open');
    expect(progressText(5, 5)).toBe('5/5 done');
  });
});
