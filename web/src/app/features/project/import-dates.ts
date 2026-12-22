import { parseIsoDate } from '../../shared/dates';

/** Which of the two numbers of 03/04/2026 is the day. Dates that begin with the year or name the month need no such order. */
export type DateOrder = 'DMY' | 'MDY';

/**
 * What a whole column says about its order. AMBIGUOUS means that both fit and give different
 * dates, so somebody has to say. ANY means that it makes no difference.
 */
export type DateOrderGuess = DateOrder | 'AMBIGUOUS' | 'ANY';

const MONTHS = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec'];
const LONG_MONTHS = ['january', 'february', 'march', 'april', 'may', 'june', 'july', 'august', 'september', 'october', 'november', 'december'];

/** " 5:00 PM", "T09:30:00.000Z": tasks have days, so the time after a date is dropped. */
const TIME = /(?:,?\s+|t)\d{1,2}:\d{2}(?::\d{2}(?:[.,]\d+)?)?\s*(?:[ap]\.?m\.?)?\s*(?:z|utc|gmt|[+-]\d{2}:?\d{2})?$/i;

const YEAR_FIRST = /^(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})$/;
const NUMBERS = /^(\d{1,2})[-/.]\s?(\d{1,2})[-/.]\s?(\d{4}|\d{2})$/;
const DAY_THEN_NAME = /^(\d{1,2})(?:st|nd|rd|th)?[-/. ]+([a-z]+)[-/., ]+(\d{4}|\d{2})$/i;
const NAME_THEN_DAY = /^([a-z]+)[-/. ]+(\d{1,2})(?:st|nd|rd|th)?[-/., ]+(\d{4}|\d{2})$/i;
const WEEKDAY = /^(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*\.?,?\s+/i;

/** A date as the API takes it, or null when the text is not a date in that order. */
export function readDate(text: string, order: DateOrder): string | null {
  const value = text.trim().replace(TIME, '').replace(WEEKDAY, '').trim();
  let match = YEAR_FIRST.exec(value);
  if (match) {
    return iso(match[1], Number(match[2]), Number(match[3]));
  }
  match = NUMBERS.exec(value);
  if (match) {
    const [first, second] = [Number(match[1]), Number(match[2])];
    return order === 'DMY' ? iso(match[3], second, first) : iso(match[3], first, second);
  }
  match = DAY_THEN_NAME.exec(value);
  if (match) {
    return iso(match[3], month(match[2]), Number(match[1]));
  }
  match = NAME_THEN_DAY.exec(value);
  return match ? iso(match[3], month(match[1]), Number(match[2])) : null;
}

/**
 * Finds the order that every date of a file fits. One 25/12 settles it for all of them. When
 * no order fits all, the one that fits more is taken, and what does not fit is a mistake
 * of its row.
 */
export function guessDateOrder(texts: string[]): DateOrderGuess {
  let dmy = 0;
  let mdy = 0;
  let differ = false;
  for (const text of texts) {
    const dayFirst = readDate(text, 'DMY');
    const monthFirst = readDate(text, 'MDY');
    dmy += dayFirst ? 1 : 0;
    mdy += monthFirst ? 1 : 0;
    differ ||= dayFirst !== monthFirst;
  }
  if (!differ) {
    return 'ANY';
  }
  return dmy === mdy ? 'AMBIGUOUS' : dmy > mdy ? 'DMY' : 'MDY';
}

/** 1 to 12, or 0 for a word that is no month. */
function month(name: string): number {
  const word = name.toLowerCase();
  // "Sept" is the one that some write with four letters.
  return Math.max(MONTHS.indexOf(word === 'sept' ? 'sep' : word), LONG_MONTHS.indexOf(word)) + 1;
}

function iso(year: string, m: number, d: number): string | null {
  const full = year.length === 2 ? `20${year}` : year;
  // A year like 0206 or 1026 is a typing mistake and no plan.
  if (Number(full) < 1900 || Number(full) > 2999) {
    return null;
  }
  return parseIsoDate(`${full}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`);
}
