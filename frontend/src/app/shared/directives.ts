import {
  afterNextRender,
  DestroyRef,
  Directive,
  effect,
  ElementRef,
  inject,
  input,
  Pipe,
  PipeTransform,
  TemplateRef,
  ViewContainerRef,
} from '@angular/core';
import { AuthService } from '../core/auth.service';
import { compact, dateTime, duration, num, timeAgo } from '../core/format';

/** Structural permission check: *dmCan="'CONNECTION_WRITE'" or *dmCan="['A','B']" (any of). */
@Directive({ selector: '[dmCan]' })
export class CanDirective {
  readonly dmCan = input.required<string | string[]>();
  readonly dmCanElse = input<TemplateRef<unknown> | null>(null);

  private readonly tpl = inject(TemplateRef<unknown>);
  private readonly vcr = inject(ViewContainerRef);
  private readonly auth = inject(AuthService);
  private shown: 'main' | 'else' | null = null;

  constructor() {
    effect(() => {
      const ok = this.auth.can(this.dmCan());
      const next = ok ? 'main' : this.dmCanElse() ? 'else' : null;
      if (next === this.shown) return;
      this.vcr.clear();
      if (next === 'main') this.vcr.createEmbeddedView(this.tpl);
      else if (next === 'else') this.vcr.createEmbeddedView(this.dmCanElse()!);
      this.shown = next;
    });
  }
}

/** Animated number: <span [dmCountUp]="1234" format="compact"></span> */
@Directive({ selector: '[dmCountUp]' })
export class CountUpDirective {
  readonly dmCountUp = input<number | null | undefined>(0);
  readonly format = input<'int' | 'compact' | 'percent' | 'decimal'>('int');
  readonly durationMs = input(1100);

  private readonly el = inject<ElementRef<HTMLElement>>(ElementRef);
  private current = 0;
  private raf = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => cancelAnimationFrame(this.raf));
    effect(() => {
      const target = this.dmCountUp();
      const fmt = this.format();
      if (target == null || Number.isNaN(target)) {
        this.el.nativeElement.textContent = '—';
        return;
      }
      this.animate(target, fmt);
    });
  }

  private animate(target: number, fmt: string): void {
    cancelAnimationFrame(this.raf);
    const from = this.current;
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const total = reduce ? 0 : this.durationMs();
    const start = performance.now();
    const step = (now: number) => {
      const t = total === 0 ? 1 : Math.min(1, (now - start) / total);
      const eased = 1 - Math.pow(1 - t, 3);
      const v = from + (target - from) * eased;
      this.el.nativeElement.textContent = this.render(v, fmt, t === 1 ? target : v);
      if (t < 1) this.raf = requestAnimationFrame(step);
      else this.current = target;
    };
    this.raf = requestAnimationFrame(step);
  }

  private render(v: number, fmt: string, exact: number): string {
    switch (fmt) {
      case 'compact':
        return compact(exact === v ? v : Math.round(v));
      case 'percent':
        return `${v.toFixed(1)}%`;
      case 'decimal':
        return v.toFixed(1);
      default:
        return num(Math.round(v));
    }
  }
}

/** Focus the element once rendered. */
@Directive({ selector: '[dmAutofocus]' })
export class AutofocusDirective {
  constructor() {
    const el = inject<ElementRef<HTMLElement>>(ElementRef);
    afterNextRender(() => el.nativeElement.focus({ preventScroll: true }));
  }
}

@Pipe({ name: 'compact' })
export class CompactPipe implements PipeTransform {
  transform(v: number | null | undefined): string {
    return compact(v);
  }
}

@Pipe({ name: 'num' })
export class NumPipe implements PipeTransform {
  transform(v: number | null | undefined, digits = 0): string {
    return num(v, digits);
  }
}

@Pipe({ name: 'duration' })
export class DurationPipe implements PipeTransform {
  transform(v: number | null | undefined): string {
    return duration(v);
  }
}

@Pipe({ name: 'ago' })
export class AgoPipe implements PipeTransform {
  transform(v: string | null | undefined): string {
    return timeAgo(v);
  }
}

@Pipe({ name: 'dt' })
export class DateTimePipe implements PipeTransform {
  transform(v: string | null | undefined): string {
    return dateTime(v);
  }
}
