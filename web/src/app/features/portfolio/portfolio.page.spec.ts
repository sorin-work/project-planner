import { Location } from '@angular/common';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { expectNoAxeViolations } from '../../../testing/axe';
import { FakeRoute } from '../../../testing/fake-api';
import { ME, PORTFOLIO } from '../../../testing/fixtures';
import { renderPage } from '../../../testing/render-page';

const answer = (body: unknown): FakeRoute => ({ path: /^\/orgs\/3\/portfolio$/, body });
const as = (role: 'MEMBER' | 'CLIENT'): FakeRoute => ({ path: /^\/me$/, body: { ...ME, organisations: [{ ...ME.organisations[0], role }] } });

async function open(url: string, overrides: FakeRoute[] = []) {
  const { harness } = await renderPage(url, true, [], overrides);
  const el = harness.fixture.nativeElement as HTMLElement;
  return {
    el,
    settle: () => harness.fixture.whenStable(),
    bars: () => [...el.querySelectorAll<SVGAElement>('.gantt-svg a.bar')],
    labels: () => [...el.querySelectorAll('.portfolio-label')].map((l) => l.firstElementChild!.textContent!.trim()),
    tableRows: () => [...el.querySelectorAll('.portfolio-table tbody tr')].map((r) => r.querySelector('th a')!.textContent!.trim()),
    select: (label: string) => [...el.querySelectorAll<HTMLLabelElement>('.filters label')].find((l) => l.textContent!.trim().startsWith(label))?.querySelector('select'),
    button: (text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent!.trim() === text),
  };
}

describe('PortfolioPage', () => {
  afterEach(() => localStorage.clear());

  it('has a row for every project that is not finished, one without dates included', async () => {
    const page = await open('/timeline');
    expect(page.labels()).toEqual(['Acme', 'Website', 'Internal', 'Operations', 'Next thing']);
    expect(page.tableRows()).toEqual(['Website', 'Operations', 'Next thing']);
    expect(page.el.querySelector('main [role="status"]')!.textContent!.trim()).toBe('3 projects, 1 finished not shown');
    const notes = [...page.el.querySelectorAll('.portfolio-note')].map((n) => n.textContent!.replace(/\s+/g, ' ').trim());
    expect(notes[0]).toMatch(/^From .*, without an end\. Plan it$/);
    expect(notes[1]).toBe('No dates yet. Plan it');
    expect(page.el.querySelectorAll('.portfolio-note a')[1].getAttribute('href')).toBe('/projects/8/list');
    expect(document.title).toBe('Portfolio timeline · project-planner');
    expect([...page.el.querySelectorAll('nav[aria-label="Main"] [aria-current="page"]')].map((a) => a.textContent!.trim())).toEqual(['Portfolio timeline']);
  });

  it('makes each bar a link to the timeline of its project, with everything it shows in its name', async () => {
    const page = await open('/timeline');
    expect(page.bars()).toHaveLength(1);
    const bar = page.bars()[0];
    expect(bar.getAttribute('href')).toBe('/projects/7/timeline');
    expect(bar.getAttribute('aria-label')).toContain('Website, Acme, at risk');
    expect(bar.getAttribute('aria-label')).toContain('2 working days late, 25% done, 1 of 2 milestones done');
    expect(bar.hasAttribute('tabindex')).toBe(false);
    // Late is a striped part and words, not only a colour.
    expect(bar.querySelector('.bar-late')!.getAttribute('fill')).toBe('url(#portfolio-late)');
    expect(bar.querySelector('.bar-label')!.textContent).toBe('2 working days late');
    expect(bar.querySelectorAll('.portfolio-milestone.done')).toHaveLength(1);
    expect(page.el.querySelectorAll('.end-mark')).toHaveLength(1);

    bar.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0 }));
    await page.settle();
    expect(TestBed.inject(Router).url).toBe('/projects/7/timeline');
  });

  it('says the same in the table', async () => {
    const page = await open('/timeline');
    const cells = [...page.el.querySelectorAll('.portfolio-table tbody tr')[0].children].map((c) => c.textContent!.replace(/\s+/g, ' ').trim());
    expect(cells.slice(1, 6)).toEqual(['Acme', 'Ann Lee', 'Active', 'At risk', '25%']);
    expect(cells[7]).toContain('2 working days late');
    expect(cells[9]).toMatch(/^Sign-off .* \(done\), Launch/);
    const undated = [...page.el.querySelectorAll('.portfolio-table tbody tr')[2].children].map((c) => c.textContent!.trim());
    expect(undated.slice(6)).toEqual(['Not set', 'Not set', 'Not set', 'None']);
  });

  it('keeps the filters, the grouping and the zoom in the address', async () => {
    const page = await open('/timeline?status=ALL&group=lead&zoom=quarter');
    expect(page.labels()).toEqual(['Ann Lee', 'Website', 'Bo Kim', 'Operations', 'No lead', 'Old site', 'Next thing']);
    expect(page.button('quarter')!.getAttribute('aria-pressed')).toBe('true');
    expect(page.select('Status')!.value).toBe('ALL');

    const router = TestBed.inject(Router);
    const navigate = vi.spyOn(router, 'navigate');
    const status = page.select('Status')!;
    status.value = 'DONE';
    status.dispatchEvent(new Event('change'));
    await page.settle();
    expect(page.tableRows()).toEqual(['Old site']);
    expect(navigate.mock.calls[0][1]).toMatchObject({ replaceUrl: true });
    expect(TestBed.inject(Location).path()).toBe('/timeline?status=DONE&group=lead&zoom=quarter');

    page.button('month')!.click();
    await page.settle();
    page.button('Clear filters')!.click();
    await page.settle();
    expect(router.url).toBe('/timeline?group=lead');
    expect(page.tableRows()).toEqual(['Website', 'Operations', 'Next thing']);
  });

  it('says when the filters leave nothing', async () => {
    const page = await open('/timeline?lead=99');
    expect(page.el.textContent).toContain('No project matches the filters');
    expect(page.select('Lead')!.selectedOptions[0].textContent!.trim()).toBe('#99 (no projects)');
    await expectNoAxeViolations(page.el);
    page.button('Clear the filters')!.click();
    await page.settle();
    expect(page.tableRows()).toHaveLength(3);
  });

  it('offers the finished projects when there are no others', async () => {
    const page = await open('/timeline', [answer({ ...PORTFOLIO, projects: PORTFOLIO.projects.filter((p) => p.status === 'DONE') })]);
    expect(page.el.textContent).toContain('Every project is finished');
    page.button('Show the finished ones')!.click();
    await page.settle();
    expect(page.tableRows()).toEqual(['Old site']);
  });

  it('greets an organisation without projects', async () => {
    const page = await open('/timeline', [answer({ today: PORTFOLIO.today, projects: [] })]);
    expect(page.el.querySelector('.empty h2')!.textContent).toBe('No projects yet');
    expect(page.el.querySelector('.empty a')!.getAttribute('href')).toBe('/projects');
    expect(page.el.querySelector('.gantt')).toBeNull();
    await expectNoAxeViolations(page.el);
  }, 20_000);

  it('shows a client viewer no lead, no lead filter and nothing to plan', async () => {
    const theirs = PORTFOLIO.projects.map((p) => ({ ...p, clientId: 5, clientName: 'Acme', leadId: undefined, leadName: undefined }));
    const page = await open('/timeline?lead=1&group=lead', [as('CLIENT'), answer({ ...PORTFOLIO, projects: theirs })]);
    expect(page.labels()[0]).toBe('Acme');
    expect(page.select('Group by')).toBeUndefined();
    expect(page.select('Lead')).toBeUndefined();
    expect(page.select('Client')).toBeUndefined();
    expect([...page.el.querySelectorAll('.portfolio-table thead th')].map((h) => h.textContent)).not.toContain('Lead');
    expect(page.el.querySelectorAll('.portfolio-note')).toHaveLength(2);
    expect(page.el.querySelector('.portfolio-note a')).toBeNull();
  });

  it('says why it could not be loaded, with a way to try again', async () => {
    const page = await open('/timeline', [{ path: /^\/orgs\/3\/portfolio$/, error: { status: 503, code: 'unavailable', message: 'The server is busy.' } }]);
    await new Promise((resolve) => setTimeout(resolve, 20));
    await page.settle();
    expect(page.el.querySelector('[role="alert"]')!.textContent).toContain('The server is busy.');
    // It fails again, and says so again.
    page.button('Try again')!.click();
    await new Promise((resolve) => setTimeout(resolve, 20));
    await page.settle();
    expect(page.el.querySelectorAll('[role="alert"]')).toHaveLength(1);
    expect(page.el.textContent).not.toContain('Loading…');
  });
});
