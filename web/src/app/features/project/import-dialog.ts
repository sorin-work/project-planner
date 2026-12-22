import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy, Component, DestroyRef, ElementRef, Injector, afterNextRender, afterRenderEffect, computed, inject, input, output,
  signal, untracked, viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Subscription } from 'rxjs';
import { messageOf } from '../../core/errors';
import { ImportMistake, ImportResult, ImportedRow } from '../../core/models';
import { formatDate, formatRange } from '../../shared/dates';
import { PRIORITY_LABELS, TASK_STATUS_LABELS, formatHours } from '../../shared/format';
import { CsvReader, CsvRow, Delimiter } from './csv-reader';
import { ColumnMap, IMPORT_FIELDS, ImportField, guessColumns, looksLikeHeader } from './import-columns';
import { DateOrder, guessDateOrder, readDate } from './import-dates';
import { ReadRow, readRows, valuesOf } from './import-rows';
import { EstimateUnit, guessEstimateUnit } from './import-values';
import { ProjectStore } from './project.store';

type Step = 'source' | 'columns' | 'preview';

/** A row of the file next to what the API makes of it. */
interface PreviewRow {
  number: number;
  made: ImportedRow;
  mistakes: ImportMistake[];
}

/** The most rows the API takes at once, as TaskImportDtos.MAX_ROWS. */
const MAX_ROWS = 1000;
/** More than a thousand rows ever need, and little enough for a text field. */
const MAX_FILE_BYTES = 5 * 1024 * 1024;

/**
 * Imports tasks from CSV in three steps: the rows, which column is which, and what will be
 * made. The file never leaves the browser: it is read here into the text field, where a
 * mistake can be put right, and only typed rows are sent. Going back, closing the dialog or
 * a failed request loses neither the text nor the choices. They go once the import is done.
 */
@Component({
  selector: 'app-import-dialog',
  imports: [FormsModule],
  templateUrl: './import-dialog.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ImportDialog {
  private readonly store = inject(ProjectStore);
  private readonly injector = inject(Injector);

  readonly open = input(false);
  readonly closed = output<void>();
  /** The tasks are made, and the store has them. */
  readonly imported = output<ImportResult>();

  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');
  private readonly heading = viewChild.required<ElementRef<HTMLElement>>('heading');

  protected readonly step = signal<Step>('source');
  protected readonly text = signal('');
  protected readonly fileName = signal<string | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly busy = signal<'check' | 'import' | null>(null);

  /** The text as rows, read when the first step is left and not with every key. */
  protected readonly reader = signal(new CsvReader(''));
  protected readonly hasHeader = signal(true);
  protected readonly columns = signal<ColumnMap>({});
  /** What somebody picked, where the guess is not theirs. */
  protected readonly chosenOrder = signal<DateOrder | null>(null);
  protected readonly chosenUnit = signal<EstimateUnit | null>(null);
  protected readonly leaveUnknown = signal(false);
  protected readonly preview = signal<PreviewRow[]>([]);
  private readonly newPhases = signal<string[]>([]);
  protected readonly onlyWrong = signal(true);

  protected readonly dataRows = computed<CsvRow[]>(() => this.reader().rows.slice(this.hasHeader() ? 1 : 0));
  private readonly header = computed<string[]>(() => {
    const width = this.reader().rows.reduce((max, row) => Math.max(max, row.cells.length), 0);
    const first = this.hasHeader() ? (this.reader().rows[0]?.cells ?? []) : [];
    return Array.from({ length: width }, (_, i) => (first[i] ?? '').trim());
  });
  /** The columns as they are offered: the name, or a number for one without, and the first value to know it by. */
  protected readonly columnNames = computed(() =>
    this.header().map((name, i) => {
      const sample = valuesOf(this.dataRows(), i)[0]?.replace(/\s+/g, ' ');
      const short = sample && sample.length > 24 ? `${sample.slice(0, 23)}…` : sample;
      return (name || `Column ${i + 1}`) + (short ? ` (${short})` : '');
    }),
  );

  private readonly dates = computed(() => [...valuesOf(this.dataRows(), this.columns().start), ...valuesOf(this.dataRows(), this.columns().due)]);
  private readonly guessedOrder = computed(() => guessDateOrder(this.dates()));
  /** Null while somebody has to say it. */
  protected readonly dateOrder = computed<DateOrder | null>(() => {
    const guess = this.guessedOrder();
    return this.chosenOrder() ?? (guess === 'AMBIGUOUS' ? null : guess === 'ANY' ? 'DMY' : guess);
  });
  /** A date that is another day in the other order, to show the choice with. Null when there is no choice to make. */
  protected readonly dateSample = computed(() =>
    this.guessedOrder() === 'ANY'
      ? null
      : (this.dates().find((text) => readDate(text, 'DMY') && readDate(text, 'MDY') && readDate(text, 'DMY') !== readDate(text, 'MDY')) ??
        this.dates().find((text) => readDate(text, 'DMY') !== readDate(text, 'MDY')) ?? null),
  );
  protected readonly estimateUnit = computed<EstimateUnit>(() => {
    const column = this.columns().estimate;
    return this.chosenUnit() ?? (column === undefined ? 'HOURS' : guessEstimateUnit(this.header()[column] ?? '', valuesOf(this.dataRows(), column)));
  });

  protected readonly wrongRows = computed(() => this.preview().filter((row) => row.mistakes.length > 0).length);
  protected readonly shownRows = computed(() =>
    this.wrongRows() > 0 && this.onlyWrong() ? this.preview().filter((row) => row.mistakes.length > 0) : this.preview(),
  );
  protected readonly summary = computed(() => {
    const rows = this.preview();
    const wrong = this.wrongRows();
    if (wrong > 0) {
      return `${wrong} of ${this.rowCount(rows.length)} ${wrong === 1 ? 'has' : 'have'} a mistake. Nothing is imported until every row is right.`;
    }
    const subtasks = rows.filter((row) => row.made.parent).length;
    const phases = this.newPhases();
    return `${this.taskCount(rows.length)} will be made`
      + (subtasks ? `, ${subtasks} of them ${subtasks === 1 ? 'a subtask' : 'subtasks'}` : '')
      + (phases.length ? `, and ${phases.length === 1 ? 'a new phase' : `${phases.length} new phases`}: ${phases.slice(0, 10).join(', ')}${phases.length > 10 ? '…' : ''}.` : '.');
  });

  protected readonly fields = IMPORT_FIELDS;
  protected readonly maxRows = MAX_ROWS;
  protected readonly tab = '\t';
  protected readonly headings: Record<Step, string> = {
    source: 'Import tasks',
    columns: 'Import tasks: which column is which',
    preview: 'Import tasks: what will be made',
  };
  protected readonly statusLabels = TASK_STATUS_LABELS;
  protected readonly priorityLabels = PRIORITY_LABELS;
  protected readonly formatHours = formatHours;
  protected readonly formatRange = formatRange;

  /** Set when the guess was put right, and used again when the text is read again. */
  private chosenDelimiter: Delimiter | undefined;
  /** The rows as they were last sent, which is what an import sends again. */
  private checked: ReadRow[] = [];
  private checking: Subscription | null = null;
  private isShown = false;
  private destroyed = false;
  /** What had the focus when the dialog opened, to give it back. */
  private opener: HTMLElement | null = null;

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      // A check can go. An import goes on, and the store takes its tasks in.
      this.checking?.unsubscribe();
    });
    afterRenderEffect(() => {
      if (this.open()) {
        untracked(() => this.show());
      }
    });
  }

  private show(): void {
    if (this.isShown) {
      return;
    }
    this.opener = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const dialog = this.dialog().nativeElement;
    // showModal keeps the page behind out of reach and Tab inside. Where it is missing the dialog still opens.
    if (typeof dialog.showModal === 'function') {
      dialog.showModal();
    } else {
      dialog.setAttribute('open', '');
    }
    this.isShown = true;
    this.heading().nativeElement.focus();
  }

  close(): void {
    const dialog = this.dialog().nativeElement;
    if (typeof dialog.close === 'function' && dialog.open) {
      dialog.close();
    } else {
      dialog.removeAttribute('open');
    }
    this.onClosed();
  }

  /** Also called when the browser closes the dialog by itself, on Escape. */
  protected onClosed(): void {
    if (!this.isShown) {
      return;
    }
    this.isShown = false;
    this.closed.emit();
    this.opener?.focus();
    this.opener = null;
  }

  protected go(step: Step): void {
    this.checking?.unsubscribe();
    this.checking = null;
    if (this.busy() === 'check') {
      this.busy.set(null);
    }
    this.error.set(null);
    this.step.set(step);
    // The button that was pressed is gone. The heading says where one is now.
    afterNextRender(() => this.heading().nativeElement.focus(), { injector: this.injector });
  }

  // --- the rows ---------------------------------------------------------------------------

  protected async pick(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) {
      return;
    }
    this.error.set(null);
    if (file.size > MAX_FILE_BYTES) {
      this.error.set(`${file.name} is too large. A file can have up to 5 MB and ${MAX_ROWS} rows.`);
      return;
    }
    let bytes: Uint8Array;
    try {
      bytes = new Uint8Array(await file.arrayBuffer());
    } catch {
      this.error.set(`${file.name} could not be read.`);
      return;
    } finally {
      // So that the same file can be picked again after it was changed.
      input.value = '';
    }
    if (bytes[0] === 0x50 && bytes[1] === 0x4b) {
      this.error.set(`${file.name} is a workbook and not a CSV file. Save it as CSV, or copy its rows and paste them below.`);
      return;
    }
    this.text.set(CsvReader.decode(bytes));
    this.fileName.set(file.name);
    this.chosenDelimiter = undefined;
    this.toColumns();
  }

  protected toColumns(): void {
    const reader = new CsvReader(this.text(), this.chosenDelimiter);
    if (reader.unclosedQuote !== null) {
      this.error.set(`The quote that opens in row ${reader.unclosedQuote} is never closed, so everything after it would be one cell. Close it or take it away.`);
      return;
    }
    if (reader.rows.length === 0) {
      this.error.set('Pick a file or paste some rows first.');
      return;
    }
    const same = this.sameColumns(reader);
    this.reader.set(reader);
    if (!same) {
      // Other columns: what was chosen for the last ones means nothing here.
      this.guess(looksLikeHeader(reader.rows[0]));
    }
    const rows = this.dataRows().length;
    if (rows === 0) {
      this.error.set('There is only a row with the names of the columns, and no task.');
    } else if (rows > MAX_ROWS) {
      this.error.set(`There are ${rows} rows. Up to ${MAX_ROWS} can be imported at a time, so split them.`);
    } else {
      this.go('columns');
    }
  }

  /** Whether the text still has the columns that were chosen for, as after putting a cell right. */
  private sameColumns(reader: CsvReader): boolean {
    const before = this.reader();
    const names = (r: CsvReader) => JSON.stringify(this.hasHeader() ? r.rows[0]?.cells : r.rows[0]?.cells.length);
    return before.rows.length > 0 && before.delimiter === reader.delimiter && names(before) === names(reader);
  }

  // --- the columns ------------------------------------------------------------------------

  private guess(header: boolean): void {
    this.hasHeader.set(header);
    this.columns.set(guessColumns(this.header(), this.dataRows()));
    this.chosenOrder.set(null);
    this.chosenUnit.set(null);
  }

  protected setHeader(header: boolean): void {
    this.guess(header);
  }

  protected setDelimiter(delimiter: Delimiter): void {
    this.chosenDelimiter = delimiter;
    this.reader.set(new CsvReader(this.text(), delimiter));
    this.guess(looksLikeHeader(this.reader().rows[0]));
  }

  protected setColumn(field: ImportField, column: number | null): void {
    this.columns.update((map) => ({ ...map, [field]: column ?? undefined }));
  }

  protected dateHint(sample: string): string {
    const order = this.dateOrder();
    if (order === null) {
      return `${sample} can be ${formatDate(readDate(sample, 'DMY'))} or ${formatDate(readDate(sample, 'MDY'))}.`;
    }
    const date = readDate(sample, order);
    return date ? `${sample} is ${formatDate(date)}.` : `${sample} is not a date then.`;
  }

  // --- the check and the import -------------------------------------------------------------

  protected check(): void {
    const dateOrder = this.dateOrder();
    if (this.columns().title === undefined) {
      this.error.set('Say which column has the titles.');
      return;
    }
    if (dateOrder === null) {
      this.error.set('Say whether the day or the month comes first in the dates.');
      return;
    }
    const rows = this.dataRows();
    if (rows.length === 0 || rows.length > MAX_ROWS) {
      this.error.set(rows.length === 0 ? 'There is no task in these rows.' : `Up to ${MAX_ROWS} rows can be imported at a time.`);
      return;
    }
    this.error.set(null);
    this.checked = readRows(rows, { columns: this.columns(), dateOrder, estimateUnit: this.estimateUnit() });
    this.busy.set('check');
    this.checking = this.store.importRows(this.body(true)).subscribe({
      next: (result) => {
        this.fillPreview(result);
        this.busy.set(null);
        this.onlyWrong.set(true);
        this.go('preview');
      },
      error: (err: unknown) => {
        this.busy.set(null);
        this.error.set(messageOf(err));
      },
    });
  }

  protected run(): void {
    if (this.busy() !== null || this.wrongRows() > 0) {
      return;
    }
    this.error.set(null);
    this.busy.set('import');
    this.store.importRows(this.body(false)).subscribe({
      next: (result) => {
        this.busy.set(null);
        if (this.destroyed) {
          return;
        }
        if (!result.imported) {
          // Somebody left the team or a parent was deleted since the check.
          this.fillPreview(result);
          this.error.set('The project has changed since the check. Nothing was imported.');
          return;
        }
        this.close();
        this.reset();
        this.imported.emit(result);
      },
      error: (err: unknown) => {
        this.busy.set(null);
        const lost = err instanceof HttpErrorResponse && (err.status === 0 || err.status >= 502);
        this.error.set(messageOf(err) + (lost ? ' The tasks may have been imported all the same: reload the list before you try again.' : ''));
      },
    });
  }

  private body(dryRun: boolean) {
    return { rows: this.checked.map((row) => row.body), dryRun, leaveUnknownUnassigned: this.leaveUnknown() };
  }

  /** Puts what the API says of each row next to what could not be read of it here. */
  private fillPreview(result: ImportResult): void {
    this.newPhases.set(result.newPhases);
    this.preview.set(result.rows.map((made) => {
      const read = this.checked[made.row - 1];
      return { number: read.number, made, mistakes: [...read.mistakes, ...made.mistakes] };
    }));
  }

  private reset(): void {
    this.text.set('');
    this.fileName.set(null);
    this.chosenDelimiter = undefined;
    this.reader.set(new CsvReader(''));
    this.columns.set({});
    this.preview.set([]);
    this.checked = [];
    this.leaveUnknown.set(false);
    this.error.set(null);
    this.step.set('source');
  }

  protected rowCount(count: number): string {
    return `${count} ${count === 1 ? 'row' : 'rows'}`;
  }

  protected taskCount(count: number): string {
    return `${count} ${count === 1 ? 'task' : 'tasks'}`;
  }
}
