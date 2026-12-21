import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { copyText } from '../core/format';
import { ToastService } from '../core/ui.services';
import { Icon } from './ui';

/**
 * A request's or run's reference: its trace id, to copy. An administrator finds every log line of it in DataMine's
 * logs (traceId) and, with a trace collector such as Jaeger, each step it took down to the database calls.
 */
@Component({
  selector: 'dm-trace-ref',
  imports: [Icon],
  template: `
    <button
      type="button"
      class="trace-ref"
      (click)="copy($event)"
      [attr.data-tip]="copied() ? 'Copied' : tip"
      [attr.aria-label]="'Copy the reference ' + id()"
    >
      @if (label()) {
        <span class="label">{{ label() }}</span>
      }
      <span class="mono">{{ shown() }}</span>
      <dm-icon [name]="copied() ? 'check' : 'content_copy'" [size]="14" />
    </button>
  `,
  styles: `
    .trace-ref {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      max-width: 100%;
      padding: 2px 8px;
      border: 1px solid var(--border);
      border-radius: 999px;
      background: transparent;
      color: var(--text-2);
      font-size: 0.75rem;
      cursor: pointer;
    }
    .trace-ref:hover {
      border-color: var(--border-strong);
      color: var(--text);
    }
    .label {
      color: var(--text-3);
    }
    .mono {
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TraceRef {
  private readonly toast = inject(ToastService);

  readonly id = input.required<string>();
  /** Only the first eight digits (in tables); the whole id is copied all the same. */
  readonly short = input(false);
  readonly label = input<string>('Reference');

  protected readonly copied = signal(false);
  protected readonly shown = computed(() => (this.short() ? this.id().slice(0, 8) + '…' : this.id()));
  protected readonly tip = 'Copy: an administrator finds every step of it in the logs and the trace viewer';

  protected async copy(event: Event): Promise<void> {
    event.stopPropagation();
    if (await copyText(this.id())) {
      this.copied.set(true);
      setTimeout(() => this.copied.set(false), 1600);
    } else {
      this.toast.info('Reference', this.id());
    }
  }
}
