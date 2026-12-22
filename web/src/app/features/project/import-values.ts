import { Priority, TaskStatus } from '../../core/models';
import { parseDuration } from '../../shared/format';

const STATUS_WORDS: Record<TaskStatus, string[]> = {
  TODO: ['todo', 'open', 'new', 'backlog', 'notstarted', 'planned', 'pending', 'ready', 'selectedfordevelopment', 'next', 'later', 'upcoming'],
  IN_PROGRESS: ['inprogress', 'progress', 'doing', 'started', 'active', 'wip', 'workingonit', 'ongoing', 'indevelopment'],
  IN_REVIEW: ['inreview', 'review', 'codereview', 'waitingforreview', 'testing', 'intesting', 'qa', 'inqa', 'verify'],
  DONE: ['done', 'closed', 'complete', 'completed', 'resolved', 'finished'],
};

const PRIORITY_WORDS: Record<Priority, string[]> = {
  LOW: ['low', 'lowest', 'minor', 'trivial'],
  MEDIUM: ['medium', 'normal', 'moderate', 'med'],
  HIGH: ['high', 'major', 'important'],
  URGENT: ['urgent', 'highest', 'critical', 'blocker', 'immediate'],
};

const YES = ['yes', 'y', 'true', '1', 'x', 'milestone', '✓', '✔'];
const NO = ['no', 'n', 'false', '0', '-', '–'];

function wordIn<K extends string>(words: Record<K, string[]>, text: string): K | null {
  const word = text.toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
  return (Object.keys(words) as K[]).find((key) => words[key].includes(word)) ?? null;
}

/** The status that the word of another tool stands for, or null when it is not one of the usual ones. */
export function readStatus(text: string): TaskStatus | null {
  return wordIn(STATUS_WORDS, text);
}

export function readPriority(text: string): Priority | null {
  return wordIn(PRIORITY_WORDS, text);
}

export function readYesNo(text: string): boolean | null {
  const word = text.trim().toLowerCase();
  return YES.includes(word) ? true : NO.includes(word) ? false : null;
}

/** What the plain numbers of an estimate column count. Jira exports seconds. */
export type EstimateUnit = 'HOURS' | 'MINUTES' | 'SECONDS';

const PER_HOUR: Record<EstimateUnit, number> = { HOURS: 1, MINUTES: 60, SECONDS: 3600 };

/**
 * Hours out of "1,5", "1.5", "8h", "1h 30m" or "1.234,50", to two decimals. "THOUSANDS" for a
 * number like "1,500", which is one and a half in one country and fifteen hundred in the
 * next. Null for anything else, so that nothing is guessed.
 */
export function readEstimate(text: string, unit: EstimateUnit = 'HOURS'): number | 'THOUSANDS' | null {
  const value = text.trim().toLowerCase();
  const bare = value.replace(/\s*(?:h|hrs?|hours?)$/, '');
  const inHours = bare !== value;
  const number = decimal(bare.replace(/[\s'’\u00a0\u202f]/g, ''));
  if (number === 'THOUSANDS') {
    return number;
  }
  if (number !== null) {
    return round(number / (inHours ? 1 : PER_HOUR[unit]));
  }
  const minutes = parseDuration(value);
  return minutes === null ? null : round(minutes / 60);
}

function decimal(text: string): number | 'THOUSANDS' | null {
  if (/^\d+$/.test(text)) {
    return Number(text);
  }
  if (/^[1-9]\d{0,2}[.,]\d{3}$/.test(text)) {
    return 'THOUSANDS';
  }
  if (/^\d+[.,]\d+$/.test(text)) {
    return Number(text.replace(',', '.'));
  }
  // With both signs in it, the last one is the decimal one.
  if (/^\d{1,3}(?:\.\d{3})+,\d+$/.test(text)) {
    return Number(text.replaceAll('.', '').replace(',', '.'));
  }
  if (/^\d{1,3}(?:,\d{3})+\.\d+$/.test(text)) {
    return Number(text.replaceAll(',', ''));
  }
  return null;
}

const round = (hours: number) => Math.round(hours * 100) / 100;

/**
 * Hours, unless the column is Jira's "Original estimate" with numbers that only make sense as
 * seconds: whole minutes, all of them, and none under a minute.
 */
export function guessEstimateUnit(header: string, texts: string[]): EstimateUnit {
  const jira = /^(?:Σ\s*)?(?:original|remaining|time) estimate$/i.test(header.trim());
  return jira && texts.length > 0 && texts.every((text) => /^\d+$/.test(text) && Number(text) % 60 === 0) ? 'SECONDS' : 'HOURS';
}
