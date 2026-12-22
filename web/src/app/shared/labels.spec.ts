import { TestBed } from '@angular/core/testing';
import { TaskLabel } from '../core/models';
import { LabelChips } from './label-chips';
import { LabelPicker } from './label-picker';

const LABELS: TaskLabel[] = [
  { id: 1, name: 'Bug', color: 'RED' }, { id: 2, name: 'Copy', color: 'BLUE' }, { id: 3, name: '<b>Mobile</b>', color: 'TEAL' },
];

describe('LabelChips', () => {
  async function render(labels: TaskLabel[], max?: number) {
    const fixture = TestBed.createComponent(LabelChips);
    fixture.componentRef.setInput('labels', labels);
    if (max !== undefined) {
      fixture.componentRef.setInput('max', max);
    }
    await fixture.whenStable();
    return fixture.nativeElement as HTMLElement;
  }

  it('names every label, as text', async () => {
    const chips = [...(await render(LABELS)).querySelectorAll('li')];
    expect(chips.map((c) => c.textContent?.trim())).toEqual(['Bug', 'Copy', '<b>Mobile</b>']);
    expect(chips[0].classList).toContain('label-red');
  });

  it('counts the ones over the limit and names them for a screen reader and in the title', async () => {
    const more = (await render(LABELS, 1)).querySelector('.label-more')!;
    expect(more.querySelector('[aria-hidden]')?.textContent).toBe('+2');
    expect(more.querySelector('.sr-only')?.textContent).toBe('and Copy, <b>Mobile</b>');
    expect(more.getAttribute('title')).toBe('Copy, <b>Mobile</b>');
    expect((await render(LABELS, 3)).querySelector('.label-more')).toBeNull();
  });

  it('draws nothing without labels', async () => {
    expect((await render([])).querySelector('ul')).toBeNull();
  });
});

describe('LabelPicker', () => {
  async function render() {
    const fixture = TestBed.createComponent(LabelPicker);
    fixture.componentRef.setInput('options', LABELS);
    fixture.componentRef.setInput('selected', [2]);
    fixture.componentRef.setInput('text', 'Labels: 1');
    fixture.componentRef.setInput('legend', 'Labels');
    const changes: number[][] = [];
    fixture.componentInstance.changed.subscribe((ids) => changes.push(ids));
    document.body.appendChild(fixture.nativeElement);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    return { changes, el, details: el.querySelector('details')! };
  }

  it('gives all ticked labels after each change', async () => {
    const { changes, el } = await render();
    const boxes = [...el.querySelectorAll('input')];
    expect(boxes.map((b) => b.checked)).toEqual([false, true, false]);
    boxes[0].click();
    boxes[1].click();
    expect(changes).toEqual([[2, 1], []]);
  });

  it('closes on Escape with the focus on its button, and leaves the Escape to nobody else', async () => {
    const { el, details } = await render();
    details.open = true;
    el.querySelector('input')!.focus();
    const escape = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true });
    el.querySelector('input')!.dispatchEvent(escape);
    expect(details.open).toBe(false);
    expect(document.activeElement).toBe(el.querySelector('summary'));
    expect(escape.defaultPrevented).toBe(true);

    // Closed already: this one is for the panel around it.
    const second = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true });
    el.querySelector('summary')!.dispatchEvent(second);
    expect(second.defaultPrevented).toBe(false);
  });

  it('closes on a click elsewhere, not on one inside', async () => {
    const { el, details } = await render();
    details.open = true;
    el.querySelector<HTMLElement>('fieldset')!.click();
    expect(details.open).toBe(true);
    document.body.click();
    expect(details.open).toBe(false);
  });
});
