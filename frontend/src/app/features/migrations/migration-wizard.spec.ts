import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { MigrationsApi } from '../../core/api.services';
import { ConfettiService, ToastService } from '../../core/ui.services';
import { demoBackend, settle, signIn } from '../../../testing/demo';
import { all, press, text } from '../../../testing/dom';
import { MigrationWizardPage } from './migration-wizard';
import { TransformEditor } from './transform-editor';

// The demo has "HR prod (Oracle)" (schemas HR and SALES_ARCHIVE; HR is its default) and "Analytics warehouse"
// (PostgreSQL: public, staging and hr_copy), and the migrations "HR nightly to analytics" and "Customer masking test",
// the second with settings on its tables. The demo backend keeps what a test creates until the file ends.
describe('the migration wizard', () => {
  const open = async (url = '/') => {
    await signIn('maya');
    const router = TestBed.inject(Router);
    await router.navigateByUrl(url); // the wizard reads the page's query parameters
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    const confetti = vi.spyOn(TestBed.inject(ConfettiService), 'burst').mockReturnValue(undefined);
    const fixture = TestBed.createComponent(MigrationWizardPage);
    await settle(fixture);
    return { fixture, wizard: fixture.componentInstance, navigate, confetti };
  };

  /** Presses a button (in the wizard's footer, unless a selector says where) and waits for the page. */
  const click = async (fixture: ComponentFixture<unknown>, label: string, selector = '.wizard-nav button') => {
    press(fixture, label, selector);
    await settle(fixture);
  };

  const tickTables = async (fixture: ComponentFixture<unknown>, ...names: string[]) => {
    for (const name of names) {
      const item = all(fixture, '.item').find((i) => i.querySelector('.mono')?.textContent?.trim() === name);
      item!.querySelector('input')!.click();
    }
    await settle(fixture);
  };

  /** Puts the wizard on a step with HR's tables going to the warehouse, as if the earlier steps were done. */
  const jumpTo = async (
    fixture: ComponentFixture<MigrationWizardPage>,
    step: number,
    tables: string[],
    schema = 'hr_copy',
  ) => {
    const w = fixture.componentInstance;
    w['sourceId'].set('c-ora-hr');
    w['sourceSchema'].set('HR');
    w['targetId'].set('c-pg-analytics');
    w['targetSchema'].set(schema);
    w['selected'].set(tables);
    w['step'].set(step);
    await settle(fixture);
  };

  const toasts = () =>
    TestBed.inject(ToastService)
      .toasts()
      .map((t) => [t.title, t.message]);

  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  it('walks from the source to the review, then creates and starts the migration', async () => {
    const { fixture, wizard, navigate, confetti } = await open();
    const forward = () => all(fixture, '.wizard-nav button').at(-1) as HTMLButtonElement;
    expect(forward().disabled).toBe(true); // nothing chosen yet

    await click(fixture, 'HR prod (Oracle)', '.tile');
    expect([wizard['sourceId'](), wizard['sourceSchema']()]).toEqual(['c-ora-hr', 'HR']); // its default schema
    await click(fixture, 'Next');

    await click(fixture, 'HR prod (Oracle)', '.tile');
    expect(text(fixture)).toContain('Source and target are the same schema');
    expect(forward().disabled).toBe(true);
    await click(fixture, 'Analytics warehouse', '.tile');
    await click(fixture, 'hr_copy', '.chip.clickable');
    expect([wizard['targetId'](), wizard['targetSchema']()]).toEqual(['c-pg-analytics', 'hr_copy']);
    await click(fixture, 'Next');

    expect(forward().disabled).toBe(true); // no tables yet
    await tickTables(fixture, 'EMPLOYEES', 'DEPARTMENTS');
    await click(fixture, 'Next');
    expect(text(fixture, '.route-summary')).toContain('2 tables');
    await click(fixture, 'Skip'); // nothing to reshape
    await click(fixture, 'Next'); // the options as they are
    expect(wizard['name']).toBe('HR → Analytics warehouse'); // a name is suggested

    await click(fixture, 'Create & start');
    expect(navigate).toHaveBeenCalledWith(['/migrations', expect.anything()]);
    const made = await firstValueFrom(TestBed.inject(MigrationsApi).get(navigate.mock.calls[0][0][1]));
    expect(made.name).toBe('HR → Analytics warehouse');
    expect(made.tables.map((t) => `${t.sourceTable} → ${t.targetTable}`).sort()).toEqual([
      'DEPARTMENTS → departments',
      'EMPLOYEES → employees',
    ]);
    expect(made.status).not.toBe('DRAFT');
    expect(confetti).toHaveBeenCalled();
    expect(toasts()).toContainEqual(['Migration started', 'HR → Analytics warehouse']);
  });

  it('saves a draft when it is not to start right away', async () => {
    const { fixture, wizard, navigate, confetti } = await open();
    await jumpTo(fixture, 5, ['JOBS']);
    wizard['name'] = 'Jobs, saved for later';
    wizard['startNow'].set(false);
    fixture.detectChanges();
    await click(fixture, 'Save draft');

    const made = await firstValueFrom(TestBed.inject(MigrationsApi).get(navigate.mock.calls[0][0][1]));
    expect(made.status).toBe('DRAFT');
    expect(confetti).not.toHaveBeenCalled();
    expect(toasts()).toContainEqual(['Migration saved as a draft', 'Jobs, saved for later']);
  });

  it('switches Replace to Insert or update when a table is copied incrementally', async () => {
    const { fixture, wizard } = await open();
    await jumpTo(fixture, 3, ['EMPLOYEES', 'JOBS']);
    expect(text(fixture, '.wizard-nav')).toContain('Skip');

    const employees = all(fixture, '.titem').find((t) => t.textContent!.includes('EMPLOYEES'))!;
    employees.querySelectorAll('button')[0].click(); // Customize
    await settle(fixture);
    const editor = fixture.debugElement.query(By.directive(TransformEditor)).componentInstance as TransformEditor;
    editor['incrementalColumn'] = 'HIRE_DATE';
    editor.save();
    await settle(fixture);

    expect(wizard['options']().loadMode).toBe('UPSERT'); // emptying the target would lose the earlier copies
    expect(toasts()).toContainEqual(['Load mode is now “insert or update”', 'Incremental copies add to the target']);
    expect(text(fixture, '.titem.custom')).toContain('new rows by HIRE_DATE');
    expect(text(fixture, '.route-summary')).toContain('1 customized');
    expect(text(fixture, '.wizard-nav')).toContain('Next');
    expect(fixture.debugElement.query(By.directive(TransformEditor))).toBeNull(); // the editor closed

    press(fixture, 'Reset', '.titem.custom button');
    expect(wizard['customized']()).toBe(0);
  });

  it('names the target tables as the target writes them, and says what each table changes', async () => {
    const { fixture, wizard } = await open();
    await jumpTo(fixture, 3, ['EMPLOYEES', 'JOBS']);
    expect(wizard['targetName']({ sourceTable: 'EMPLOYEES' })).toBe('employees'); // PostgreSQL's names are lower case
    wizard['setOption']('nameCase', 'UPPER');
    expect(wizard['targetName']({ sourceTable: 'EMPLOYEES' })).toBe('EMPLOYEES');
    expect(wizard['targetName']({ sourceTable: 'EMPLOYEES', targetTable: 'staff' })).toBe('staff');
    expect(wizard['takenNames']('EMPLOYEES')).toEqual(['JOBS']);

    expect(
      wizard['settingsOf']({
        sourceTable: 'EMPLOYEES',
        targetTable: 'staff',
        whereClause: "STATUS = 'A'",
        rowLimit: 100,
        columns: [
          { source: 'FIRST_NAME', target: 'given_name', transforms: [{ type: 'TRIM' }, { type: 'CAPITALIZE' }] },
          { source: 'SSN', include: false },
          { source: 'SALARY', targetDataType: 'NUMERIC(14,2)' },
        ],
        computedColumns: [{ target: 'copied_at', dataType: 'TIMESTAMP', kind: 'NOW', value: null }],
      }),
    ).toEqual([
      '→ staff',
      'filtered',
      'first 100 rows',
      '1 renamed',
      '1 dropped',
      '1 retyped',
      '2 transforms',
      '1 computed',
    ]);
  });

  it('starts from a copy of an existing migration', async () => {
    await signIn('maya');
    const page = await firstValueFrom(TestBed.inject(MigrationsApi).list({ search: 'Customer masking test' }));
    const { fixture, wizard } = await open(`/?from=${page.content[0].id}`);

    expect(wizard['step']()).toBe(5);
    expect(text(fixture)).toContain('Copy of “Customer masking test”');
    expect(wizard['name']).toBe('Customer masking test (copy)');
    expect(wizard['description']).toBe('Anonymised customers for the QA team');
    expect(wizard['selected']()).toEqual(['Customers', 'Products']);
    expect(wizard['options']()).toMatchObject({ maxErrorRows: 50, parallelism: 2 });
    const [customers, products] = wizard['tableSpecs']();
    expect(customers.targetTable).toBe('customers_masked'); // set by hand: kept
    expect(products.targetTable).toBeNull(); // the derived name: left to derive again
    expect(wizard['settingsOf'](customers)).toEqual([
      '→ customers_masked',
      '2 renamed',
      '1 retyped',
      '4 transforms',
      '1 computed',
    ]);
    expect(wizard['settingsOf'](products)).toEqual(['first 500 rows']);
  });

  it('fills in the source and its tables from a link', async () => {
    const { wizard } = await open('/?source=c-ora-hr&schema=HR&tables=EMPLOYEES,JOBS');
    expect(wizard['sourceId']()).toBe('c-ora-hr');
    expect(wizard['sourceSchema']()).toBe('HR');
    expect(wizard['selected']()).toEqual(['EMPLOYEES', 'JOBS']);
    expect(wizard['step']()).toBe(0);
  });

  it('ignores a link to a connection that does not exist', async () => {
    const { wizard } = await open('/?source=c-gone&schema=HR&tables=EMPLOYEES');
    expect(wizard['sourceId']()).toBeNull();
    expect(wizard['selected']()).toEqual([]);
  });

  it('shows what the server refuses, by table', async () => {
    const { fixture, wizard, navigate } = await open();
    await jumpTo(fixture, 5, ['EMPLOYEES', 'JOBS'], 'staging');
    wizard.saveSpec({ sourceTable: 'JOBS', whereClause: 'MIN_SALARY > 0; DELETE FROM JOBS' });
    wizard['name'] = 'HR nightly to analytics'; // taken
    await click(fixture, 'Create & start');

    expect(navigate).not.toHaveBeenCalled();
    expect(wizard['errors']()).toEqual({
      name: 'Another migration already has this name',
      'table:JOBS': 'whereClause: A filter cannot contain ; or comments',
    });
    expect(text(fixture, '.error-text')).toBe('Another migration already has this name');
    expect(text(fixture, '.callout.danger')).toContain('JOBS: whereClause: A filter cannot contain ; or comments');
  });

  it('asks for a name before sending anything', async () => {
    const { fixture, wizard, navigate } = await open();
    await jumpTo(fixture, 5, ['JOBS']);
    wizard['name'] = '   ';
    await click(fixture, 'Create & start');
    expect(wizard['errors']()).toEqual({ name: 'Give the migration a name' });
    expect(navigate).not.toHaveBeenCalled();
  });
});
