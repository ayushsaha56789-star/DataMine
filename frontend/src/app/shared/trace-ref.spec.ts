import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { MigrationsApi } from '../core/api.services';
import { RunRecord } from '../core/models';
import { ToastService } from '../core/ui.services';
import { RunHistory } from '../features/migrations/run-history';
import { demoBackend, settle, signIn } from '../../testing/demo';
import { all, el } from '../../testing/dom';
import { ToastHost } from './overlays';

const TRACE = '4bf92f3577b34da6a3ce929d0e0e4736';

/** A clipboard for these tests only: the test browser has none, and other tests count on that. */
function clipboard() {
  const writeText = vi.fn().mockResolvedValue(undefined);
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
  return writeText;
}

describe('references to look a request or a run up by', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));
  afterEach(() => Reflect.deleteProperty(navigator, 'clipboard'));

  it('shows a failed request’s reference in its message, whole, and copies it', async () => {
    const writeText = clipboard();
    const toast = TestBed.inject(ToastService);
    const fixture = TestBed.createComponent(ToastHost);
    toast.error('Server error', 'The database did not answer', TRACE);
    toast.error('Server error', 'Another failure without one');
    await settle(fixture);

    const [first, second] = all(fixture, '.toast');
    expect(first.querySelector('.trace-ref')!.textContent).toContain(TRACE);
    expect(second.querySelector('.trace-ref')).toBeNull();
    // it stays longer than other errors: time to copy it
    expect(toast.toasts().map((t) => t.timeout)).toEqual([15000, 6500]);

    (first.querySelector('.trace-ref') as HTMLButtonElement).click();
    await settle(fixture);
    expect(writeText).toHaveBeenCalledWith(TRACE);
    expect(first.querySelector('.trace-ref')!.getAttribute('data-tip')).toBe('Copied');
  });

  it('shows each run’s reference in the run history, short, and copies it whole', async () => {
    await signIn('admin');
    const writeText = clipboard();
    const run = (id: number, more: Partial<RunRecord>): RunRecord => ({
      id,
      run: id,
      attempts: 1,
      trigger: 'MANUAL',
      startedBy: 'maya',
      startedAt: new Date(Date.now() - id * 3600_000).toISOString(),
      endedAt: new Date(Date.now() - id * 3600_000 + 4000).toISOString(),
      durationMs: 4000,
      outcome: 'COMPLETED',
      rowsRead: 10,
      rowsWritten: 10,
      rowsInserted: 10,
      rowsUpdated: 0,
      rowsSkipped: 0,
      tables: 1,
      tablesCompleted: 1,
      warnings: 0,
      message: null,
      ...more,
    });
    vi.spyOn(TestBed.inject(MigrationsApi), 'runs').mockReturnValue(
      of({
        content: [
          run(2, { outcome: 'FAILED', message: 'Table orders: connection refused', traceId: TRACE }),
          run(1, { traceId: null }),
        ],
        page: 0,
        size: 20,
        totalElements: 2,
        totalPages: 1,
      }),
    );
    const fixture = TestBed.createComponent(RunHistory);
    fixture.componentRef.setInput('migrationId', 7);
    await settle(fixture);

    const rows = all(fixture, 'tbody tr');
    expect(rows).toHaveLength(2);
    expect(rows[0].querySelector('.trace-ref')!.textContent!.trim()).toMatch(/^4bf92f35…/);
    expect(rows[1].querySelector('.trace-ref')).toBeNull();
    el<HTMLButtonElement>(fixture, 'tbody .trace-ref').click();
    await settle(fixture);
    expect(writeText).toHaveBeenCalledWith(TRACE);
  });
});
