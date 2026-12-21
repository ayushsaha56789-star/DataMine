import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { profile } from '../../testing/profiles';
import { AuthService } from './auth.service';
import { RecentItem, RecentService } from './recent.service';

const item = (n: number, more: Partial<RecentItem> = {}): Omit<RecentItem, 'at'> => ({
  kind: 'migration',
  key: `migration:${n}`,
  label: `Migration ${n}`,
  hint: 'Completed',
  link: `/migrations/${n}`,
  ...more,
});

describe('recent items', () => {
  let recent: RecentService;
  let auth: AuthService;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
    recent = TestBed.inject(RecentService);
    auth = TestBed.inject(AuthService);
    auth.user.set(profile('maya'));
  });

  it('keeps nothing for someone not signed in', () => {
    auth.user.set(null);
    recent.add(item(1));
    expect(recent.items()).toEqual([]);
    expect(localStorage.length).toBe(0);
  });

  it('puts what was opened last first, once, and keeps the last twelve', () => {
    for (let n = 1; n <= 14; n++) recent.add(item(n));
    recent.add(item(5));
    const keys = recent.items().map((i) => i.key);
    expect(keys).toHaveLength(12);
    expect(keys.slice(0, 3)).toEqual(['migration:5', 'migration:14', 'migration:13']);
    expect(keys).not.toContain('migration:2');
    expect(new Set(keys).size).toBe(12);
  });

  it('keeps each person’s list apart', () => {
    recent.add(item(1));
    auth.user.set(profile('omar'));
    expect(recent.items()).toEqual([]);
    recent.add(item(2));
    auth.user.set(profile('maya'));
    expect(recent.items().map((i) => i.key)).toEqual(['migration:1']);
  });

  it('forgets an item that no longer exists', () => {
    recent.add(item(1));
    recent.add(item(2));
    recent.remove('migration:1');
    expect(recent.items().map((i) => i.key)).toEqual(['migration:2']);
  });

  it('ignores what it did not write: links away from the app, unknown kinds, broken JSON', () => {
    const stored = [
      { ...item(1), at: 1 },
      { ...item(2, { link: 'javascript:alert(1)' }), at: 1 },
      { ...item(3, { link: 'https://elsewhere.example/x' }), at: 1 },
      { ...item(4, { kind: 'webhook' as RecentItem['kind'] }), at: 1 },
      { key: 'half' },
      null,
    ];
    localStorage.setItem('dm.recent.maya', JSON.stringify(stored));
    expect(recent.items().map((i) => i.key)).toEqual(['migration:1']);

    localStorage.setItem('dm.recent.omar', '{not json');
    auth.user.set(profile('omar'));
    expect(recent.items()).toEqual([]);
  });
});
