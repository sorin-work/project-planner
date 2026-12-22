import { guessEstimateUnit, readEstimate, readPriority, readStatus, readYesNo } from './import-values';

describe('reading the words of other tools', () => {
  it('knows the usual names of a status', () => {
    expect(['To Do', 'to-do', 'Backlog', 'Open'].map(readStatus)).toEqual(['TODO', 'TODO', 'TODO', 'TODO']);
    expect(['In Progress', 'IN_PROGRESS', 'Doing'].map(readStatus)).toEqual(['IN_PROGRESS', 'IN_PROGRESS', 'IN_PROGRESS']);
    expect(['In review', 'QA', 'Done', 'Closed'].map(readStatus)).toEqual(['IN_REVIEW', 'IN_REVIEW', 'DONE', 'DONE']);
    expect(['Blocked', '', '?'].map(readStatus)).toEqual([null, null, null]);
  });

  it('knows the usual names of a priority', () => {
    expect(['low', 'Lowest', 'Normal', 'HIGH', 'Highest', 'Blocker', 'P1'].map(readPriority)).toEqual(['LOW', 'LOW', 'MEDIUM', 'HIGH', 'URGENT', 'URGENT', null]);
  });

  it('knows yes and no', () => {
    expect(['Yes', 'TRUE', 'x', '1', 'no', 'False', '0', 'maybe'].map(readYesNo)).toEqual([true, true, true, true, false, false, false, null]);
  });
});

describe('readEstimate', () => {
  it('reads hours with a point or a comma', () => {
    expect(readEstimate('8')).toBe(8);
    expect(readEstimate('1,5')).toBe(1.5);
    expect(readEstimate('1.5 h')).toBe(1.5);
    expect(readEstimate('12 hours')).toBe(12);
    expect(readEstimate('0,125')).toBe(0.13);
    expect(readEstimate('1h 30m')).toBe(1.5);
    expect(readEstimate('90m')).toBe(1.5);
    expect(readEstimate('1:15')).toBe(1.25);
  });

  it('reads thousands only where there is no doubt', () => {
    expect(readEstimate('1.234,50')).toBe(1234.5);
    expect(readEstimate('1,234.50')).toBe(1234.5);
    expect(readEstimate('1 200')).toBe(1200);
    expect(readEstimate('1,500')).toBe('THOUSANDS');
    expect(readEstimate('1.500')).toBe('THOUSANDS');
  });

  it('refuses what is not a time', () => {
    for (const text of ['-3', '3 days', 'a lot', '1,2,3', '']) {
      expect(readEstimate(text), text).toBeNull();
    }
  });

  it('reads the seconds of Jira', () => {
    expect(readEstimate('28800', 'SECONDS')).toBe(8);
    expect(readEstimate('90', 'MINUTES')).toBe(1.5);
    // A unit in the cell is worth more than the one of the column.
    expect(readEstimate('8h', 'SECONDS')).toBe(8);
    expect(guessEstimateUnit('Original estimate', ['28800', '3600'])).toBe('SECONDS');
    expect(guessEstimateUnit('Original estimate', ['8', '3600'])).toBe('HOURS');
    expect(guessEstimateUnit('Estimate', ['60', '120'])).toBe('HOURS');
  });
});
