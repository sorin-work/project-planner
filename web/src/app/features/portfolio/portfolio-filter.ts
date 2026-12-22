import { PortfolioProject, ProjectStatus } from '../../core/models';
import { PROJECT_STATUSES } from '../../shared/format';
import { PORTFOLIO_ZOOMS, PortfolioGroupBy, PortfolioZoom } from './portfolio-layout';

/** What the portfolio timeline shows and how: all of it is in the address. */
export interface PortfolioView {
  /** 'OPEN' is every status but done, which is what the page starts with. */
  status: ProjectStatus | 'OPEN' | 'ALL';
  /** A client's id, 'none' for internal projects, or null for any. */
  client: number | 'none' | null;
  /** A user id, 'none' for projects that nobody leads, or null for any. */
  lead: number | 'none' | null;
  group: PortfolioGroupBy;
  zoom: PortfolioZoom;
}

export const DEFAULT_VIEW: PortfolioView = { status: 'OPEN', client: null, lead: null, group: 'client', zoom: 'month' };

/** A choice of a client or a lead filter. */
export interface Choice {
  id: number | 'none';
  name: string;
}

/**
 * The view as it stands in the address. Anything that makes no sense there is as if it
 * was left out. Without {@code leads}, for a client viewer, who is not told who leads
 * what, neither the filter nor the grouping by lead counts.
 */
export function viewFromParams(params: { get(name: string): string | null }, leads: boolean): PortfolioView {
  const status = params.get('status');
  const zoom = params.get('zoom') as PortfolioZoom | null;
  return {
    status: status === 'ALL' || PROJECT_STATUSES.includes(status as ProjectStatus) ? (status as ProjectStatus | 'ALL') : 'OPEN',
    client: idFrom(params.get('client')),
    lead: leads ? idFrom(params.get('lead')) : null,
    group: leads && params.get('group') === 'lead' ? 'lead' : 'client',
    zoom: zoom !== null && PORTFOLIO_ZOOMS.includes(zoom) ? zoom : 'month',
  };
}

function idFrom(value: string | null): number | 'none' | null {
  return value === 'none' ? 'none' : value !== null && /^\d+$/.test(value) ? Number(value) : null;
}

/** The query parameters for a view. Null takes a parameter out of the address, so what the page starts with is not in it. */
export function viewToParams(view: PortfolioView): Record<string, string | null> {
  return {
    status: view.status === 'OPEN' ? null : view.status,
    client: view.client === null ? null : String(view.client),
    lead: view.lead === null ? null : String(view.lead),
    group: view.group === 'client' ? null : view.group,
    zoom: view.zoom === 'month' ? null : view.zoom,
  };
}

/** Whether a filter narrows the projects. Hiding the finished ones, as at the start, is not counted. */
export function isNarrowed(view: PortfolioView): boolean {
  return view.status !== 'OPEN' || view.client !== null || view.lead !== null;
}

export function matchesView(project: PortfolioProject, view: PortfolioView): boolean {
  return (view.status === 'ALL' || (view.status === 'OPEN' ? project.status !== 'DONE' : project.status === view.status)) &&
    (view.client === null || (project.clientId ?? 'none') === view.client) &&
    (view.lead === null || (project.leadId ?? 'none') === view.lead);
}

/** The finished projects that would be on the page if they were not hidden at the start. */
export function hiddenDone(projects: PortfolioProject[], view: PortfolioView): number {
  return view.status === 'OPEN' ? projects.filter((p) => p.status === 'DONE' && matchesView(p, { ...view, status: 'ALL' })).length : 0;
}

/** The clients there are projects for, by name, and "Internal" last when there are such. */
export function clientChoices(projects: PortfolioProject[], picked: PortfolioView['client']): Choice[] {
  return choices(projects.map((p) => ({ id: p.clientId, name: p.clientName })), 'Internal', picked);
}

/** Everybody who leads a project, by name, and "Nobody" last when there are projects without a lead. */
export function leadChoices(projects: PortfolioProject[], picked: PortfolioView['lead']): Choice[] {
  return choices(projects.map((p) => ({ id: p.leadId, name: p.leadName })), 'Nobody', picked);
}

function choices(found: { id?: number; name?: string }[], none: string, picked: number | 'none' | null): Choice[] {
  const names = new Map<number, string>();
  for (const { id, name } of found) {
    if (id !== undefined) {
      names.set(id, name ?? `#${id}`);
    }
  }
  // An old link can name somebody who leads nothing any more. The select says so instead of standing empty.
  if (typeof picked === 'number' && !names.has(picked)) {
    names.set(picked, `#${picked} (no projects)`);
  }
  const list: Choice[] = [...names].map(([id, name]) => ({ id, name })).sort((a, b) => a.name.localeCompare(b.name));
  return picked === 'none' || found.some((f) => f.id === undefined) ? [...list, { id: 'none', name: none }] : list;
}
