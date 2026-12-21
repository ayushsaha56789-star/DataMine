import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { RecentService } from '../core/recent.service';
import { PaletteService } from '../core/ui.services';
import { DemoUser, demoBackend, settle, signIn } from '../../testing/demo';
import { all, el, key, type } from '../../testing/dom';
import { CommandPalette } from './command-palette';

describe('the command palette', () => {
  let fixture: ComponentFixture<CommandPalette>;
  let navigate: ReturnType<typeof vi.spyOn>;

  const open = async (user: DemoUser) => {
    await signIn(user);
    fixture = TestBed.createComponent(CommandPalette);
    navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    fixture.detectChanges();
    key(document, { key: 'k', ctrlKey: true });
    await settle(fixture);
  };

  /** What the palette lists, by group. */
  const listed = () => {
    const out: Record<string, string[]> = {};
    let group = '';
    for (const node of all(fixture, '.cp-group, .cp-item strong')) {
      if (node.classList.contains('cp-group')) out[(group = node.textContent!.trim())] = [];
      else out[group].push(node.textContent!.trim());
    }
    return out;
  };
  const search = async (q: string) => {
    type(fixture, 'input[aria-label="Search DataMine"]', q);
    await new Promise((resolve) => setTimeout(resolve, 200)); // the search waits for typing to pause
    await settle(fixture);
  };
  const isOpen = () => TestBed.inject(PaletteService).open();

  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  it('opens with Ctrl+K and offers everything an administrator may do', async () => {
    await open('admin');
    expect(isOpen()).toBe(true);
    const groups = listed();
    expect(Object.keys(groups)).toEqual(['Navigate', 'Create', 'Preferences']);
    expect(groups['Navigate']).toEqual(
      expect.arrayContaining(['Users', 'Audit trail', 'System health', 'SQL workspace']),
    );
    expect(groups['Create']).toEqual(['New connection', 'New migration', 'New schema sync']);
  });

  it('offers a viewer only what a viewer may do', async () => {
    await open('lena');
    const groups = listed();
    expect(groups['Navigate']).toEqual(expect.arrayContaining(['Dashboard', 'Connections', 'Migrations', 'Profile']));
    for (const page of ['Users', 'Roles & permissions', 'SQL workspace', 'Explorer', 'Integrations']) {
      expect(groups['Navigate']).not.toContain(page);
    }
    expect(groups['Create']).toEqual(['New schema sync']);
  });

  it('matches commands by their name, hint and keywords', async () => {
    await open('admin');
    await search('slack');
    expect(listed()).toEqual({ Navigate: ['Integrations'] });
    await search('nightly');
    expect(listed()['Navigate']).toEqual(['Schedules']);
  });

  it('finds migrations and connections in the data, as far as the person may see them', async () => {
    await open('lena');
    await search('ledger');
    const groups = listed();
    expect(groups['Migrations']).toEqual(
      expect.arrayContaining(['Finance ledger to SQL Server', 'Ledger sync (incremental)']),
    );
    expect(groups['Connections']).toEqual(['Finance ledger (Db2)']);
    expect(groups['Saved queries']).toBeUndefined(); // a viewer may not run queries
  });

  it('says when nothing matches', async () => {
    await open('admin');
    await search('zzzz-nothing');
    expect(el(fixture, '.cp-empty').textContent).toContain('Nothing matches “zzzz-nothing”');
  });

  it('moves with the arrow keys, round the ends, and opens with Enter', async () => {
    await open('admin');
    const box = el(fixture, 'input[aria-label="Search DataMine"]');
    const active = () => el(fixture, '.cp-item.on strong').textContent!.trim();
    expect(active()).toBe('Dashboard');
    key(box, { key: 'ArrowDown' });
    key(box, { key: 'ArrowDown' });
    fixture.detectChanges();
    expect(active()).toBe('Explorer');
    key(box, { key: 'ArrowUp' });
    key(box, { key: 'ArrowUp' });
    key(box, { key: 'ArrowUp' });
    fixture.detectChanges();
    expect(active()).toBe('Sign out');
    key(box, { key: 'ArrowDown' });
    key(box, { key: 'ArrowDown' });
    key(box, { key: 'ArrowDown' });
    key(box, { key: 'Enter' });
    await settle(fixture);
    expect(navigate).toHaveBeenCalledWith(['/explorer'], { queryParams: undefined });
    expect(isOpen()).toBe(false);
  });

  it('offers what was opened lately first, and opens it where it was', async () => {
    await signIn('admin');
    TestBed.inject(RecentService).add({
      kind: 'table',
      key: 'table:c-pg-analytics:public:orders',
      label: 'orders',
      hint: 'Table · Analytics warehouse',
      link: '/explorer',
      query: { connection: 'c-pg-analytics', schema: 'public', table: 'orders' },
    });
    await open('admin');
    expect(listed()['Recent']).toEqual(['orders']);
    key(el(fixture, 'input[aria-label="Search DataMine"]'), { key: 'Enter' });
    expect(navigate).toHaveBeenCalledWith(['/explorer'], {
      queryParams: { connection: 'c-pg-analytics', schema: 'public', table: 'orders' },
    });
  });

  it('closes with Escape or Ctrl+K, and does not open for someone signed out', async () => {
    await open('admin');
    key(document, { key: 'Escape' });
    expect(isOpen()).toBe(false);
    key(document, { key: 'k', ctrlKey: true });
    expect(isOpen()).toBe(true);
    key(document, { key: 'k', metaKey: true });
    expect(isOpen()).toBe(false);

    TestBed.inject(AuthService).logout(false);
    key(document, { key: 'k', ctrlKey: true });
    expect(isOpen()).toBe(false);
  });

  it('keeps a key typed before the search box has the focus, and gives the box the focus for the next', async () => {
    await open('admin');
    const box = el<HTMLInputElement>(fixture, 'input[aria-label="Search DataMine"]');
    box.blur();
    const typed = key(document, { key: 'u' });
    fixture.detectChanges();
    expect(typed.defaultPrevented).toBe(true);
    expect(box.value).toBe('u');
    expect(document.activeElement).toBe(box);
    expect(key(box, { key: 's' }).defaultPrevented).toBe(false); // the box takes the next keys itself
    expect(listed()['Navigate']).toEqual(expect.arrayContaining(['Users']));
  });
});
