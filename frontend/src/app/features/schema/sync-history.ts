import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { SchemaApi } from '../../core/api.services';
import { prettyEnum, problemMessage } from '../../core/format';
import { Page, SyncRun } from '../../core/models';
import { AgoPipe, DateTimePipe, DurationPipe } from '../../shared/directives';
import { Drawer } from '../../shared/overlays';
import { SqlViewer } from '../../shared/sql-viewer';
import { DbBadge, EmptyState, Icon, Pager } from '../../shared/ui';
import { RUN_STATUS_META } from './plan-meta';
import { PageArt } from '../../shared/page-art';

/** Every schema apply, newest first, with the statements that ran. */
@Component({
  selector: 'dm-sync-history',
  imports: [
    PageArt,
    RouterLink,
    Icon,
    DbBadge,
    EmptyState,
    Pager,
    Drawer,
    SqlViewer,
    AgoPipe,
    DateTimePipe,
    DurationPipe,
  ],
  template: `
    <div class="page">
      <header class="page-head">
        <dm-page-art icon="history" />
        <div class="titles">
          <span class="eyebrow"><dm-icon name="history" /> Schema sync</span>
          <h1>Sync history</h1>
          <p class="subtitle">Every apply is recorded with the statements it ran and how each one went.</p>
        </div>
        <div class="actions">
          <button class="btn btn-ghost" (click)="load(page()?.page ?? 0)" aria-label="Reload">
            <dm-icon name="refresh" />
          </button>
          <a class="btn btn-primary" routerLink="/schema-sync"><dm-icon name="add" /> New sync</a>
        </div>
      </header>

      @if (error()) {
        <div class="callout danger">
          <dm-icon name="cloud_off" />
          <div class="callout-body"><strong>History is not available</strong>{{ error() }}</div>
        </div>
      } @else if (page() === null) {
        <div class="skeleton" style="height: 320px; border-radius: var(--radius-lg)"></div>
      } @else if (page()!.content.length === 0) {
        <div class="card">
          <dm-empty icon="history" title="No runs yet" text="Apply a sync plan and it shows up here.">
            <a class="btn btn-primary" routerLink="/schema-sync"><dm-icon name="account_tree" /> Start a sync</a>
          </dm-empty>
        </div>
      } @else {
        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>When</th>
                <th>Source → target</th>
                <th>Step</th>
                <th class="num">Tables</th>
                <th class="num">Ran</th>
                <th class="num">Failed</th>
                <th>Status</th>
                <th>By</th>
                <th class="num">Took</th>
              </tr>
            </thead>
            <tbody>
              @for (r of page()!.content; track r.id) {
                <tr class="clickable" (click)="open(r)">
                  <td class="nowrap">
                    <div>{{ r.startedAt | ago }}</div>
                    <small class="text-3">{{ r.startedAt | dt }}</small>
                  </td>
                  <td>
                    <div class="row gap-6 nowrap">
                      <dm-db-badge [type]="r.sourceType" size="xs" />
                      <span class="small"
                        >{{ r.sourceConnectionName }}.<span class="mono">{{ r.sourceSchema }}</span></span
                      >
                      <dm-icon name="arrow_forward" class="text-3" [size]="14" />
                      <dm-db-badge [type]="r.targetType" size="xs" />
                      <span class="small"
                        >{{ r.targetConnectionName }}.<span class="mono">{{ r.targetSchema }}</span></span
                      >
                    </div>
                  </td>
                  <td>
                    <span class="chip">{{ phase(r.phase) }}</span>
                    @if (r.strategy === 'DROP_AND_CREATE') {
                      <span class="chip danger" data-tip="Drop & recreate">drop</span>
                    }
                  </td>
                  <td class="num">{{ r.tables }}</td>
                  <td class="num">{{ r.executed }}</td>
                  <td class="num" [class.text-danger]="r.failed > 0">{{ r.failed }}</td>
                  <td>
                    <span [class]="'chip ' + meta[r.status].cls">
                      <dm-icon [name]="meta[r.status].icon" [fill]="true" /> {{ meta[r.status].label }}
                    </span>
                  </td>
                  <td class="small">{{ r.startedBy }}</td>
                  <td class="num small">{{ r.durationMs | duration }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        <dm-pager
          [page]="page()!.page"
          [size]="page()!.size"
          [totalPages]="page()!.totalPages"
          [totalElements]="page()!.totalElements"
          (pageChange)="load($event)"
        />
      }
    </div>

    @if (selected(); as s) {
      <dm-drawer
        [title]="'Run #' + s.id"
        [subtitle]="s.sourceConnectionName + ' → ' + s.targetConnectionName + ' · ' + (s.startedAt | dt)"
        icon="history"
        width="760px"
        (closed)="selected.set(null)"
      >
        <div class="row wrap gap-8 mb-16">
          <span [class]="'chip lg ' + meta[s.status].cls"
            ><dm-icon [name]="meta[s.status].icon" [fill]="true" /> {{ meta[s.status].label }}</span
          >
          <span class="chip lg">{{ s.executed }} ran</span>
          @if (s.failed) {
            <span class="chip lg danger">{{ s.failed }} failed</span>
          }
          @if (s.skipped) {
            <span class="chip lg warning">{{ s.skipped }} skipped</span>
          }
          <span class="chip lg"><dm-icon name="timer" /> {{ s.durationMs | duration }}</span>
          <span class="chip lg"><dm-icon name="person" /> {{ s.startedBy }}</span>
        </div>
        @if (s.statements) {
          @for (st of s.statements; track $index) {
            <div class="stmt" [class.fail]="!st.success">
              <dm-icon [name]="st.success ? 'check_circle' : 'cancel'" [fill]="true" />
              <div class="grow min0">
                <code>{{ st.sql }}</code>
                @if (st.error) {
                  <div class="err small">{{ st.error }}</div>
                }
              </div>
              <span class="xs text-3 nowrap">{{ st.durationMs }} ms</span>
            </div>
          } @empty {
            <p class="text-3 small">No statement ran.</p>
          }
          @if (s.statements.length) {
            <div class="mt-16">
              <dm-sql [statements]="sqlOf(s)" label="Script of this run" [filename]="'sync_run_' + s.id + '.sql'" />
            </div>
          }
        } @else {
          <div class="skeleton" style="height: 240px"></div>
        }
      </dm-drawer>
    }
  `,
  styles: `
    .stmt {
      display: flex;
      align-items: flex-start;
      gap: 10px;
      padding: 9px 12px;
      margin-bottom: 6px;
      border-radius: 12px;
      background: var(--surface-hover);
      > dm-icon {
        color: var(--success);
      }
      code {
        display: block;
        font-family: var(--font-mono);
        font-size: 0.76rem;
        white-space: pre-wrap;
        word-break: break-word;
        color: var(--text-2);
      }
      &.fail {
        background: var(--danger-bg);
        > dm-icon {
          color: var(--danger);
        }
      }
      .err {
        margin-top: 4px;
        color: var(--danger);
      }
    }
    .min0 {
      min-width: 0;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SyncHistoryPage {
  private readonly api = inject(SchemaApi);
  protected readonly meta = RUN_STATUS_META;
  protected readonly page = signal<Page<SyncRun> | null>(null);
  protected readonly selected = signal<SyncRun | null>(null);
  protected readonly error = signal<string | null>(null);

  constructor() {
    this.load(0);
  }

  load(page: number): void {
    this.api.history(page, 20).subscribe({
      next: (p) => {
        this.error.set(null);
        this.page.set(p);
      },
      error: (e) => this.error.set(problemMessage(e, 'Could not load the history')),
    });
  }

  open(r: SyncRun): void {
    this.selected.set({ ...r, statements: undefined });
    this.api.historyDetail(r.id).subscribe({
      next: (d) => this.selected()?.id === d.id && this.selected.set(d),
      error: () => this.selected.set(null),
    });
  }

  protected phase(p: string): string {
    return p === 'ALL' ? 'Everything' : prettyEnum(p);
  }

  protected sqlOf(r: SyncRun): string[] {
    return (r.statements ?? []).map((s) => s.sql);
  }
}
