import { ChangeDetectionStrategy, Component, ElementRef, afterRenderEffect, computed, effect, inject, signal, viewChild } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { messageOf } from '../../core/errors';
import { Portfolio } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { ProjectApi } from '../../core/project.api';
import { formatDate, today } from '../../shared/dates';
import { PROJECT_STATUSES, PROJECT_STATUS_LABELS, formatPercent } from '../../shared/format';
import { HealthBadge } from '../../shared/health-badge';
import { HEADER_HEIGHT, ROW_HEIGHT } from '../gantt/gantt-layout';
import {
  PortfolioView,
  clientChoices,
  hiddenDone,
  isNarrowed,
  leadChoices,
  matchesView,
  viewFromParams,
  viewToParams,
} from './portfolio-filter';
import { PORTFOLIO_ZOOMS, barLabel, groupProjects, lateText, layoutPortfolio, milestoneText } from './portfolio-layout';

/** Half the width of a milestone's diamond. Smaller than on a project's timeline: a row here can have ten of them. */
const DIAMOND = 6;

/**
 * Every project of the organisation on one timeline, to look at and not to change: moving
 * a project moves every date in it, which is not for a slip of the mouse.
 */
@Component({
  selector: 'app-portfolio-page',
  imports: [FormsModule, RouterLink, HealthBadge],
  templateUrl: './portfolio.page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PortfolioPage {
  private readonly api = inject(ProjectApi);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  protected readonly org = inject(OrgContext);

  protected readonly data = signal<Portfolio | null>(null);
  protected readonly error = signal<string | null>(null);
  private readonly attempt = signal(0);

  /** The filters, the grouping and the zoom live in the address, so that a view can be kept and sent to somebody. */
  private readonly params = toSignal(this.route.queryParamMap, { initialValue: this.route.snapshot.queryParamMap });
  protected readonly view = computed(() => viewFromParams(this.params(), this.org.isTeam()));
  protected readonly narrowed = computed(() => isNarrowed(this.view()));

  private readonly projects = computed(() => this.data()?.projects ?? []);
  protected readonly clients = computed(() => clientChoices(this.projects(), this.view().client));
  protected readonly leads = computed(() => leadChoices(this.projects(), this.view().lead));
  protected readonly hidden = computed(() => hiddenDone(this.projects(), this.view()));
  private readonly groups = computed(() => {
    const view = this.view();
    return groupProjects(this.projects().filter((p) => matchesView(p, view)), view.group);
  });
  /** The projects in the order of the chart, for the table. */
  protected readonly ordered = computed(() => this.groups().flatMap((g) => g.projects));
  protected readonly shown = computed(() => this.ordered().length);
  protected readonly layout = computed(() =>
    layoutPortfolio(this.groups(), { zoom: this.view().zoom, today: this.data()?.today ?? today() }),
  );

  protected readonly zooms = PORTFOLIO_ZOOMS;
  protected readonly statuses = PROJECT_STATUSES;
  protected readonly statusLabels = PROJECT_STATUS_LABELS;
  protected readonly rowHeight = ROW_HEIGHT;
  protected readonly headerHeight = HEADER_HEIGHT;
  protected readonly barLabel = barLabel;
  protected readonly lateText = lateText;
  protected readonly milestoneText = milestoneText;
  protected readonly formatDate = formatDate;
  protected readonly formatPercent = formatPercent;

  private readonly scroller = viewChild<ElementRef<HTMLElement>>('scroller');
  private scrolledFor = '';

  constructor() {
    effect((onCleanup) => {
      const orgId = this.org.orgId();
      this.attempt();
      this.data.set(null);
      this.error.set(null);
      if (orgId === null) {
        return;
      }
      const asked = this.api.portfolio(orgId).subscribe({
        next: (portfolio) => this.data.set(portfolio),
        error: (err: unknown) => this.error.set(messageOf(err)),
      });
      // An answer for the organisation before must not land on this one.
      onCleanup(() => asked.unsubscribe());
    });
    // Around today to begin with, and again when the zoom or a filter moves the days to other places.
    afterRenderEffect(() => {
      const el = this.scroller()?.nativeElement;
      const layout = this.layout();
      const key = `${this.view().zoom}:${layout.start}`;
      if (!el || this.scrolledFor === key) {
        return;
      }
      this.scrolledFor = key;
      el.scrollLeft = Math.max(0, layout.todayX - el.clientWidth / 3);
    });
  }

  /** Changes part of the view. The address is replaced, so that Back leaves the page instead of undoing each choice. */
  setView(change: Partial<PortfolioView>): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: viewToParams({ ...this.view(), ...change }),
      queryParamsHandling: 'merge',
      replaceUrl: true,
    });
  }

  clearFilters(): void {
    this.setView({ status: 'OPEN', client: null, lead: null });
  }

  reload(): void {
    this.attempt.update((n) => n + 1);
  }

  /** A pole over the height of the row with a flag at its top. */
  protected endMark(x: number, y: number): string {
    return `M ${x} ${y + ROW_HEIGHT - 1} V ${y + 1} L ${x + 7} ${y + 4} L ${x} ${y + 7}`;
  }

  protected diamond(x: number, y: number): string {
    return `M ${x} ${y - DIAMOND} L ${x + DIAMOND} ${y} L ${x} ${y + DIAMOND} L ${x - DIAMOND} ${y} Z`;
  }
}
