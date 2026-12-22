import { guessDateOrder, readDate } from './import-dates';

describe('readDate', () => {
  it('reads dates that begin with the year or name the month, whatever the order', () => {
    for (const order of ['DMY', 'MDY'] as const) {
      expect(readDate('2026-04-03', order)).toBe('2026-04-03');
      expect(readDate('2026/4/3', order)).toBe('2026-04-03');
      expect(readDate('3 Apr 2026', order)).toBe('2026-04-03');
      expect(readDate('3-Apr-26', order)).toBe('2026-04-03');
      expect(readDate('April 3rd, 2026', order)).toBe('2026-04-03');
      expect(readDate('Fri, 3 April 2026', order)).toBe('2026-04-03');
      expect(readDate('1 Sept 2026', order)).toBe('2026-09-01');
    }
  });

  it('reads the two orders of numbers', () => {
    expect(readDate('03/04/2026', 'DMY')).toBe('2026-04-03');
    expect(readDate('03/04/2026', 'MDY')).toBe('2026-03-04');
    expect(readDate('3.4.26', 'DMY')).toBe('2026-04-03');
    expect(readDate('25/12/2026', 'MDY')).toBeNull();
  });

  it('drops the time, as Trello and Jira write it', () => {
    expect(readDate('2026-03-12T09:30:00.000Z', 'DMY')).toBe('2026-03-12');
    expect(readDate('12/Mar/26 5:00 PM', 'MDY')).toBe('2026-03-12');
    expect(readDate('03/04/2026 17:00', 'DMY')).toBe('2026-04-03');
  });

  it('refuses what is not a date', () => {
    for (const text of ['', 'soon', '31/02/2026', '2026-13-01', '46115', '3 Foo 2026', '03/04/0206', '03/04']) {
      expect(readDate(text, 'DMY'), text).toBeNull();
    }
    // The 29th of February only in a leap year.
    expect(readDate('29/02/2028', 'DMY')).toBe('2028-02-29');
    expect(readDate('29/02/2026', 'DMY')).toBeNull();
  });
});

describe('guessDateOrder', () => {
  it('is settled by one date that only fits one way', () => {
    expect(guessDateOrder(['03/04/2026', '05/04/2026', '25/04/2026'])).toBe('DMY');
    expect(guessDateOrder(['03/04/2026', '04/25/2026'])).toBe('MDY');
  });

  it('asks when every date fits both ways', () => {
    expect(guessDateOrder(['03/04/2026', '05.06.2026'])).toBe('AMBIGUOUS');
    // And when the column contradicts itself.
    expect(guessDateOrder(['25/04/2026', '04/25/2026'])).toBe('AMBIGUOUS');
  });

  it('does not ask when it makes no difference', () => {
    expect(guessDateOrder([])).toBe('ANY');
    expect(guessDateOrder(['2026-04-03', '3 Apr 2026', '04/04/2026', 'soon'])).toBe('ANY');
  });

  it('takes the order that fits more when none fits all', () => {
    expect(guessDateOrder(['25/04/2026', '26/04/2026', '04/25/2026'])).toBe('DMY');
  });
});
