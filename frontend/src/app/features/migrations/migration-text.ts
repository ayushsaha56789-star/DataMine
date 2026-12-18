import { num, prettyEnum } from '../../core/format';
import { MigrationOptions, TableTask } from '../../core/models';

/** A migration's options as label and value, for its page and its report. */
export function optionRows(o: MigrationOptions): { label: string; value: string }[] {
  const yes = (b: boolean) => (b ? 'yes' : 'no');
  return [
    {
      label: 'Load mode',
      value:
        o.loadMode === 'APPEND' ? 'Append' : o.loadMode === 'UPSERT' ? 'Insert or update' : 'Replace (empty first)',
    },
    { label: 'Tables in parallel', value: String(o.parallelism) },
    { label: 'Rows per commit', value: num(o.chunkSize) },
    { label: 'Fetch size', value: num(o.fetchSize) },
    { label: 'Create missing tables', value: yes(o.createMissingTables) },
    { label: 'Name case', value: prettyEnum(o.nameCase) },
    { label: 'Indexes', value: yes(o.includeIndexes) },
    { label: 'Foreign keys', value: yes(o.applyForeignKeys) },
    { label: 'Move identity', value: yes(o.resetIdentity) },
    { label: 'Check row counts', value: yes(o.validateRowCounts) },
    { label: 'Compare data after each run', value: yes(!!o.compareAfterRun) },
    { label: 'Bad rows allowed', value: o.maxErrorRows ? `${num(o.maxErrorRows)} per table` : 'none (strict)' },
  ];
}

/** What a table's own settings change: a filter, a row limit, renamed or dropped columns, transforms. */
export function tableSettings(t: TableTask): string[] {
  const out: string[] = [];
  const cols = t.columns ?? [];
  if (t.whereClause) out.push('filter');
  if (t.rowLimit) out.push(`first ${num(t.rowLimit)} rows`);
  const dropped = cols.filter((c) => c.include === false).length;
  const renamed = cols.filter((c) => c.target).length;
  const transforms = cols.reduce((n, c) => n + (c.transforms?.length ?? 0), 0);
  if (renamed) out.push(`${renamed} renamed`);
  if (dropped) out.push(`${dropped} dropped`);
  if (transforms) out.push(`${transforms} transforms`);
  if (t.computedColumns?.length) out.push(`${t.computedColumns.length} computed`);
  return out;
}
