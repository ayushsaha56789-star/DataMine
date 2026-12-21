import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';
import { MigrationsApi } from '../../core/api.services';
import { TableSpec, TransformType } from '../../core/models';
import { demoBackend, settle, signIn } from '../../../testing/demo';
import { TransformEditor } from './transform-editor';

// The demo's HR database (Oracle) has EMPLOYEES: ID (the key), FIRST_NAME, LAST_NAME, EMAIL, PHONE, SSN, HIRE_DATE,
// SALARY, DEPT_ID, ACTIVE_FLAG, STATUS and NOTES. Its e-mail addresses have spaces around them and capitals.
describe('the transform editor', () => {
  let catalogue: TransformType[];
  const transform = (name: string) => catalogue.find((t) => t.type === name)!;

  const open = async (spec: Partial<TableSpec> = {}, takenNames: string[] = []) => {
    const fixture = TestBed.createComponent(TransformEditor);
    const set = fixture.componentRef.setInput.bind(fixture.componentRef);
    set('connectionId', 'c-ora-hr');
    set('schema', 'HR');
    set('spec', { sourceTable: 'EMPLOYEES', ...spec });
    set('sourceType', 'ORACLE');
    set('targetType', 'POSTGRESQL');
    set('catalogue', catalogue);
    set('takenNames', takenNames);
    const saved: TableSpec[] = [];
    fixture.componentInstance.saved.subscribe((s) => saved.push(s));
    await settle(fixture);
    const editor = fixture.componentInstance;
    return {
      fixture,
      editor,
      saved,
      row: (name: string) => editor['rows']().find((r) => r.source === name)!,
      errors: () => editor['errors'](),
    };
  };

  beforeEach(async () => {
    TestBed.configureTestingModule({ providers: demoBackend() });
    await signIn('maya');
    catalogue = await firstValueFrom(TestBed.inject(MigrationsApi).transforms());
  });

  it('lists the source table’s columns with what was set before', async () => {
    const { editor, row } = await open({
      columns: [
        { source: 'email', transforms: [{ type: 'TRIM', side: 'BOTH' }] },
        { source: 'SSN', include: false },
      ],
    });
    expect(editor['rows']().map((r) => r.source)).toEqual([
      'ID',
      'FIRST_NAME',
      'LAST_NAME',
      'EMAIL',
      'PHONE',
      'SSN',
      'HIRE_DATE',
      'SALARY',
      'DEPT_ID',
      'ACTIVE_FLAG',
      'STATUS',
      'NOTES',
    ]);
    expect(row('ID').pk).toBe(true);
    expect(row('EMAIL').transforms).toEqual([{ type: 'TRIM', side: 'BOTH' }]); // names match in any case
    expect(row('SSN').include).toBe(false);
    expect(editor['changeCount']()).toBe(2);
    expect(editor['derivedTable']()).toBe('employees'); // PostgreSQL's names are lower case
  });

  it('offers only growing columns, numbers and dates, for incremental copies', async () => {
    const { editor } = await open();
    const growing = editor['growingColumns']().map((c) => c.name);
    expect(growing).toEqual(expect.arrayContaining(['ID', 'HIRE_DATE', 'DEPT_ID']));
    for (const name of ['EMAIL', 'STATUS', 'NOTES']) expect(growing).not.toContain(name);
  });

  it('adds transforms with their defaults, and moves and removes them', async () => {
    const { editor, row } = await open();
    editor.addTransform(row('EMAIL'), transform('TRIM'));
    editor.addTransform(row('EMAIL'), transform('LOWERCASE'));
    editor.addTransform(row('STATUS'), transform('MAP_VALUES'));
    expect(row('EMAIL').transforms).toEqual([{ type: 'TRIM', side: 'BOTH' }, { type: 'LOWERCASE' }]);
    expect(row('STATUS').transforms).toEqual([{ type: 'MAP_VALUES', mapping: { A: 'Active', I: 'Inactive' } }]);
    expect(editor['summary'](row('EMAIL').transforms[0])).toBe('Trim spaces: BOTH');

    editor.moveTransform(row('EMAIL'), 1, -1);
    expect(row('EMAIL').transforms.map((t) => t.type)).toEqual(['LOWERCASE', 'TRIM']);
    editor.moveTransform(row('EMAIL'), 0, -1); // already first: nothing moves
    expect(row('EMAIL').transforms.map((t) => t.type)).toEqual(['LOWERCASE', 'TRIM']);
    editor.removeTransform(row('EMAIL'), 0);
    expect(row('EMAIL').transforms.map((t) => t.type)).toEqual(['TRIM']);
    expect(editor['changeCount']()).toBe(2);
  });

  it('says what type a chain of transforms makes, unless a type is set', async () => {
    const { editor, row } = await open();
    editor.addTransform(row('PHONE'), transform('TRIM'));
    editor.addTransform(row('PHONE'), transform('TO_NUMBER'));
    expect(editor['outputHint'](row('PHONE'))).toBe('DECIMAL');
    row('PHONE').targetDataType = 'numeric(20)';
    expect(editor['outputHint'](row('PHONE'))).toBeNull();
  });

  it('keeps the key columns when all columns are left out', async () => {
    const { editor } = await open();
    editor.setAll(false);
    expect(
      editor['rows']()
        .filter((r) => r.include)
        .map((r) => r.source),
    ).toEqual(['ID']);
  });

  it('saves only what differs from a plain copy', async () => {
    const { editor, row, saved } = await open();
    editor.addTransform(row('EMAIL'), transform('TRIM'));
    editor.addTransform(row('EMAIL'), transform('LOWERCASE'));
    row('FIRST_NAME').target = ' given_name ';
    row('SALARY').targetDataType = 'numeric(14,2)';
    row('NOTES').include = false;
    editor.addComputed();
    editor['computedRows']()[0].target = 'full_name';
    editor.insertPlaceholder(editor['computedRows']()[0], 'FIRST_NAME');
    editor['computedRows']()[0].value += ' ';
    editor.insertPlaceholder(editor['computedRows']()[0], 'LAST_NAME');
    editor['whereClause'] = "  STATUS = 'A'  ";
    editor.save();

    expect(editor['errors']()).toEqual({});
    expect(saved).toEqual([
      {
        sourceTable: 'EMPLOYEES',
        targetTable: null,
        whereClause: "STATUS = 'A'",
        rowLimit: null,
        columns: [
          { source: 'FIRST_NAME', target: 'given_name' },
          { source: 'EMAIL', transforms: [{ type: 'TRIM', side: 'BOTH' }, { type: 'LOWERCASE' }] },
          { source: 'SALARY', targetDataType: 'NUMERIC(14,2)' },
          { source: 'NOTES', include: false },
        ],
        computedColumns: [
          { target: 'full_name', dataType: 'VARCHAR(200)', kind: 'TEMPLATE', value: '{FIRST_NAME} {LAST_NAME}' },
        ],
        incrementalColumn: null,
      },
    ]);
  });

  it('refuses settings that cannot work, and says where', async () => {
    const { editor, row, saved, errors } = await open({}, ['employees']);
    row('FIRST_NAME').target = 'name';
    row('LAST_NAME').target = 'NAME';
    editor.addTransform(row('NOTES'), transform('TRUNCATE')); // needs a length
    editor['whereClause'] = "STATUS = 'A'; DROP TABLE EMPLOYEES";
    editor['incrementalColumn'] = 'HIRE_DATE';
    editor['rowLimit'] = 100;
    editor.addComputed(); // a template with no name
    editor.save();

    expect(saved).toEqual([]);
    expect(errors()).toEqual({
      'col:LAST_NAME': '“NAME” is used twice on the target',
      'col:NOTES': 'Truncate needs “Max length”',
      'computed:0': 'Give the column a name',
      whereClause: 'A filter cannot contain ; or comments',
      targetTable: 'Another table of this migration already writes there',
      incrementalColumn: 'Remove the row limit: an incremental copy reads every new row',
    });
    expect(editor.isEditing(row('NOTES'), 0)).toBe(true); // the transform that needs a value opens
  });

  it('needs at least one column', async () => {
    const { editor, saved, errors } = await open();
    editor['rows']().forEach((r) => (r.include = false));
    editor.save();
    expect(errors()['columns']).toBe('Keep at least one column');
    expect(saved).toEqual([]);
  });

  it('previews the transforms on the table’s real rows', async () => {
    const { fixture, editor, row } = await open();
    editor.addTransform(row('EMAIL'), transform('TRIM'));
    editor.addTransform(row('EMAIL'), transform('LOWERCASE'));
    editor.runPreview();
    await settle(fixture);

    const preview = editor['preview']()!;
    expect(preview.targetTable).toBe('employees');
    expect(preview.rows.length).toBeGreaterThan(0);
    for (const r of preview.rows.filter((x) => x.before['EMAIL'] !== null)) {
      const email = r.after!['email'] as string;
      expect(email).toBe((r.before['EMAIL'] as string).trim().toLowerCase());
    }
  });
});
