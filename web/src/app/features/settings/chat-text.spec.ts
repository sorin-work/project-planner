import { ChatChannel } from '../../core/models';
import { CHAT_EVENTS, DEFAULT_EVENTS, canHear, hearsText, newAddressResumes, stateText } from './chat-text';

const NOW = new Date('2026-12-01T12:00:00Z');
const CHANNEL: ChatChannel = { id: 1, kind: 'SLACK', name: '#site', addressEnd: 'x7Qa', events: ['TASK_DONE', 'MONEY_BUDGET'], active: true };

describe('chat text', () => {
  it('leaves the amounts out until somebody ticks them', () => {
    expect(DEFAULT_EVENTS).not.toContain('MONEY_BUDGET');
    expect(DEFAULT_EVENTS).toHaveLength(CHAT_EVENTS.length - 1);
  });

  it('keeps submitted weeks to channels for all projects', () => {
    expect(canHear('TIMESHEET_SUBMITTED', null)).toBe(true);
    expect(canHear('TIMESHEET_SUBMITTED', 7)).toBe(false);
    expect(canHear('TASK_DONE', 7)).toBe(true);
  });

  it('says what a channel hears about', () => {
    expect(hearsText(CHANNEL)).toBe('All projects: tasks done, money budget');
    expect(hearsText({ ...CHANNEL, projectId: 7, projectName: 'Website', events: ['SCHEDULE'] })).toBe('Website: schedule');
  });

  it('says whether it works, and what to do when it does not', () => {
    expect(stateText(CHANNEL, NOW)).toEqual({ text: 'On. Nothing sent yet.', bad: false });
    expect(stateText({ ...CHANNEL, lastSuccessAt: '2026-12-01T10:00:00Z' }, NOW).text).toBe('On. Last message 2 hours ago.');
    expect(stateText({ ...CHANNEL, active: false }, NOW)).toEqual({ text: 'Paused.', bad: false });
    // A failure that a later message made good is no longer sent by the API, only its time.
    expect(stateText({ ...CHANNEL, lastFailureAt: '2026-12-01T10:00:00Z' }, NOW).bad).toBe(false);
    const failed = stateText({ ...CHANNEL, lastFailureAt: '2026-12-01T10:00:00Z', lastFailure: 'SERVER_ERROR' }, NOW);
    expect(failed).toEqual({ text: 'The last message did not arrive (2 hours ago): the chat had an error. It is tried again a few times.', bad: true });
    const gone = stateText({ ...CHANNEL, active: false, lastFailureAt: '2026-12-01T10:00:00Z', lastFailure: 'REMOVED' }, NOW);
    expect(gone.text).toContain('Switched off');
    expect(gone.text).toContain('enter its address');
  });

  it('only resumes with a new address what was switched off for its address', () => {
    expect(newAddressResumes({ ...CHANNEL, active: false, lastFailure: 'REMOVED' })).toBe(true);
    expect(newAddressResumes({ ...CHANNEL, active: false })).toBe(false);
    expect(newAddressResumes({ ...CHANNEL, active: false, lastFailure: 'SERVER_ERROR' })).toBe(false);
    expect(newAddressResumes({ ...CHANNEL, lastFailure: 'REFUSED' })).toBe(false);
  });
});
