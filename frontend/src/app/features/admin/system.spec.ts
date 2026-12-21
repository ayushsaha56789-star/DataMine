import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { map, of, throwError } from 'rxjs';
import { EncryptedValues, RetentionService, SystemApi } from '../../core/api.services';
import { EncryptionStatus, ReEncryption, RetentionRun, RetentionStatus } from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { demoBackend, settle, signIn } from '../../../testing/demo';
import { all, press, text } from '../../../testing/dom';
import { SystemPage } from './system';

// The demo's services keep every value on one key; the other states come from answers given here.
describe('the encryption keys on the System page', () => {
  const status = (more: Partial<EncryptionStatus> = {}): EncryptionStatus => ({
    keyId: 'Kn3wK3y1',
    olderKeys: 0,
    current: 0,
    older: 0,
    unreadable: 0,
    unreadableNames: [],
    ...more,
  });

  type Answer = EncryptionStatus | HttpErrorResponse;

  /** Opens the page; with answers, the two services answer those instead of the demo's. */
  const open = async (answers?: Record<EncryptedValues, Answer>) => {
    await signIn('admin');
    const api = TestBed.inject(SystemApi);
    if (answers) {
      vi.spyOn(api, 'encryption').mockImplementation((which) => {
        const a = answers[which];
        return a instanceof HttpErrorResponse ? throwError(() => a) : of(a);
      });
    }
    const fixture = TestBed.createComponent(SystemPage);
    await settle(fixture);
    const rows = () => all(fixture, '.keys .key-row').map((r) => (r.textContent ?? '').replace(/\s+/g, ' ').trim());
    const callouts = () => all(fixture, '.keys .callout').map((c) => c.className.replace('callout ', ''));
    const button = () => all(fixture, '.keys button').find((b) => b.textContent!.includes('Re-encrypt now'));
    return { fixture, page: fixture.componentInstance, api, rows, callouts, button };
  };

  const toasts = () =>
    TestBed.inject(ToastService)
      .toasts()
      .map((t) => [t.title, t.message]);

  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  it('shows both services on the demo’s one key, with nothing to do', async () => {
    const { rows, callouts, button } = await open();
    const [passwords, webhooks] = rows();
    expect(passwords).toMatch(/^password ?Saved database passwords ?current key dEmO4kEy ?\d+ on the current key$/);
    expect(webhooks).toMatch(/^webhook ?Webhook addresses and secrets ?current key dEmO4kEy ?\d+ on the current key$/);
    expect(callouts()).toEqual([]);
    expect(button()).toBeUndefined();
  });

  it('offers to move values still on an older key, and moves them', async () => {
    const { fixture, api, rows, button, callouts } = await open({
      connections: status({ olderKeys: 1, current: 16, older: 2 }),
      webhooks: status({ olderKeys: 1, current: 3 }),
    });
    expect(rows()[0]).toContain('1 older key can still decrypt');
    expect(rows()[0]).toContain('2 on an older key');
    expect(callouts()).toEqual([]); // the older key is still needed

    const reencrypt = vi
      .spyOn(api, 'reencrypt')
      .mockReturnValue(of<ReEncryption>({ moved: 2, status: status({ olderKeys: 1, current: 18 }) }));
    press(fixture, 'Re-encrypt now', '.keys button');
    await settle(fixture);

    expect(reencrypt.mock.calls).toEqual([['connections']]); // the webhooks had nothing to move
    expect(toasts()).toContainEqual(['Moved to the current key', '2 connections']);
    expect(rows()[0]).not.toContain('on an older key');
    expect(button()).toBeUndefined();
    expect(callouts()).toEqual(['success']);
    expect(text(fixture, '.keys .callout.success')).toContain('The older keys are no longer needed');
  });

  it('says when nothing was left to move', async () => {
    const { fixture, api } = await open({
      connections: status({ olderKeys: 1, current: 18, older: 1 }),
      webhooks: status({ olderKeys: 1 }),
    });
    vi.spyOn(api, 'reencrypt').mockReturnValue(of({ moved: 0, status: status({ olderKeys: 1, current: 19 }) }));
    press(fixture, 'Re-encrypt now', '.keys button');
    await settle(fixture);
    expect(toasts()).toContainEqual(['Moved to the current key', '0 connections: nothing was left to move']);
  });

  it('names the values no key opens, and does not call the older keys unused', async () => {
    const { fixture, page, callouts } = await open({
      connections: status({ olderKeys: 1, current: 17, unreadable: 1, unreadableNames: ['Legacy CRM'] }),
      webhooks: status({ olderKeys: 1, unreadable: 1, unreadableNames: ['Ops alerts'] }),
    });
    expect(page['unreadable']()).toEqual(['Legacy CRM (connection)', 'Ops alerts (webhook)']);
    expect(callouts()).toEqual(['warning']);
    expect(text(fixture, '.keys .callout.warning')).toContain('Legacy CRM (connection), Ops alerts (webhook)');
  });

  it('warns when the two services use different keys', async () => {
    const { fixture, callouts } = await open({
      connections: status({ keyId: 'AAAAaaaa', current: 3 }),
      webhooks: status({ keyId: 'BBBBbbbb', current: 1 }),
    });
    expect(callouts()).toEqual(['danger']);
    expect(text(fixture, '.keys .callout.danger')).toContain('(AAAAaaaa and BBBBbbbb)');
  });

  it('shows a service that does not answer, and nothing else about its key', async () => {
    const { rows, page, callouts } = await open({
      connections: status({ olderKeys: 1, current: 3 }),
      webhooks: new HttpErrorResponse({ status: 503, error: { detail: 'migration-service is not running' } }),
    });
    expect(rows()[1]).toContain('migration-service is not running');
    expect(page['olderKeysUnused']()).toBe(false); // the webhooks are not known yet
    expect(callouts()).toEqual([]);
  });

  it('reloads the keys when moving them fails', async () => {
    const { fixture, api } = await open({
      connections: status({ olderKeys: 1, older: 2 }),
      webhooks: status({ olderKeys: 1 }),
    });
    vi.spyOn(api, 'reencrypt').mockReturnValue(
      throwError(() => new HttpErrorResponse({ status: 500, error: { detail: 'The database is read-only' } })),
    );
    const loads = vi.mocked(api.encryption).mock.calls.length;
    press(fixture, 'Re-encrypt now', '.keys button');
    await settle(fixture);
    expect(toasts()).toContainEqual(['Not re-encrypted', 'The database is read-only']);
    expect(vi.mocked(api.encryption).mock.calls.length).toBe(loads + 2);
    expect(fixture.componentInstance['moving']()).toBe(false);
  });
});

// The demo's services answer with the services' default settings, and their records are too recent to remove.
describe('retention and archive on the System page', () => {
  const open = async () => {
    await signIn('admin');
    const api = TestBed.inject(SystemApi);
    const fixture = TestBed.createComponent(SystemPage);
    await settle(fixture);
    const rows = () => all(fixture, '.cleanup .key-row').map(parts);
    const card = () => text(fixture, '.cleanup').replace(/\s+/g, ' ');
    return { fixture, api, rows, card };
  };

  /** A row's icon, name, details and chips. */
  const parts = (row: HTMLElement) =>
    [...row.querySelectorAll('dm-icon, strong, .xs, .chip')]
      .map((e) => (e.textContent ?? '').replace(/\s+/g, ' ').trim())
      .join(' | ');

  const toasts = () =>
    TestBed.inject(ToastService)
      .toasts()
      .map((t) => [t.title, t.message]);

  /** A run that removed and stopped as given, for each rule: [rule, removed, error]. */
  const run = (results: [string, number, string | null][]): RetentionRun => ({
    started: '2026-12-21T09:00:00Z',
    ended: '2026-12-21T09:00:02Z',
    trigger: 'admin',
    by: 'admin',
    results: results.map(([rule, removed, error]) => ({
      rule,
      label: rule,
      keep: '90 days',
      cutoff: '2026-09-22T09:00:00Z',
      removed,
      tables: removed ? { [`${rule}_table`]: removed } : {},
      archive: removed ? `${rule}-20261221-090000.jsonl.gz` : null,
      error,
    })),
  });

  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  it('lists what each service keeps, for how long, and when it cleans up', async () => {
    const { rows, card } = await open();
    expect(rows()).toEqual([
      'policy | Audit trail | Auth · DATAMINE_KEEP_AUDIT | kept 365 days | nothing to remove last time',
      'terminal | SQL workspace history | Connections · DATAMINE_KEEP_QUERIES | kept 90 days | nothing to remove last time',
      'history | Schema sync history | Schema sync · DATAMINE_KEEP_RUNS | kept 365 days | nothing to remove last time',
      'receipt_long | Migration logs | Migration · DATAMINE_KEEP_LOGS | kept 90 days | nothing to remove last time',
      'history | Run history and data compares | Migration · DATAMINE_KEEP_RUNS | kept 365 days | nothing to remove last time',
      'stacks | Spring Batch records | Migration · DATAMINE_KEEP_BATCH | kept 30 days | nothing to remove last time',
      'outbox | Webhook deliveries | Migration · DATAMINE_KEEP_DELIVERIES | kept 30 days | nothing to remove last time',
      'notifications | Notifications | Migration · DATAMINE_KEEP_NOTIFICATIONS | kept 90 days | nothing to remove last time',
    ]);
    expect(card()).toContain('each day at 03:30 (');
    expect(card()).toContain('in /app/archive, in a folder for each service.');
    expect(card()).toMatch(/Last clean-up .+ \(nightly\)\. Next .+\./);
  });

  it('cleans up every service once asked, and says when nothing was old enough', async () => {
    const { fixture, api, card } = await open();
    const ask = vi.spyOn(TestBed.inject(ConfirmService), 'ask').mockResolvedValue(true);
    const cleanUp = vi.spyOn(api, 'cleanUp');
    press(fixture, 'Clean up now', '.cleanup button');
    await settle(fixture);
    expect(ask).toHaveBeenCalledWith(expect.objectContaining({ title: 'Clean up now?', danger: true }));
    expect(ask.mock.calls[0][0].message).toContain('They are written to the archive first.');
    expect(cleanUp.mock.calls.map((c) => c[0])).toEqual(['auth', 'connections', 'schema', 'migrations']);
    expect(toasts()).toContainEqual(['Cleaned up', 'Nothing was older than its setting allows']);
    expect(card()).toContain('(by admin)');
  });

  it('does nothing when the question is declined', async () => {
    const { fixture, api } = await open();
    vi.spyOn(TestBed.inject(ConfirmService), 'ask').mockResolvedValue(false);
    const cleanUp = vi.spyOn(api, 'cleanUp');
    press(fixture, 'Clean up now', '.cleanup button');
    await settle(fixture);
    expect(cleanUp).not.toHaveBeenCalled();
    expect(toasts()).toEqual([]);
  });

  it('counts what was removed, and names what stopped', async () => {
    const { fixture, api, rows } = await open();
    vi.spyOn(TestBed.inject(ConfirmService), 'ask').mockResolvedValue(true);
    const answers: Record<RetentionService, RetentionRun> = {
      auth: run([['audit', 1067, null]]),
      connections: run([['queries', 1, null]]),
      schema: run([['runs', 0, null]]),
      migrations: run([
        ['logs', 2085, null],
        ['runs', 15, 'The database is read-only'],
      ]),
    };
    vi.spyOn(api, 'cleanUp').mockImplementation((which) => of(answers[which]));
    // after the clean-up, the services report it as their last
    let cleaned = false;
    const original = api.retention.bind(api);
    vi.spyOn(api, 'retention').mockImplementation((which, o) =>
      original(which, o).pipe(map((s): RetentionStatus => ({ ...s, last: cleaned ? answers[which] : s.last }))),
    );
    press(fixture, 'Clean up now', '.cleanup button');
    cleaned = true;
    await settle(fixture);
    expect(toasts()).toContainEqual(['Not every clean-up finished', 'Migration: The database is read-only']);
    expect(rows()[0]).toContain('1,067 removed last time');
    expect(rows()[3]).toContain('2,085 removed last time');
    expect(rows()[4]).toContain('stopped: The database is read-only');
    const removed = all(fixture, '.cleanup .chip.success').map((c) => c.title);
    expect(removed).toContain('logs_table: 2,085');

    // without the failure, the toast counts every row removed
    TestBed.inject(ToastService).toasts.set([]);
    answers.migrations = run([['logs', 2085, null]]);
    press(fixture, 'Clean up now', '.cleanup button');
    await settle(fixture);
    expect(toasts()).toContainEqual(['Cleaned up', '3,153 old records removed']);
  });

  it('shows a service that does not answer, and cleans up the others', async () => {
    await signIn('admin');
    const api = TestBed.inject(SystemApi);
    const original = api.retention.bind(api);
    vi.spyOn(api, 'retention').mockImplementation((which, o) =>
      which === 'schema'
        ? throwError(() => new HttpErrorResponse({ status: 503, error: { detail: 'schema-service is not running' } }))
        : original(which, o),
    );
    const fixture = TestBed.createComponent(SystemPage);
    await settle(fixture);
    const rows = all(fixture, '.cleanup .key-row').map(parts);
    expect(rows).toHaveLength(8); // seven rules and the service that did not answer
    expect(rows[7]).toBe('cloud_off | Schema sync | schema-service is not running');
    vi.spyOn(TestBed.inject(ConfirmService), 'ask').mockResolvedValue(true);
    const cleanUp = vi.spyOn(api, 'cleanUp');
    press(fixture, 'Clean up now', '.cleanup button');
    await settle(fixture);
    expect(cleanUp.mock.calls.map((c) => c[0])).toEqual(['auth', 'connections', 'migrations']);
  });
});
