import { PortfolioMilestone, PortfolioProject } from '../../core/models';
import { addDays, diffDays, formatDate, formatRange, toDate, toIso } from '../../shared/dates';
import { HEALTH_LABELS } from '../../shared/format';
import {
  BAR_HEIGHT,
  DAY_WIDTH,
  GanttTick,
  HEADER_HEIGHT,
  MONTH_LABEL_WIDTH,
  ROW_HEIGHT,
  barSpan,
  dateRange,
  monthLabels,
  xOf,
} from '../gantt/gantt-layout';

export type PortfolioZoom = 'week' | 'month' | 'quarter';
export type PortfolioGroupBy = 'client' | 'lead';

export const PORTFOLIO_ZOOMS: PortfolioZoom[] = ['week', 'month', 'quarter'];

/** Week and month are as wide as on a project's timeline. A quarter is wide enough for its label. */
export const PORTFOLIO_DAY_WIDTH: Record<PortfolioZoom, number> = { week: DAY_WIDTH.week, month: DAY_WIDTH.month, quarter: 1.4 };

/**
 * How far from today the chart goes at most, in years each way. The API takes dates up to
 * the year 9999, and one typed wrong would make everybody's chart a million pixels wide.
 */
export const YEARS_DRAWN = 10;

/** Room to the right of a late bar for the words after it, "25 working days late" in 10 pixel type. */
const LATE_TEXT_WIDTH = 140;

export interface PortfolioGroup {
  key: string;
  label: string;
  projects: PortfolioProject[];
}

export interface PortfolioBar {
  x: number;
  y: number;
  width: number;
  height: number;
  /** How much of the width is filled: the share of the work that is done. */
  progressWidth: number;
  /** The part after the project's end date, striped. */
  late: { x: number; width: number } | null;
}

export interface PortfolioRow {
  kind: 'group' | 'project';
  key: string;
  y: number;
  label: string;
  project?: PortfolioProject;
  bar?: PortfolioBar;
  /** Said in the row instead of a bar, when there is none to draw. */
  note?: string;
  /** Right edge of the project's end date. */
  endX?: number;
  milestones: { x: number; y: number; milestone: PortfolioMilestone }[];
}

export interface PortfolioLayout {
  start: string;
  end: string;
  width: number;
  height: number;
  rows: PortfolioRow[];
  /** The upper line of the header, with a line down the chart at each: months, or quarters at that zoom. */
  months: GanttTick[];
  /** The Mondays, at week zoom only. Nothing is drawn per day at any zoom. */
  ticks: GanttTick[];
  todayX: number;
}

/**
 * The days a project's bar covers: from the first day anything is on to the last due date
 * of a task. While nothing is due yet it goes to the project's own end date. Null when a
 * start or an end is missing.
 */
export function barDates(project: PortfolioProject): { start: string; end: string } | null {
  const end = project.forecastEnd ?? project.plannedEnd;
  return project.start && end && end >= project.start ? { start: project.start, end } : null;
}

/** Why a project has no bar, in words for its row. */
export function missingDates(project: PortfolioProject, today: string): string {
  if (project.start && project.plannedEnd) {
    return `Starts ${formatDate(project.start, today)}, after its end date ${formatDate(project.plannedEnd, today)}`;
  }
  if (project.start) {
    return `From ${formatDate(project.start, today)}, without an end`;
  }
  return project.plannedEnd ? `Ends ${formatDate(project.plannedEnd, today)}, without a start` : 'No dates yet';
}

export function isLate(project: PortfolioProject): boolean {
  return !!project.plannedEnd && !!project.forecastEnd && project.forecastEnd > project.plannedEnd;
}

/** "3 working days late", or null for a plan that ends in time. */
export function lateText(project: PortfolioProject): string | null {
  if (!isLate(project)) {
    return null;
  }
  const days = project.endVarianceDays ?? 0;
  // A plan that ends on the Saturday after a Friday is late without a working day in between.
  return days > 0 ? `${days} working day${days === 1 ? '' : 's'} late` : 'Ends after its end date';
}

/** Everything the bar shows, in words: the name of its link for a screen reader. */
export function barLabel(project: PortfolioProject, today: string): string {
  const dates = barDates(project);
  const done = project.milestones.filter((m) => m.done).length;
  return [
    `${project.name}, ${project.clientName ?? 'internal'}`,
    HEALTH_LABELS[project.health].toLowerCase(),
    dates ? formatRange(dates.start, dates.end).replace(' – ', ' to ') : missingDates(project, today),
    project.plannedEnd ? `end date ${formatDate(project.plannedEnd, today)}` : 'no end date',
    lateText(project)?.toLowerCase(),
    `${Math.round(project.progressPct)}% done`,
    project.milestones.length ? `${done} of ${project.milestones.length} milestones done` : null,
  ].filter(Boolean).join(', ');
}

/** "Sign-off 15 May (done)". */
export function milestoneText(milestone: PortfolioMilestone, today: string): string {
  return `${milestone.title} ${formatDate(milestone.date, today)}${milestone.done ? ' (done)' : ''}`;
}

/**
 * The projects under their client or their lead, the groups by name and those without one
 * last. In a group they are in the order they start, and a project without a start is last.
 */
export function groupProjects(projects: PortfolioProject[], by: PortfolioGroupBy): PortfolioGroup[] {
  const groups = new Map<string, PortfolioGroup>();
  for (const project of projects) {
    const id = by === 'client' ? project.clientId : project.leadId;
    const key = String(id ?? 'none');
    const name = by === 'client' ? project.clientName : project.leadName;
    const group = groups.get(key) ?? { key, label: id === undefined ? (by === 'client' ? 'Internal' : 'No lead') : (name ?? `#${id}`), projects: [] };
    group.projects.push(project);
    groups.set(key, group);
  }
  for (const group of groups.values()) {
    group.projects.sort((a, b) => order(a.start, b.start) || a.name.localeCompare(b.name) || a.id - b.id);
  }
  return [...groups.values()].sort((a, b) => Number(a.key === 'none') - Number(b.key === 'none') || a.label.localeCompare(b.label));
}

function order(a: string | undefined, b: string | undefined): number {
  return a === b ? 0 : !a ? 1 : !b ? -1 : a < b ? -1 : 1;
}

/** The header at quarter zoom, "Q1 2026" where each quarter begins, with the rule of {@link monthLabels} for the first one. */
export function quarterLabels(start: string, end: string, dayWidth: number): GanttTick[] {
  const quarters: GanttTick[] = [];
  const first = toDate(start);
  let quarter = Math.floor(first.getUTCMonth() / 3);
  for (let date = start; date <= end; ) {
    quarters.push({ x: xOf(date, start, dayWidth), label: `Q${(quarter % 4) + 1} ${date.slice(0, 4)}`, major: true });
    quarter++;
    date = toIso(new Date(Date.UTC(first.getUTCFullYear(), quarter * 3, 1)));
  }
  if (quarters.length > 1 && quarters[1].x - quarters[0].x < MONTH_LABEL_WIDTH) {
    quarters.shift();
  }
  return quarters;
}

/** Where everything goes. The chart always has today in it, with room on both sides of the first and the last date. */
export function layoutPortfolio(groups: PortfolioGroup[], options: { zoom: PortfolioZoom; today: string }): PortfolioLayout {
  const { zoom, today } = options;
  const dayWidth = PORTFOLIO_DAY_WIDTH[zoom];
  const firstDrawn = addDays(today, -YEARS_DRAWN * 365);
  const lastDrawn = addDays(today, YEARS_DRAWN * 365);
  const drawn = (date: string) => date >= firstDrawn && date <= lastDrawn;
  const clamp = (date: string) => (date < firstDrawn ? firstDrawn : date > lastDrawn ? lastDrawn : date);

  const dates = groups
    .flatMap((g) => g.projects)
    .flatMap((p) => [p.start, p.plannedEnd, p.forecastEnd, ...p.milestones.map((m) => m.date)])
    .filter((d): d is string => !!d);
  const { start, end } = dateRange([], today, [today, ...dates.map(clamp)]);
  const days = diffDays(start, end) + 1;

  const rows: PortfolioRow[] = [];
  let y = HEADER_HEIGHT;
  for (const group of groups) {
    rows.push({ kind: 'group', key: `g${group.key}`, y, label: group.label, milestones: [] });
    y += ROW_HEIGHT;
    for (const project of group.projects) {
      const row: PortfolioRow = { kind: 'project', key: `p${project.id}`, y, label: project.name, project, milestones: [] };
      if (project.plannedEnd && drawn(project.plannedEnd)) {
        row.endX = xOf(project.plannedEnd, start, dayWidth) + dayWidth;
      }
      const span = barDates(project);
      if (!span) {
        row.note = missingDates(project, today);
      } else if (span.end < firstDrawn || span.start > lastDrawn) {
        row.note = `${formatRange(span.start, span.end)} is too far from today to draw`;
      } else {
        const { x, width } = barSpan(clamp(span.start), clamp(span.end), start, dayWidth);
        // From the day after the end date, or from the start when that was already too late.
        const lateX = Math.max(x, project.plannedEnd ? xOf(clamp(project.plannedEnd), start, dayWidth) + dayWidth : x);
        row.bar = {
          x,
          y: y + (ROW_HEIGHT - BAR_HEIGHT) / 2,
          width,
          height: BAR_HEIGHT,
          progressWidth: (width * Math.min(100, Math.max(0, project.progressPct))) / 100,
          late: isLate(project) && lateX < x + width ? { x: lateX, width: x + width - lateX } : null,
        };
        row.milestones = project.milestones
          .filter((m) => drawn(m.date))
          .map((milestone) => ({ milestone, x: xOf(milestone.date, start, dayWidth) + dayWidth / 2, y: y + ROW_HEIGHT / 2 }));
      }
      rows.push(row);
      y += ROW_HEIGHT;
    }
  }

  // At quarter zoom the two weeks after the last date are narrower than the words after a late bar.
  const lateEnds = rows.flatMap((r) => (r.bar && isLate(r.project!) ? [r.bar.x + r.bar.width + LATE_TEXT_WIDTH] : []));
  const ticks: GanttTick[] = [];
  if (zoom === 'week') {
    // The range starts on a Monday.
    for (let i = 0; i < days; i += 7) {
      ticks.push({ x: i * dayWidth, label: String(toDate(addDays(start, i)).getUTCDate()), major: true });
    }
  }
  return {
    start,
    end,
    width: Math.max(days * dayWidth, ...lateEnds),
    height: y,
    rows,
    months: zoom === 'quarter' ? quarterLabels(start, end, dayWidth) : monthLabels(start, days, dayWidth),
    ticks,
    todayX: xOf(today, start, dayWidth) + dayWidth / 2,
  };
}
