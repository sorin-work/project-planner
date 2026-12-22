import { convertToParamMap } from '@angular/router';
import { PortfolioProject } from '../../core/models';
import { DEFAULT_VIEW, clientChoices, hiddenDone, leadChoices, matchesView, viewFromParams, viewToParams } from './portfolio-filter';

function project(id: number, extra: Partial<PortfolioProject> = {}): PortfolioProject {
  return { id, code: `P${id}`, name: `Project ${id}`, color: '#4f6bed', status: 'ACTIVE', progressPct: 0, health: 'ON_TRACK', milestones: [], ...extra };
}

const from = (params: Record<string, string>, leads = true) => viewFromParams(convertToParamMap(params), leads);

describe('the view in the address', () => {
  it('goes there and back, and what the page starts with is not in it', () => {
    const view = { status: 'ALL', client: 5, lead: 'none', group: 'lead', zoom: 'week' } as const;
    expect(viewToParams(view)).toEqual({ status: 'ALL', client: '5', lead: 'none', group: 'lead', zoom: 'week' });
    expect(from({ status: 'ALL', client: '5', lead: 'none', group: 'lead', zoom: 'week' })).toEqual(view);
    expect(from({})).toEqual(DEFAULT_VIEW);
    expect(Object.values(viewToParams(DEFAULT_VIEW)).every((v) => v === null)).toBe(true);
  });

  it('takes nonsense as if it was left out', () => {
    expect(from({ status: 'LOST', client: 'acme', lead: '-1', group: 'colour', zoom: 'day' })).toEqual(DEFAULT_VIEW);
  });

  it('has no lead in it for a client viewer', () => {
    expect(from({ lead: '4', group: 'lead', status: 'DONE' }, false)).toEqual({ ...DEFAULT_VIEW, status: 'DONE' });
  });
});

describe('what the view lets through', () => {
  const projects = [
    project(1, { clientId: 5, clientName: 'Zed', leadId: 2, leadName: 'Bo' }),
    project(2, { status: 'DONE', clientId: 5, clientName: 'Zed' }),
    project(3, { status: 'ON_HOLD', leadId: 1, leadName: 'Ann' }),
    project(4, { status: 'DONE', clientId: 6, clientName: 'Acme' }),
  ];
  const ids = (change: Partial<typeof DEFAULT_VIEW>) => projects.filter((p) => matchesView(p, { ...DEFAULT_VIEW, ...change })).map((p) => p.id);

  it('hides the finished projects at first and counts them', () => {
    expect(ids({})).toEqual([1, 3]);
    expect(hiddenDone(projects, DEFAULT_VIEW)).toBe(2);
    expect(hiddenDone(projects, { ...DEFAULT_VIEW, client: 5 })).toBe(1);
    expect(hiddenDone(projects, { ...DEFAULT_VIEW, status: 'ACTIVE' })).toBe(0);
  });

  it('filters by status, client and lead together', () => {
    expect(ids({ status: 'ALL' })).toEqual([1, 2, 3, 4]);
    expect(ids({ status: 'DONE' })).toEqual([2, 4]);
    expect(ids({ client: 'none' })).toEqual([3]);
    expect(ids({ status: 'ALL', client: 5, lead: 'none' })).toEqual([2]);
    expect(ids({ lead: 1 })).toEqual([3]);
  });

  it('offers the clients and leads there are, finished projects included', () => {
    expect(clientChoices(projects, null).map((c) => c.name)).toEqual(['Acme', 'Zed', 'Internal']);
    expect(leadChoices(projects, null).map((c) => c.name)).toEqual(['Ann', 'Bo', 'Nobody']);
    expect(clientChoices([projects[0]], null).map((c) => c.name)).toEqual(['Zed']);
  });

  it('keeps a choice for somebody in the address who leads nothing any more', () => {
    expect(leadChoices(projects, 77)).toContainEqual({ id: 77, name: '#77 (no projects)' });
    expect(clientChoices([projects[0]], 'none')).toContainEqual({ id: 'none', name: 'Internal' });
  });
});
