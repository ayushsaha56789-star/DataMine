import {
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  inject,
  input,
  OnInit,
  output,
  signal,
} from '@angular/core';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { catchError, debounceTime, of, switchMap } from 'rxjs';
import { MigrationsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { SCHEDULE_KIND_META } from '../../core/db-meta';
import {
  browserZone,
  fieldErrors,
  knownZone,
  problemMessage,
  timeUntil,
  timeZones,
  zonedTime,
} from '../../core/format';
import {
  LAST_DAY,
  Schedule,
  SCHEDULE_HOURS,
  ScheduleKind,
  SchedulePreview,
  ScheduleRequest,
  WEEK_DAYS,
  WeekDay,
} from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { Drawer } from '../../shared/overlays';
import { Icon } from '../../shared/ui';

interface Draft {
  enabled: boolean;
  kind: ScheduleKind;
  everyHours: number;
  minute: number;
  time: string;
  days: WeekDay[];
  dayOfMonth: number;
  cron: string;
  timeZone: string;
}

const KINDS: ScheduleKind[] = ['HOURLY', 'DAILY', 'WEEKDAYS', 'WEEKLY', 'MONTHLY', 'CRON'];
const DAY_NAMES: Record<WeekDay, string> = {
  MON: 'Mon',
  TUE: 'Tue',
  WED: 'Wed',
  THU: 'Thu',
  FRI: 'Fri',
  SAT: 'Sat',
  SUN: 'Sun',
};
const CRON_EXAMPLES = [
  { rule: '30 2 * * 1-5', text: '02:30, Monday to Friday' },
  { rule: '0 */6 * * *', text: 'every 6 hours' },
  { rule: '15 7,19 * * *', text: '07:15 and 19:15' },
  { rule: '0 3 1,15 * *', text: '03:00 on the 1st and 15th' },
];

/**
 * Adds or changes a migration's schedule in a drawer: a preset (hourly, daily, weekdays, weekly, monthly) or a cron
 * rule, in a time zone, with the next times shown as you type (checked by the server, which also runs it).
 */
@Component({
  selector: 'dm-schedule-editor',
  imports: [FormsModule, Drawer, Icon],
  templateUrl: './schedule-editor.html',
  styleUrl: './schedule-editor.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ScheduleEditor implements OnInit {
  readonly migrationId = input.required<number>();
  readonly migrationName = input.required<string>();
  readonly schedule = input<Schedule | null>(null);
  readonly closed = output<void>();
  /** The saved schedule, or null when it was removed. */
  readonly saved = output<Schedule | null>();

  private readonly api = inject(MigrationsApi);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly kinds = KINDS;
  protected readonly kindMeta = SCHEDULE_KIND_META;
  protected readonly hours = SCHEDULE_HOURS;
  protected readonly weekDays = WEEK_DAYS;
  protected readonly dayNames = DAY_NAMES;
  protected readonly monthDays = Array.from({ length: 28 }, (_, i) => i + 1);
  protected readonly lastDay = LAST_DAY;
  protected readonly examples = CRON_EXAMPLES;
  protected readonly zones = timeZones();
  protected readonly myZone = browserZone();
  protected readonly me = computed(() => this.auth.user()?.username ?? 'you');

  protected readonly d = signal<Draft>({
    enabled: true,
    kind: 'DAILY',
    everyHours: 1,
    minute: 0,
    time: '02:00',
    days: ['MON'],
    dayOfMonth: 1,
    cron: '',
    timeZone: browserZone(),
  });
  protected readonly preview = signal<SchedulePreview | null>(null);
  protected readonly previewing = signal(false);
  protected readonly errors = signal<Record<string, string>>({});
  protected readonly formError = signal<string | null>(null);
  protected readonly saving = signal(false);
  protected readonly removing = signal(false);

  /** What would be saved, as the API takes it. */
  protected readonly request = computed<ScheduleRequest>(() => {
    const d = this.d();
    const base: ScheduleRequest = { enabled: d.enabled, kind: d.kind, timeZone: d.timeZone.trim() || 'UTC' };
    switch (d.kind) {
      case 'HOURLY':
        return { ...base, everyHours: d.everyHours, minute: d.minute };
      case 'DAILY':
      case 'WEEKDAYS':
        return { ...base, time: d.time };
      case 'WEEKLY':
        return { ...base, time: d.time, days: d.days };
      case 'MONTHLY':
        return { ...base, time: d.time, dayOfMonth: d.dayOfMonth };
      default:
        return { ...base, cron: d.cron };
    }
  });
  /** Saving makes the current user the owner: worth saying when someone else owns it now. */
  protected readonly ownerChanges = computed(() => {
    const s = this.schedule();
    return !!s && s.owner !== this.me();
  });
  protected readonly otherZone = computed(() => {
    const zone = this.preview()?.timeZone ?? this.d().timeZone;
    return zone !== this.myZone;
  });
  protected readonly canSave = computed(() => {
    const d = this.d();
    if (this.saving() || this.removing()) return false;
    if (d.kind === 'CRON' && !d.cron.trim()) return false;
    if (d.kind === 'WEEKLY' && !d.days.length) return false;
    return Object.keys(this.errors()).length === 0;
  });

  constructor() {
    toObservable(this.request)
      .pipe(
        debounceTime(250),
        switchMap((req) => {
          // Nothing to check yet: an empty custom rule or no day picked is not an error worth shouting about.
          if ((req.kind === 'CRON' && !req.cron?.trim()) || (req.kind === 'WEEKLY' && !req.days?.length)) {
            this.errors.set({});
            this.preview.set(null);
            return of(null);
          }
          if (!knownZone(req.timeZone ?? 'UTC')) {
            this.errors.set({ timeZone: `Unknown time zone ${req.timeZone}: pick one from the list` });
            this.preview.set(null);
            return of(null);
          }
          this.previewing.set(true);
          return this.api.previewSchedule(req, { context: silent() }).pipe(
            catchError((e: unknown) => {
              const fe = fieldErrors(e);
              this.errors.set(Object.keys(fe).length ? fe : { form: problemMessage(e) });
              this.preview.set(null);
              return of(null);
            }),
          );
        }),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe((p) => {
        this.previewing.set(false);
        if (p) {
          this.errors.set({});
          this.preview.set(p);
        }
      });
  }

  ngOnInit(): void {
    const s = this.schedule();
    if (!s) return;
    this.d.set({
      enabled: s.pausedReason ? true : s.enabled,
      kind: s.kind,
      everyHours: s.everyHours ?? 1,
      minute: s.minute ?? 0,
      time: s.time ?? '02:00',
      days: s.days.length ? [...s.days] : ['MON'],
      dayOfMonth: s.dayOfMonth ?? 1,
      cron: s.cron ?? '',
      timeZone: s.timeZone,
    });
  }

  protected patch(change: Partial<Draft>): void {
    this.d.update((d) => ({ ...d, ...change }));
  }

  protected toggleDay(day: WeekDay): void {
    const days = this.d().days;
    const next = days.includes(day) ? days.filter((x) => x !== day) : [...days, day];
    this.patch({ days: WEEK_DAYS.filter((x) => next.includes(x)) });
  }

  protected err(field: string): string | null {
    return this.errors()[field] ?? null;
  }

  protected when(iso: string): string {
    return zonedTime(iso, this.preview()?.timeZone ?? null);
  }

  protected mine(iso: string): string {
    return zonedTime(iso, null);
  }

  protected until(iso: string): string {
    return timeUntil(iso);
  }

  save(): void {
    if (!this.canSave()) return;
    this.saving.set(true);
    this.formError.set(null);
    this.api.saveSchedule(this.migrationId(), this.request()).subscribe({
      next: (s) => {
        this.saving.set(false);
        this.toast.success(
          s.enabled ? 'Schedule saved' : 'Schedule saved, switched off',
          s.enabled && s.nextRunAt ? `Next run ${zonedTime(s.nextRunAt, s.timeZone)} (${s.timeZone})` : s.description,
        );
        this.saved.emit(s);
      },
      error: (e: unknown) => {
        this.saving.set(false);
        const fe = fieldErrors(e);
        if (Object.keys(fe).length) this.errors.set(fe);
        else this.formError.set(problemMessage(e));
      },
    });
  }

  async remove(): Promise<void> {
    const ok = await this.confirm.ask({
      title: 'Remove the schedule?',
      message: `${this.migrationName()} no longer starts by itself. Its run history stays.`,
      confirmText: 'Remove',
      icon: 'event_busy',
      danger: true,
    });
    if (!ok) return;
    this.removing.set(true);
    this.api.deleteSchedule(this.migrationId()).subscribe({
      next: () => {
        this.removing.set(false);
        this.toast.success('Schedule removed', this.migrationName());
        this.saved.emit(null);
      },
      error: (e: unknown) => {
        this.removing.set(false);
        if (e instanceof HttpErrorResponse && e.status === 404) this.saved.emit(null);
        else this.formError.set(problemMessage(e));
      },
    });
  }
}
