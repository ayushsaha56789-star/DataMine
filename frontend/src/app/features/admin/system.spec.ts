import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { EncryptedValues, SystemApi } from '../../core/api.services';
import { EncryptionStatus, ReEncryption } from '../../core/models';
import { ToastService } from '../../core/ui.services';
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
    const rows = () => all(fixture, '.key-row').map((r) => (r.textContent ?? '').replace(/\s+/g, ' ').trim());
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
