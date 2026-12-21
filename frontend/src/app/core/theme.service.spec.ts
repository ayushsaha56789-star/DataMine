import { TestBed } from '@angular/core/testing';
import { profile } from '../../testing/profiles';
import { ThemeService } from './theme.service';

describe('the theme', () => {
  const root = document.documentElement;
  const start = () => {
    const theme = TestBed.inject(ThemeService);
    TestBed.tick();
    return theme;
  };

  afterEach(() => vi.restoreAllMocks());

  it('starts dark and violet, and ignores stored values it does not know', () => {
    localStorage.setItem('dm.theme', 'purple');
    localStorage.setItem('dm.accent', 'rainbow');
    const theme = start();
    expect(theme.mode()).toBe('dark');
    expect(theme.accent()).toBe('violet');
    expect(root.dataset['theme']).toBe('dark');
    expect(root.dataset['accent']).toBe('violet');
  });

  it('remembers the choices of the last visit', () => {
    localStorage.setItem('dm.theme', 'light');
    localStorage.setItem('dm.accent', 'mint');
    const theme = start();
    expect(theme.resolved()).toBe('light');
    expect(root.dataset['accent']).toBe('mint');
  });

  it('switches, shows and stores a new choice', () => {
    const theme = start();
    theme.setMode('light');
    theme.setAccent('ocean');
    TestBed.tick();
    expect(root.dataset['theme']).toBe('light');
    expect(root.dataset['accent']).toBe('ocean');
    expect(localStorage.getItem('dm.theme')).toBe('light');
    expect(localStorage.getItem('dm.accent')).toBe('ocean');
    theme.toggle();
    expect(theme.mode()).toBe('dark');
  });

  it('follows the system in system mode', () => {
    vi.spyOn(window, 'matchMedia').mockImplementation(
      (query: string) =>
        ({
          matches: query === '(prefers-color-scheme: dark)',
          media: query,
          addEventListener: () => undefined,
        }) as unknown as MediaQueryList,
    );
    const theme = start();
    theme.setMode('system');
    expect(theme.resolved()).toBe('dark');
  });

  it('takes the choices saved with the profile, when it knows them', () => {
    const theme = start();
    theme.applyFromProfile(profile('maya', [], { theme: 'light', accent: 'sunset' }));
    expect(theme.mode()).toBe('light');
    expect(theme.accent()).toBe('sunset');
    theme.applyFromProfile(profile('maya', [], { theme: null, accent: 'neon' }));
    expect(theme.mode()).toBe('light');
    expect(theme.accent()).toBe('sunset');
  });
});
