import { TestBed } from '@angular/core/testing';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { demoBackend, settle, signIn } from '../../../testing/demo';
import { all } from '../../../testing/dom';
import { UsersPage } from './users';

describe('signing someone out everywhere, on the Users page', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  const open = async () => {
    await signIn('admin');
    const fixture = TestBed.createComponent(UsersPage);
    await settle(fixture);
    const row = (username: string) =>
      all(fixture, 'tbody tr').find((tr) => (tr.textContent ?? '').includes(`@${username}`))!;
    const sessions = (username: string) =>
      (row(username).querySelector('[data-test=sessions]')?.textContent ?? '').replace(/\s+/g, ' ').trim();
    const button = (username: string) =>
      row(username).querySelector<HTMLButtonElement>('button[aria-label="Sign out everywhere"]')!;
    return { fixture, sessions, button };
  };

  it('shows who is signed in where, and signs them out after asking', async () => {
    const { fixture, sessions, button } = await open();
    expect(sessions('maya')).toBe('devices 1 session on');
    expect(sessions('lena')).toBe('');
    expect(button('lena').disabled).toBe(true); // not signed in anywhere
    expect(button('admin').disabled).toBe(true); // your own: on your profile
    const ask = vi.spyOn(TestBed.inject(ConfirmService), 'ask').mockResolvedValue(true);

    button('maya').click();
    await settle(fixture);

    expect(ask).toHaveBeenCalledWith(expect.objectContaining({ title: 'Sign maya out everywhere?' }));
    expect(
      TestBed.inject(ToastService)
        .toasts()
        .map((t) => [t.title, t.message]),
    ).toContainEqual(['Signed out everywhere', 'maya: 1 session ended']);
    expect(sessions('maya')).toBe('');
    expect(button('maya').disabled).toBe(true);
  });
});

describe('passwords on the Users page', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  it('shows who must choose a new password and where signing in waits, and a reset does both', async () => {
    await signIn('admin');
    const fixture = TestBed.createComponent(UsersPage);
    await settle(fixture);
    const row = (username: string) =>
      all(fixture, 'tbody tr').find((tr) => (tr.textContent ?? '').includes(`@${username}`))!;
    const badge = (username: string, kind: string) => row(username).querySelector(`[data-test=${kind}]`);

    expect(badge('priya', 'must-change')).not.toBeNull();
    expect(badge('sam', 'slowed')?.getAttribute('data-tip')).toBe(
      'Wrong passwords from 2 addresses: signing in from there waits. A new password clears it.',
    );
    expect(badge('maya', 'must-change')).toBeNull();
    expect(badge('maya', 'slowed')).toBeNull();

    row('sam').querySelector<HTMLButtonElement>('button[aria-label="Reset password"]')!.click();
    await settle(fixture);
    const drawer = document.querySelector('dm-drawer')!;
    expect(drawer.textContent).toContain('also ends the waits after wrong passwords');
    expect(drawer.textContent).toContain('then chooses their own');
    [...drawer.querySelectorAll<HTMLButtonElement>('button')]
      .find((b) => b.textContent?.includes('Reset password'))!
      .click();
    await settle(fixture);
    await settle(fixture);

    expect(badge('sam', 'slowed')).toBeNull();
    expect(badge('sam', 'must-change')).not.toBeNull();
  });
});
