import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MigrationsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { SCHEDULE_RESULT_META } from '../../core/db-meta';
import { problemMessage, timeUntil, zonedTime } from '../../core/format';
import { Schedule, ScheduleItem } from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { AgoPipe } from '../../shared/directives';
import { PageArt } from '../../shared/page-art';
import { Stat } from '../../shared/stat';
import { DbBadge, EmptyState, Icon, StatusChip } from '../../shared/ui';
import { ScheduleEditor } from '../migrations/schedule-editor';

type Filter = 'all' | 'on' | 'off';
const DAY_MS = 24 * 3600 * 1000;

interface Upcoming {
  item: ScheduleItem;
  at: string;
  /** Position on the next-24-hours strip, 0 to 100. */
  left: number;
  lane: number;
}

/** Every schedule at a glance: what runs when in the next day, what was skipped or did not start, and who owns it. */
@Component({
  selector: 'dm-schedules',
  imports: [PageArt, RouterLink, Icon, DbBadge, EmptyState, StatusChip, Stat, AgoPipe, ScheduleEditor],
  templateUrl: './schedules.html',
  styleUrl: './schedules.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SchedulesPage {
  private readonly api = inject(MigrationsApi);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  protected readonly resultMeta = SCHEDULE_RESULT_META;
  protected readonly items = signal<ScheduleItem[] | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly filter = signal<Filter>('all');
  protected readonly search = signal('');
  protected readonly editing = signal<ScheduleItem | null>(null);
  protected readonly busy = signal<number | null>(null);
  protected readonly now = signal(Date.now());

  protected readonly canSchedule = computed(() => this.auth.can('MIGRATION_RUN') && this.auth.can('CONNECTION_USE'));

  protected readonly visible = computed(() => {
    const f = this.filter();
    const q = this.search().trim().toLowerCase();
    return (this.items() ?? []).filter(
      (i) =>
        (f === 'all' || (f === 'on' ? i.schedule.enabled : !i.schedule.enabled)) &&
        (!q ||
          i.migrationName.toLowerCase().includes(q) ||
          i.schedule.description.toLowerCase().includes(q) ||
          i.schedule.owner.toLowerCase().includes(q)),
    );
  });
  protected readonly counts = computed(() => {
    const all = this.items() ?? [];
    const on = all.filter((i) => i.schedule.enabled);
    return {
      on: on.length,
      off: all.length - on.length,
      paused: all.filter((i) => !!i.schedule.pausedReason).length,
      trouble: on.filter((i) => i.schedule.lastResult === 'NOT_STARTED').length,
    };
  });
  /** The runs of the next 24 hours, placed on a strip; close ones go to another lane. */
  protected readonly upcoming = computed<Upcoming[]>(() => {
    const start = this.now();
    const end = start + DAY_MS;
    const runs: Upcoming[] = [];
    for (const item of this.items() ?? []) {
      if (!item.schedule.enabled) continue;
      const times = item.schedule.nextRuns.length
        ? item.schedule.nextRuns
        : item.schedule.nextRunAt
          ? [item.schedule.nextRunAt]
          : [];
      for (const at of times) {
        const t = new Date(at).getTime();
        if (t < start - 60000 || t > end) continue;
        runs.push({ item, at, left: Math.max(0, Math.min(100, ((t - start) / DAY_MS) * 100)), lane: 0 });
      }
    }
    runs.sort((a, b) => a.left - b.left);
    const lanes: number[] = [];
    for (const r of runs) {
      let lane = lanes.findIndex((last) => r.left - last > 2.2);
      if (lane === -1) lane = lanes.length < 3 ? lanes.length : 2;
      lanes[lane] = r.left;
      r.lane = lane;
    }
    return runs;
  });
  protected readonly nextOne = computed(() => this.upcoming()[0] ?? null);
  /** Hour marks of the strip, every 3 hours from now. */
  protected readonly ticks = computed(() => {
    const start = this.now();
    const first = new Date(start);
    first.setMinutes(0, 0, 0);
    const marks: { left: number; label: string }[] = [];
    // The last hours have no label: it would not fit before the end of the strip.
    for (let t = first.getTime() + 3600000; t < start + DAY_MS * 0.95; t += 3600000) {
      const d = new Date(t);
      if (d.getHours() % 3) continue;
      marks.push({
        left: ((t - start) / DAY_MS) * 100,
        label: d.toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }),
      });
    }
    return marks;
  });

  constructor() {
    this.load();
    const timer = setInterval(() => {
      this.now.set(Date.now());
      if (!document.hidden) this.load(true);
    }, 30000);
    inject(DestroyRef).onDestroy(() => clearInterval(timer));
  }

  load(quiet = false): void {
    this.api.schedules(quiet ? { context: silent() } : {}).subscribe({
      next: (items) => {
        this.error.set(null);
        this.items.set(items);
        this.now.set(Date.now());
      },
      error: (e) => {
        if (!quiet) this.error.set(problemMessage(e, 'Could not load the schedules'));
      },
    });
  }

  protected zoned(iso: string | null, zone: string): string {
    return zonedTime(iso, zone);
  }

  protected local(iso: string): string {
    return zonedTime(iso, null);
  }

  protected until(iso: string | null): string {
    this.now();
    return timeUntil(iso);
  }

  protected saved(item: ScheduleItem, s: Schedule | null): void {
    this.editing.set(null);
    this.items.update((all) =>
      s === null
        ? (all ?? []).filter((i) => i.migrationId !== item.migrationId)
        : (all ?? []).map((i) => (i.migrationId === item.migrationId ? { ...i, schedule: s } : i)),
    );
    this.load(true);
  }

  async toggle(item: ScheduleItem, input: HTMLInputElement): Promise<void> {
    const s = item.schedule;
    input.checked = s.enabled;
    const me = this.auth.user()?.username;
    if (s.owner !== me) {
      const ok = await this.confirm.ask({
        title: s.enabled ? 'Switch the schedule off?' : 'Switch the schedule on?',
        message: `You become the owner of “${item.migrationName}”'s schedule: its runs start as ${me} instead of ${s.owner}.`,
        confirmText: s.enabled ? 'Switch off' : 'Switch on',
        icon: 'event_repeat',
      });
      if (!ok) return;
    }
    this.busy.set(item.migrationId);
    this.api
      .saveSchedule(item.migrationId, {
        enabled: !s.enabled,
        kind: s.kind,
        everyHours: s.everyHours,
        minute: s.minute,
        time: s.time,
        days: s.days,
        dayOfMonth: s.dayOfMonth,
        cron: s.cron,
        timeZone: s.timeZone,
      })
      .subscribe({
        next: (saved) => {
          this.busy.set(null);
          this.toast.success(saved.enabled ? 'Schedule switched on' : 'Schedule switched off', item.migrationName);
          this.saved(item, saved);
        },
        error: () => this.busy.set(null),
      });
  }
}
