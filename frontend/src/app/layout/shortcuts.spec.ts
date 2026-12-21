import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { ConfirmService, PaletteService } from '../core/ui.services';
import { DemoUser, demoBackend, settle, signIn } from '../../testing/demo';
import { all, key, text } from '../../testing/dom';
import { Shortcuts } from './shortcuts';

describe('the keyboard shortcuts', () => {
  const open = async (user: DemoUser = 'admin') => {
    await signIn(user);
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    const fixture = TestBed.createComponent(Shortcuts);
    await settle(fixture);
    /** Presses keys one after another, on the page or in the given element. */
    const press = (keys: string[], target: EventTarget = document.body, init: KeyboardEventInit = {}) => {
      const events = keys.map((k) => key(target, { key: k, ...init }));
      fixture.detectChanges();
      return events;
    };
    const hint = () => (all(fixture, '.seq-hint').length ? text(fixture, '.seq-hint') : null);
    return { fixture, navigate, press, hint };
  };

  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));
  afterEach(() => {
    vi.useRealTimers();
    document.body.querySelectorAll('.test-field').forEach((f) => f.remove());
  });

  it('opens a page with g then a letter, and lists the letters meanwhile', async () => {
    const { navigate, press, hint } = await open();
    press(['g']);
    expect(hint()).toContain('Go to…');
    expect(hint()).toContain('c Connections');
    expect(hint()).toContain('y System health');

    const [c] = press(['c']);
    expect(navigate).toHaveBeenCalledWith(['/connections'], { queryParams: undefined });
    expect(c.defaultPrevented).toBe(true);
    expect(hint()).toBeNull();
  });

  it('starts something new with n then a letter', async () => {
    const { navigate, press, hint } = await open();
    press(['n']);
    expect(hint()).toContain('New…');
    press(['c']);
    expect(navigate).toHaveBeenCalledWith(['/connections'], { queryParams: { new: '1' } });
    press(['n', 'm']);
    expect(navigate).toHaveBeenLastCalledWith(['/migrations/new'], { queryParams: undefined });
  });

  it('offers only the pages a person may open', async () => {
    const { navigate, press, hint } = await open('lena'); // a viewer
    press(['g']);
    expect(hint()).toContain('m Migrations');
    expect(hint()).not.toContain('Users');
    expect(hint()).not.toContain('SQL workspace');
    press(['u']);
    expect(navigate).not.toHaveBeenCalled();

    press(['n']); // a viewer creates nothing: no "New…"
    expect(hint()).toBeNull();
  });

  it('forgets the g after two seconds', async () => {
    const { navigate, press, hint } = await open();
    vi.useFakeTimers();
    press(['g']);
    vi.advanceTimersByTime(2001);
    expect(hint()).toBeNull();
    press(['c']);
    expect(navigate).not.toHaveBeenCalled();
  });

  it('shows the list of shortcuts with ?, and closes it with Esc', async () => {
    const { fixture, press } = await open();
    const [q] = press(['?']);
    expect(q.defaultPrevented).toBe(true);
    expect(text(fixture, '.dialog.keys')).toContain('Keyboard shortcuts');
    expect(all(fixture, '.dialog.keys h3').map((h) => h.textContent!.trim())).toEqual([
      'Everywhere',
      'New',
      'Go to',
      'SQL workspace',
    ]);
    press(['g']); // the list is open: no sequence starts
    expect(all(fixture, '.seq-hint')).toEqual([]);
    press(['Escape']);
    expect(all(fixture, '.dialog.keys')).toEqual([]);
  });

  it('leaves alone keys typed into a field, and keys with Ctrl, Alt or ⌘', async () => {
    const { navigate, press, hint } = await open();
    const field = document.createElement('input');
    field.className = 'test-field';
    document.body.appendChild(field);
    press(['g', 'c'], field);
    for (const modifier of ['ctrlKey', 'altKey', 'metaKey']) press(['g'], document.body, { [modifier]: true });
    expect(hint()).toBeNull();
    expect(navigate).not.toHaveBeenCalled();

    const box = document.createElement('input'); // a checkbox is not a field
    box.type = 'checkbox';
    box.className = 'test-field';
    document.body.appendChild(box);
    press(['g', 'c'], box);
    expect(navigate).toHaveBeenCalledWith(['/connections'], { queryParams: undefined });
  });

  it('stays quiet while the palette or a confirmation is open, and for someone signed out', async () => {
    const { navigate, press } = await open();
    const palette = TestBed.inject(PaletteService);
    palette.open.set(true);
    press(['g', 'c']);
    palette.open.set(false);

    const confirm = TestBed.inject(ConfirmService);
    void confirm.ask({ title: 'Delete it?', message: 'For good.' });
    press(['g', 'c']);
    confirm.pending.set(null);

    TestBed.inject(AuthService).logout(false);
    press(['g', 'c']);
    expect(navigate).not.toHaveBeenCalled();
  });

  it('opens the command palette with / on a page without a search box', async () => {
    const { press } = await open();
    const [slash] = press(['/']);
    expect(TestBed.inject(PaletteService).open()).toBe(true);
    expect(slash.defaultPrevented).toBe(true);
  });
});
