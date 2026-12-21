import { TestBed } from '@angular/core/testing';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { demoBackend, settle, signIn } from '../../../testing/demo';
import { all, press, text } from '../../../testing/dom';
import { ProfilePage } from './profile';

// The demo backend keeps its people's sessions for the whole file: each test signs in as someone else.
describe('where you are signed in, on the profile', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  const open = async (user: 'admin' | 'maya' | 'omar') => {
    await signIn(user);
    const fixture = TestBed.createComponent(ProfilePage);
    await settle(fixture);
    // what a person reads: the words, not the icons' names
    const rows = () =>
      all(fixture, '.sessions li').map((li) => {
        const copy = li.cloneNode(true) as HTMLElement;
        copy.querySelectorAll('dm-icon').forEach((icon) => icon.remove());
        return (copy.textContent ?? '').replace(/\s+/g, ' ').trim();
      });
    return { fixture, rows };
  };

  const toasts = () =>
    TestBed.inject(ToastService)
      .toasts()
      .map((t) => [t.title, t.message]);

  it('shows this browser first, and the others by what they are and where', async () => {
    const { fixture, rows } = await open('admin');
    expect(rows()).toHaveLength(3);
    expect(rows()[0]).toMatch(/^Unknown browser this browser 127\.0\.0\.1 · signed in just now · active now$/);
    expect(rows()[1]).toMatch(
      /^Safari on macOS 10\.20\.4\.17 · signed in 3 h ago · active 25 min ago · ends in 7 h 35 min Sign out$/,
    );
    expect(rows()[2]).toMatch(
      /^Safari on iPhone 10\.20\.9\.88 · signed in 6 h ago · active 2 h ago · ends in 6 h Sign out$/,
    );
    expect(text(fixture, '[data-test=sessions] .section-title')).toContain('Sign out everywhere else');
  });

  it('signs another browser out', async () => {
    const { fixture, rows } = await open('maya');
    expect(rows()).toHaveLength(2);
    press(fixture, 'Sign out', '.sessions button');
    await settle(fixture);

    expect(rows()).toHaveLength(1);
    expect(rows()[0]).toContain('this browser');
    expect(toasts()).toContainEqual(['Signed out', 'Firefox on Windows at 10.20.4.31']);
    // nothing else to sign out of: the button gives way to how long sessions last
    expect(text(fixture, '[data-test=sessions] .section-title')).toContain('a session ends after 8 hours unused');
  });

  it('signs out everywhere else after asking, and this browser stays signed in', async () => {
    await signIn('omar'); // another browser of Omar's
    const { fixture, rows } = await open('omar');
    expect(rows()).toHaveLength(2);
    const ask = vi.spyOn(TestBed.inject(ConfirmService), 'ask').mockResolvedValue(true);

    press(fixture, 'Sign out everywhere else');
    await settle(fixture);

    expect(ask).toHaveBeenCalledWith(expect.objectContaining({ title: 'Sign out everywhere else?' }));
    expect(rows()).toHaveLength(1);
    expect(rows()[0]).toContain('this browser');
    expect(toasts()).toContainEqual(['Signed out everywhere else', '1 session ended']);
  });
});
