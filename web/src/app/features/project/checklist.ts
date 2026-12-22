/** The API's limits, checked here first so that what was typed or pasted is not lost to a refusal. */
export const MAX_ITEMS = 100;
export const MAX_TEXT = 500;

/** What stands before the text of a list in a mail or a document: a bullet, a number, then perhaps a box to tick. */
const MARKER = /^(?:(?:[-*+•◦▪‣–☐☑✓]|\d{1,3}[.)])(?:\s+|$))?(?:\[[ xX]?\](?:\s+|$))?/;

/** The items in a pasted text: one for each line that says something, without its bullet, number or box. */
export function linesOf(pasted: string): string[] {
  return pasted
    .split(/[\r\n\u2028\u2029]+/)
    .map((line) => line.trim().replace(MARKER, '').trim())
    .filter((line) => line !== '');
}

/** Why {@code texts} cannot be added to a list of {@code count} items, or null when they can. */
export function refusal(texts: string[], count: number): string | null {
  const room = Math.max(0, MAX_ITEMS - count);
  if (texts.length > room) {
    const left = room === 0 ? 'this one is full' : `there is room for ${room} more`;
    return `A checklist can have ${MAX_ITEMS} items and ${left}. Nothing was added.`;
  }
  const long = texts.find((text) => text.length > MAX_TEXT);
  return long ? `"${long.slice(0, 40)}…" is longer than ${MAX_TEXT} characters. Nothing was added.` : null;
}

/** The list with the item {@code id} at {@code place}, counted from 0 among the others. */
export function moved<T extends { id: number }>(items: T[], id: number, place: number): T[] {
  const item = items.find((i) => i.id === id);
  if (!item) {
    return items;
  }
  const rest = items.filter((i) => i.id !== id);
  return [...rest.slice(0, place), item, ...rest.slice(place)];
}

/** "2/5 done, 3 open" for the heading. Nothing for an empty list. */
export function progressText(done: number, total: number): string {
  if (total === 0) {
    return '';
  }
  return done === total ? `${done}/${total} done` : `${done}/${total} done, ${total - done} open`;
}
