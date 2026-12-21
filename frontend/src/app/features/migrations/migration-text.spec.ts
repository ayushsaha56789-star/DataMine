import { MigrationOptions, TableTask } from '../../core/models';
import { optionRows, tableSettings } from './migration-text';

const OPTIONS: MigrationOptions = {
  chunkSize: 5000,
  fetchSize: 10000,
  parallelism: 4,
  loadMode: 'UPSERT',
  createMissingTables: true,
  nameCase: 'TARGET_DEFAULT',
  includeIndexes: true,
  applyForeignKeys: false,
  resetIdentity: true,
  validateRowCounts: true,
  maxErrorRows: 0,
};

describe('a migration’s options in words', () => {
  it('lists every option with its value', () => {
    const rows = Object.fromEntries(optionRows(OPTIONS).map((r) => [r.label, r.value]));
    expect(rows).toEqual({
      'Load mode': 'Insert or update',
      'Tables in parallel': '4',
      'Rows per commit': '5,000',
      'Fetch size': '10,000',
      'Create missing tables': 'yes',
      'Name case': 'Target Default',
      Indexes: 'yes',
      'Foreign keys': 'no',
      'Move identity': 'yes',
      'Check row counts': 'yes',
      'Compare data after each run': 'no',
      'Bad rows allowed': 'none (strict)',
    });
  });

  it('names each load mode and the bad rows allowed', () => {
    const value = (o: Partial<MigrationOptions>, label: string) =>
      optionRows({ ...OPTIONS, ...o }).find((r) => r.label === label)!.value;
    expect(value({ loadMode: 'APPEND' }, 'Load mode')).toBe('Append');
    expect(value({ loadMode: 'TRUNCATE_INSERT' }, 'Load mode')).toBe('Replace (empty first)');
    expect(value({ maxErrorRows: 1500 }, 'Bad rows allowed')).toBe('1,500 per table');
    expect(value({ compareAfterRun: true }, 'Compare data after each run')).toBe('yes');
  });
});

describe('what a table’s own settings change', () => {
  const task = (more: Partial<TableTask>) => ({ sourceTable: 'ORDERS', whereClause: null, ...more }) as TableTask;

  it('says nothing for a table copied as it is', () => {
    expect(tableSettings(task({}))).toEqual([]);
    expect(tableSettings(task({ columns: [{ source: 'ID' }, { source: 'NAME', include: true }] }))).toEqual([]);
  });

  it('counts filters, limits, renamed and dropped columns, transforms and computed columns', () => {
    expect(
      tableSettings(
        task({
          whereClause: "STATUS = 'OPEN'",
          rowLimit: 25000,
          columns: [
            { source: 'ID', target: 'order_id' },
            { source: 'NOTE', include: false },
            { source: 'EMAIL', transforms: [{ type: 'TRIM' }, { type: 'LOWERCASE' }] },
          ],
          computedColumns: [{ target: 'loaded_at', dataType: 'TIMESTAMP', kind: 'NOW' }],
        }),
      ),
    ).toEqual(['filter', 'first 25,000 rows', '1 renamed', '1 dropped', '2 transforms', '1 computed']);
  });
});
