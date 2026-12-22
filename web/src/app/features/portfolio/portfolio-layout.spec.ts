import { PortfolioProject } from '../../core/models';
import { diffDays } from '../../shared/dates';
import { HEADER_HEIGHT, ROW_HEIGHT } from '../gantt/gantt-layout';
import {
  PORTFOLIO_DAY_WIDTH, PortfolioZoom, barDates, barLabel, groupProjects, lateText, layoutPortfolio, milestoneText, missingDates, quarterLabels,
} from './portfolio-layout';

const TODAY = '2026-03-11';

function project(id: number, extra: Partial<PortfolioProject> = {}): PortfolioProject {
  return { id, code: `P${id}`, name: `Project ${id}`, color: '#4f6bed', status: 'ACTIVE', progressPct: 0, health: 'ON_TRACK', milestones: [], ...extra };
}

const lay = (projects: PortfolioProject[], zoom: PortfolioZoom = 'month') => layoutPortfolio(groupProjects(projects, 'client'), { zoom, today: TODAY });
const rowOf = (layout: ReturnType<typeof lay>, id: number) => layout.rows.find((r) => r.project?.id === id)!;

describe('barDates', () => {
  it('goes from the first start to the last due date, and to the end date while nothing is due', () => {
    expect(barDates(project(1, { start: '2026-03-02', forecastEnd: '2026-03-20', plannedEnd: '2026-04-30' }))).toEqual({ start: '2026-03-02', end: '2026-03-20' });
    expect(barDates(project(1, { start: '2026-03-02', plannedEnd: '2026-04-30' }))).toEqual({ start: '2026-03-02', end: '2026-04-30' });
    expect(barDates(project(1, { start: '2026-03-02', forecastEnd: '2026-03-02' }))).toEqual({ start: '2026-03-02', end: '2026-03-02' });
  });

  it('is nothing without a start or an end, and the row says which is missing', () => {
    const cases: [Partial<PortfolioProject>, string][] = [
      [{}, 'No dates yet'],
      [{ start: '2026-03-02' }, 'From 2 Mar, without an end'],
      [{ plannedEnd: '2027-01-29' }, 'Ends 29 Jan 2027, without a start'],
      [{ start: '2026-05-04', plannedEnd: '2026-04-30' }, 'Starts 4 May, after its end date 30 Apr'],
    ];
    for (const [dates, text] of cases) {
      expect(barDates(project(1, dates))).toBeNull();
      expect(missingDates(project(1, dates), TODAY)).toBe(text);
    }
  });
});

describe('the words', () => {
  it('counts how late a plan ends, also when only a weekend is in between', () => {
    expect(lateText(project(1, { plannedEnd: '2026-03-13', forecastEnd: '2026-03-18', endVarianceDays: 3 }))).toBe('3 working days late');
    expect(lateText(project(1, { plannedEnd: '2026-03-13', forecastEnd: '2026-03-16', endVarianceDays: 1 }))).toBe('1 working day late');
    expect(lateText(project(1, { plannedEnd: '2026-03-13', forecastEnd: '2026-03-14', endVarianceDays: 0 }))).toBe('Ends after its end date');
    expect(lateText(project(1, { plannedEnd: '2026-03-13', forecastEnd: '2026-03-13', endVarianceDays: 0 }))).toBeNull();
    expect(lateText(project(1, { forecastEnd: '2026-03-13' }))).toBeNull();
  });

  it('puts all that a bar shows into its name', () => {
    const late = project(1, {
      name: 'Website', clientName: 'Acme', health: 'OFF_TRACK', start: '2026-03-02', plannedEnd: '2026-03-13', forecastEnd: '2026-03-18', endVarianceDays: 3,
      progressPct: 39.6, milestones: [{ taskId: 1, title: 'Sign-off', date: '2026-03-06', done: true }, { taskId: 2, title: 'Launch', date: '2026-03-18', done: false }],
    });
    expect(barLabel(late, TODAY)).toMatch(/^Website, Acme, off track, 2 Mar.* to 18 Mar.*, end date 13 Mar, 3 working days late, 40% done, 1 of 2 milestones done$/);
    expect(barLabel(project(2, { start: '2026-03-02', forecastEnd: '2026-03-18' }), TODAY)).toMatch(/^Project 2, internal, on track, .*, no end date, 0% done$/);
    expect(late.milestones.map((m) => milestoneText(m, TODAY))).toEqual(['Sign-off 6 Mar (done)', 'Launch 18 Mar']);
  });
});

describe('groupProjects', () => {
  const projects = [
    project(1, { clientId: 5, clientName: 'Zed', leadId: 2, leadName: 'Bo', start: '2026-05-01' }),
    project(2, { start: '2026-01-05' }),
    project(3, { clientId: 4, clientName: 'Acme', leadId: 2, leadName: 'Bo' }),
    project(4, { clientId: 5, clientName: 'Zed', leadId: 1, leadName: 'Ann', start: '2026-02-02' }),
    project(5, { clientId: 4, clientName: 'Acme', start: '2026-04-01' }),
  ];
  const shape = (by: 'client' | 'lead') => groupProjects(projects, by).map((g) => [g.label, g.projects.map((p) => p.id)]);

  it('sorts the groups by name with those without one last, and a project without a start last in its group', () => {
    expect(shape('client')).toEqual([['Acme', [5, 3]], ['Zed', [4, 1]], ['Internal', [2]]]);
    expect(shape('lead')).toEqual([['Ann', [4]], ['Bo', [1, 3]], ['No lead', [2, 5]]]);
  });

  it('keeps two clients of the same name apart', () => {
    const twins = [project(1, { clientId: 1, clientName: 'Acme' }), project(2, { clientId: 2, clientName: 'Acme' })];
    expect(groupProjects(twins, 'client')).toHaveLength(2);
  });
});

describe('layoutPortfolio', () => {
  it('draws a bar over its first and last day, filled as far as the work is done', () => {
    const layout = lay([project(1, { start: '2026-03-02', forecastEnd: '2026-03-11', progressPct: 50 })]);
    const row = rowOf(layout, 1);
    const width = PORTFOLIO_DAY_WIDTH.month;
    expect(layout.rows.map((r) => [r.kind, r.y])).toEqual([['group', HEADER_HEIGHT], ['project', HEADER_HEIGHT + ROW_HEIGHT]]);
    expect(row.bar!.x).toBe(diffDays(layout.start, '2026-03-02') * width);
    expect(row.bar!.width).toBe(10 * width);
    expect(row.bar!.progressWidth).toBe(5 * width);
    expect(row.bar!.late).toBeNull();
    expect(row.endX).toBeUndefined();
    expect(layout.height).toBe(HEADER_HEIGHT + 2 * ROW_HEIGHT);
  });

  it('marks the end date and what runs past it', () => {
    const layout = lay([project(1, { start: '2026-03-02', plannedEnd: '2026-03-13', forecastEnd: '2026-03-18', endVarianceDays: 3 })]);
    const row = rowOf(layout, 1);
    expect(row.endX).toBe((diffDays(layout.start, '2026-03-13') + 1) * PORTFOLIO_DAY_WIDTH.month);
    expect(row.bar!.late).toEqual({ x: row.endX, width: 5 * PORTFOLIO_DAY_WIDTH.month });
    expect(row.bar!.late!.x + row.bar!.late!.width).toBe(row.bar!.x + row.bar!.width);
  });

  it('leaves room for the words after a late bar at every zoom', () => {
    for (const zoom of ['week', 'month', 'quarter'] as const) {
      const layout = lay([project(1, { start: '2026-03-02', plannedEnd: '2026-03-13', forecastEnd: '2026-03-18', endVarianceDays: 3 })], zoom);
      const bar = rowOf(layout, 1).bar!;
      expect(layout.width - bar.x - bar.width).toBeGreaterThanOrEqual(140);
    }
  });

  it('stripes the whole bar when the plan starts after the end date', () => {
    const row = rowOf(lay([project(1, { start: '2026-05-04', plannedEnd: '2026-04-30', forecastEnd: '2026-05-29', endVarianceDays: 20 })]), 1);
    expect(row.bar!.late).toEqual({ x: row.bar!.x, width: row.bar!.width });
  });

  it('keeps a row for a project without dates, with its end date marked when it has that', () => {
    const layout = lay([project(1), project(2, { plannedEnd: '2026-06-30' })]);
    expect([rowOf(layout, 1).note, rowOf(layout, 1).bar, rowOf(layout, 1).endX]).toEqual(['No dates yet', undefined, undefined]);
    expect(rowOf(layout, 2).note).toBe('Ends 30 Jun, without a start');
    expect(rowOf(layout, 2).endX).toBeGreaterThan(layout.todayX);
  });

  it('has today in it whatever the projects are', () => {
    for (const start of ['2019-01-07', '2030-01-07']) {
      const layout = lay([project(1, { start, forecastEnd: start })]);
      expect(layout.start < TODAY && layout.end > TODAY).toBe(true);
      expect(layout.todayX).toBe((diffDays(layout.start, TODAY) + 0.5) * PORTFOLIO_DAY_WIDTH.month);
    }
  });

  it('puts the milestones in the middle of their day', () => {
    const layout = lay([project(1, { start: '2026-03-02', forecastEnd: '2026-03-20', milestones: [{ taskId: 9, title: 'Launch', date: '2026-03-20', done: false }] })]);
    expect(rowOf(layout, 1).milestones.map((m) => m.x)).toEqual([(diffDays(layout.start, '2026-03-20') + 0.5) * PORTFOLIO_DAY_WIDTH.month]);
  });

  it('draws nothing per day, however long the range is', () => {
    const years = [project(1, { start: '2020-01-06', forecastEnd: '2029-12-28' })];
    expect(lay(years, 'month').ticks).toEqual([]);
    expect(lay(years, 'month').months.length).toBeLessThan(12 * 11);
    expect(lay(years, 'quarter').months.length).toBeLessThan(4 * 11);
    expect(lay(years, 'week').ticks.length).toBeLessThan(53 * 11);
  });

  it('is not made endless by a date typed wrong, and says so in the row', () => {
    const layout = lay([
      project(1, { start: '2026-03-02', forecastEnd: '2026-03-20' }),
      project(2, { start: '9026-03-02', forecastEnd: '9026-03-20' }),
      project(3, { start: '2026-03-02', plannedEnd: '2026-04-30', forecastEnd: '9999-12-31', endVarianceDays: 9 }),
      project(4, { start: '0026-03-02', forecastEnd: '2026-03-20' }),
      project(5, { start: '2026-03-02', plannedEnd: '9998-12-31', forecastEnd: '9999-12-31', endVarianceDays: 9 }),
    ], 'week');
    expect(diffDays(layout.start, layout.end)).toBeLessThan(21 * 366);
    expect(rowOf(layout, 2).bar).toBeUndefined();
    expect(rowOf(layout, 2).note).toContain('too far from today to draw');
    for (const id of [3, 4, 5]) {
      const bar = rowOf(layout, id).bar!;
      expect(bar.x).toBeGreaterThanOrEqual(0);
      expect(bar.x + bar.width).toBeLessThanOrEqual(layout.width);
    }
    expect(rowOf(layout, 3).bar!.late).not.toBeNull();
    // Its end date is as far away as its end: the late part is not in the picture.
    expect(rowOf(layout, 5).bar!.late).toBeNull();
    expect(rowOf(layout, 5).endX).toBeUndefined();
  });
});

describe('quarterLabels', () => {
  it('has one where each quarter begins and leaves out a first one that would be printed over', () => {
    expect(quarterLabels('2025-11-03', '2026-08-01', 2).map((q) => [q.label, q.x])).toEqual([
      ['Q4 2025', 0], ['Q1 2026', 59 * 2], ['Q2 2026', 149 * 2], ['Q3 2026', 240 * 2],
    ]);
    expect(quarterLabels('2025-12-22', '2026-05-01', 2).map((q) => q.label)).toEqual(['Q1 2026', 'Q2 2026']);
  });
});
