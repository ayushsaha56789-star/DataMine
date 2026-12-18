// Demo-mode SQL workspace: the server's read-only check (the refusals people try) and a small query engine over
// the sample tables. Only used by the fake backend (npm run start:mock): real queries run on the database, and
// the real check is ReadOnlySql in datamine-dialect.

import { CellValue, DatabaseType, QueryColumn } from '../core/models';
import { SqlToken, tokenize } from '../core/sql-text';

/** The read-only check said no: 400, recorded as REFUSED. */
export class SqlRefused extends Error {}
/** The database said no: 400, recorded as FAILED. */
export class SqlFailed extends Error {}

export interface EngineTable {
  name: string;
  columns: { name: string; type: string }[];
  rows: number;
  /** The value of column {@code col} in row {@code row} (both from 0). */
  cell(row: number, col: number): CellValue;
}

export interface EngineContext {
  engine: DatabaseType;
  /** Where unqualified names are looked up. */
  schema: string;
  login: string;
  version: string | null;
  /** A table of a schema (null: the current one), or null when there is none. */
  table(schema: string | null, name: string): EngineTable | null;
}

export interface EngineResult {
  columns: QueryColumn[];
  rows: CellValue[][];
  /** Rows read: bigger scans take a little longer in the demo. */
  scanned: number;
  /** Seconds pg_sleep asked for. */
  sleep: number;
}

const words = (s: string) => new Set(s.split(/\s+/).filter(Boolean));
const ENGINES: DatabaseType[] = ['ORACLE', 'SQLSERVER', 'POSTGRESQL', 'DB2'];
const perEngine = <T>(f: (e: DatabaseType) => T) =>
  Object.fromEntries(ENGINES.map((e) => [e, f(e)])) as Record<DatabaseType, T>;

// ── The read-only check (the cases of ReadOnlySql a person is likely to type) ──
const KEYWORDS = words(
  'INSERT UPDATE DELETE MERGE INTO DROP CREATE ALTER GRANT REVOKE COMMIT ROLLBACK CALL EXEC EXECUTE',
);
const ENGINE_KEYWORDS: Record<DatabaseType, Set<string>> = {
  ORACLE: words(''),
  SQLSERVER: words(`TRUNCATE DENY BACKUP RESTORE DBCC KILL SHUTDOWN RECONFIGURE CHECKPOINT BULK OPENROWSET OPENQUERY
    OPENDATASOURCE SETUSER REVERT UPDATETEXT WRITETEXT RECEIVE SEND UPDLOCK XLOCK TABLOCKX`),
  POSTGRESQL: words('ANALYZE ANALYSE'),
  DB2: words(''),
};
const PAIRS: Record<DatabaseType, Set<string>> = {
  ORACLE: new Set(),
  SQLSERVER: new Set(['NEXT VALUE', 'ENABLE TRIGGER', 'DISABLE TRIGGER']),
  POSTGRESQL: new Set(),
  DB2: new Set(['NEXT VALUE']),
};
const ROUTINES: Record<DatabaseType, string[]> = {
  ORACLE: [
    'DBMS_SQL',
    'DBMS_SYS_SQL',
    'DBMS_SCHEDULER',
    'DBMS_JOB',
    'DBMS_LDAP',
    'DBMS_JAVA',
    'DBMS_PIPE',
    'DBMS_AQ*',
    'DBMS_NETWORK_ACL*',
    'UTL_HTTP',
    'UTL_TCP',
    'UTL_SMTP',
    'UTL_MAIL',
    'UTL_FILE',
    'UTL_INADDR',
    'HTTPURITYPE',
  ],
  SQLSERVER: [],
  POSTGRESQL: [
    'DBLINK*',
    'PG_TERMINATE_BACKEND',
    'PG_CANCEL_BACKEND',
    'PG_RELOAD_CONF',
    'PG_ROTATE_LOGFILE',
    'PG_LOGFILE_ROTATE',
    'PG_PROMOTE',
    'PG_SWITCH_WAL',
    'PG_CREATE_*',
    'PG_DROP_*',
    'PG_REPLICATION_*',
    'PG_LOGICAL_*',
    'PG_WAL_REPLAY_*',
    'PG_BACKUP_*',
    'PG_START_BACKUP',
    'PG_STOP_BACKUP',
    'PG_READ_FILE',
    'PG_READ_BINARY_FILE',
    'PG_LS_*',
    'PG_STAT_FILE',
    'PG_STAT_RESET*',
    'PG_FILE_*',
    'LO_IMPORT',
    'LO_EXPORT',
    'SET_CONFIG',
    'QUERY_TO_XML*',
    'TS_STAT',
  ],
  DB2: ['HTTPGET*', 'HTTPPOST*', 'HTTPPUT*', 'HTTPDELETE*', 'HTTPHEAD*'],
};
const LEADS: Record<DatabaseType, string[]> = {
  ORACLE: ['SELECT', 'WITH'],
  SQLSERVER: ['SELECT', 'WITH'],
  POSTGRESQL: ['SELECT', 'EXPLAIN', 'SHOW', 'TABLE', 'VALUES', 'WITH'],
  DB2: ['SELECT', 'VALUES', 'WITH'],
};

const WORDISH = new Set(['kw', 'warn', 'fn', 'type', 'word']);
const isWord = (t: SqlToken | undefined): t is SqlToken => !!t && WORDISH.has(t.kind);
const isName = (t: SqlToken | undefined): t is SqlToken => !!t && (WORDISH.has(t.kind) || t.kind === 'id');

function unquote(t: SqlToken): string {
  const s = t.text;
  if (s.startsWith('"')) return s.slice(1, -1).replace(/""/g, '"');
  if (s.startsWith('[')) return s.slice(1, -1).replace(/]]/g, ']');
  return s;
}

function unclosed(t: SqlToken, engine: DatabaseType): string | null {
  const s = t.text;
  if (t.kind === 'com') return s.startsWith('/*') && (s.length < 4 || !s.endsWith('*/')) ? 'a comment' : null;
  if (t.kind === 'id') {
    if (s.startsWith('"')) return /^"(?:[^"]|"")*"$/.test(s) ? null : 'a quoted name';
    return engine === 'SQLSERVER' && !s.endsWith(']') ? 'a [name]' : null;
  }
  if (t.kind !== 'str') return null;
  if (s.startsWith('$')) {
    const tag = /^\$\w*\$/.exec(s)?.[0] ?? '$$';
    return s.length >= 2 * tag.length && s.endsWith(tag) ? null : `a ${tag} string`;
  }
  if (/^[Qq]'/.test(s)) return s.length >= 5 && s.endsWith("]'") ? null : "a q'...' string";
  const closed = /^[Ee]'/.test(s) ? /^[Ee]'(?:[^'\\]|''|\\.)*'$/ : /^[A-Za-z]*'(?:[^']|'')*'$/;
  return closed.test(s) ? null : 'a string';
}

const notAllowed = (what: string) => `Only queries that read can run here: ${what} is not allowed`;
const describe = (list: string[]) =>
  list.length === 1 ? list[0] : `${list.slice(0, -1).join(', ')} or ${list[list.length - 1]}`;
const routine = (engine: DatabaseType, name: string) =>
  ['NEXTVAL', 'SETVAL', ...ROUTINES[engine]].some((p) =>
    p.endsWith('*') ? name.startsWith(p.slice(0, -1)) : name === p,
  );

/** The statement as the server would run it, or SqlRefused with the server's message. */
export function guard(engine: DatabaseType, sql: string): string {
  const all = tokenize(sql);
  for (const t of all) {
    const open = unclosed(t, engine);
    if (open) throw new SqlRefused(`The query has ${open} that is never closed`);
  }
  const toks = all.filter((t) => t.kind !== 'ws' && t.kind !== 'com');
  let first = 0;
  let last = toks.length - 1;
  while (first <= last && toks[first].kind === 'semi') first++;
  while (last >= first && toks[last].kind === 'semi') last--;
  if (first > last) throw new SqlRefused('Type a query to run');
  for (let i = first; i <= last; i++) {
    if (toks[i].kind === 'semi') throw new SqlRefused("Run one statement at a time: a ';' may only end the query");
  }
  let k = first;
  while (k < last && toks[k].text === '(') k++;
  const lead = toks[k];
  if (!isWord(lead) || !LEADS[engine].includes(lead.text.toUpperCase())) {
    throw new SqlRefused(
      `Only queries that read can run here: start with ${describe(LEADS[engine])}` +
        (isWord(lead) ? ` (not ${lead.text.toUpperCase()})` : ''),
    );
  }
  let previous: SqlToken | null = null;
  for (let i = first; i <= last; i++) {
    const t = toks[i];
    if (isWord(t)) {
      const w = t.text.toUpperCase();
      if (KEYWORDS.has(w) || ENGINE_KEYWORDS[engine].has(w)) {
        throw new SqlRefused(
          `${notAllowed(w)} (a table or column with this name works in double quotes` +
            `${engine === 'SQLSERVER' ? ' or brackets' : ''})`,
        );
      }
      const pair = previous && isWord(previous) ? `${previous.text.toUpperCase()} ${w}` : '';
      if (PAIRS[engine].has(pair)) throw new SqlRefused(notAllowed(pair));
    }
    if (isName(t)) {
      const name = (t.kind === 'id' ? unquote(t) : t.text).toUpperCase();
      if (routine(engine, name)) throw new SqlRefused(`${notAllowed(name)}: it acts outside the query`);
    }
    previous = t;
  }
  return sql.slice(toks[first].start, toks[last].end);
}

// ── Messages in each database's words ──────────────────────────
const fold = (engine: DatabaseType, name: string) =>
  engine === 'POSTGRESQL' ? name.toLowerCase() : engine === 'SQLSERVER' ? name : name.toUpperCase();

const DEMO_LIMIT =
  'The demo answers queries on one table: columns, COUNT, SUM, AVG, MIN and MAX, with WHERE, GROUP BY, ' +
  'HAVING, ORDER BY and a row limit. Joins, subqueries and WITH need a real database.';

function syntaxError(engine: DatabaseType, t: SqlToken | undefined): SqlFailed {
  const near = t ? t.text : '';
  switch (engine) {
    case 'POSTGRESQL':
      return new SqlFailed(t ? `ERROR: syntax error at or near "${near}"` : 'ERROR: syntax error at end of input');
    case 'ORACLE':
      return new SqlFailed('ORA-00933: SQL command not properly ended');
    case 'SQLSERVER':
      return new SqlFailed(t ? `Incorrect syntax near '${near}'.` : 'Incorrect syntax near the end of the query.');
    case 'DB2':
      return new SqlFailed(
        `An unexpected token "${t ? near : 'END-OF-STATEMENT'}" was found. SQLCODE=-104, SQLSTATE=42601`,
      );
  }
}

function noTable(engine: DatabaseType, schema: string | null, name: string, current: string): SqlFailed {
  const full = (schema ? `${schema}.` : '') + name;
  switch (engine) {
    case 'POSTGRESQL':
      return new SqlFailed(`ERROR: relation "${fold(engine, full)}" does not exist`);
    case 'ORACLE':
      return new SqlFailed('ORA-00942: table or view does not exist');
    case 'SQLSERVER':
      return new SqlFailed(`Invalid object name '${full}'.`);
    case 'DB2':
      return new SqlFailed(
        `"${(schema ?? current).toUpperCase()}.${name.toUpperCase()}" is an undefined name. SQLCODE=-204, SQLSTATE=42704`,
      );
  }
}

function noColumn(engine: DatabaseType, name: string): SqlFailed {
  switch (engine) {
    case 'POSTGRESQL':
      return new SqlFailed(`ERROR: column "${name}" does not exist`);
    case 'ORACLE':
      return new SqlFailed(`ORA-00904: "${name}": invalid identifier`);
    case 'SQLSERVER':
      return new SqlFailed(`Invalid column name '${name}'.`);
    case 'DB2':
      return new SqlFailed(`"${name}" is not valid in the context where it is used. SQLCODE=-206, SQLSTATE=42703`);
  }
}

function noFunction(engine: DatabaseType, name: string): SqlFailed {
  switch (engine) {
    case 'POSTGRESQL':
      return new SqlFailed(`ERROR: function ${name.toLowerCase()} does not exist`);
    case 'ORACLE':
      return new SqlFailed(`ORA-00904: "${name.toUpperCase()}": invalid identifier`);
    case 'SQLSERVER':
      return new SqlFailed(`'${name.toLowerCase()}' is not a recognized built-in function name.`);
    case 'DB2':
      return new SqlFailed(
        `No authorized routine named "${name.toUpperCase()}" of type "FUNCTION" having compatible arguments ` +
          'was found. SQLCODE=-440, SQLSTATE=42884',
      );
  }
}

function notGrouped(engine: DatabaseType, table: string, column: string): SqlFailed {
  switch (engine) {
    case 'POSTGRESQL':
      return new SqlFailed(
        `ERROR: column "${table}.${column}" must appear in the GROUP BY clause or be used in an aggregate function`,
      );
    case 'ORACLE':
      return new SqlFailed('ORA-00979: not a GROUP BY expression');
    case 'SQLSERVER':
      return new SqlFailed(
        `Column '${table}.${column}' is invalid in the select list because it is not contained in either an ` +
          'aggregate function or the GROUP BY clause.',
      );
    case 'DB2':
      return new SqlFailed(
        `An expression starting with "${column}" specified in a SELECT clause, HAVING clause, or ORDER BY clause ` +
          'is not specified in the GROUP BY clause. SQLCODE=-119, SQLSTATE=42803',
      );
  }
}

const AGG_IN_WHERE: Record<DatabaseType, string> = {
  POSTGRESQL: 'ERROR: aggregate functions are not allowed in WHERE',
  ORACLE: 'ORA-00934: group function is not allowed here',
  SQLSERVER:
    'An aggregate may not appear in the WHERE clause unless it is in a subquery contained in a HAVING clause or a ' +
    'select list.',
  DB2: 'Use of the column function is invalid. SQLCODE=-120, SQLSTATE=42903',
};
const DIVIDE_BY_ZERO: Record<DatabaseType, string> = {
  POSTGRESQL: 'ERROR: division by zero',
  ORACLE: 'ORA-01476: divisor is equal to zero',
  SQLSERVER: 'Divide by zero error encountered.',
  DB2: 'Division by zero was attempted. SQLCODE=-801, SQLSTATE=22012',
};
const DISTINCT_ORDER: Record<DatabaseType, string> = {
  POSTGRESQL: 'ERROR: for SELECT DISTINCT, ORDER BY expressions must appear in select list',
  ORACLE: 'ORA-01791: not a SELECTed expression',
  SQLSERVER: 'ORDER BY items must appear in the select list if SELECT DISTINCT is specified.',
  DB2: 'ORDER BY clause is invalid because it refers to a column not in the result. SQLCODE=-214, SQLSTATE=42822',
};
const NEEDS_FROM: Partial<Record<DatabaseType, string>> = {
  ORACLE: 'ORA-00923: FROM keyword not found where expected',
  DB2: 'An unexpected token "END-OF-STATEMENT" was found. SQLCODE=-104, SQLSTATE=42601',
};

// ── Parsed query ───────────────────────────────────────────────
type AggName = 'COUNT' | 'SUM' | 'AVG' | 'MIN' | 'MAX';
/** Every value expression keeps its source text: Oracle names result columns after it, EXPLAIN prints it. */
interface Lit {
  k: 'lit';
  v: CellValue;
  text: string;
}
interface Col {
  k: 'col';
  qual: string | null;
  name: string;
  quoted: boolean;
  /** The table column, once resolved. */
  idx: number;
  text: string;
}
interface Agg {
  k: 'agg';
  fn: AggName;
  arg: Expr | null;
  distinct: boolean;
  slot: number;
  text: string;
}
interface Fn {
  k: 'fn';
  fn: string;
  args: Expr[];
  text: string;
}
interface Op {
  k: 'op';
  op: string;
  a: Expr;
  b: Expr;
  text: string;
}
interface Neg {
  k: 'neg';
  a: Expr;
  text: string;
}
interface Rownum {
  k: 'rownum';
  text: string;
}
type Expr = Lit | Col | Agg | Fn | Op | Neg | Rownum;

type Cond =
  | { k: 'and' | 'or'; a: Cond; b: Cond }
  | { k: 'not'; a: Cond }
  | { k: 'cmp'; op: string; a: Expr; b: Expr }
  | { k: 'null'; a: Expr; not: boolean }
  | { k: 'like'; a: Expr; pattern: Expr; not: boolean; ci: boolean }
  | { k: 'in'; a: Expr; list: Expr[]; not: boolean }
  | { k: 'between'; a: Expr; lo: Expr; hi: Expr; not: boolean }
  | { k: 'truth'; a: Expr };

type Item = { star: true; qual: string | null } | { star: false; expr: Expr; alias: string | null };

interface Order {
  expr: Expr;
  desc: boolean;
  nulls: 'FIRST' | 'LAST' | null;
  /** Sorts by this output column (a position or an alias). */
  out: number | null;
}

interface Query {
  kind: 'select';
  explain: boolean;
  distinct: boolean;
  items: Item[];
  from: { schema: string | null; name: string; alias: string | null } | null;
  where: Cond | null;
  whereText: string;
  groupBy: Expr[];
  having: Cond | null;
  orderBy: Order[];
  limit: number | null;
  offset: number;
  aggs: Agg[];
}

const AGGS = new Set<string>(['COUNT', 'SUM', 'AVG', 'MIN', 'MAX']);
/** Functions the demo knows: [fewest, most] arguments, and the engines that have them. */
const FUNCS: Record<string, [number, number, DatabaseType[] | null]> = {
  UPPER: [1, 1, null],
  LOWER: [1, 1, null],
  LENGTH: [1, 1, ['ORACLE', 'POSTGRESQL', 'DB2']],
  LEN: [1, 1, ['SQLSERVER']],
  TRIM: [1, 1, null],
  LTRIM: [1, 1, null],
  RTRIM: [1, 1, null],
  SUBSTR: [2, 3, ['ORACLE', 'POSTGRESQL', 'DB2']],
  SUBSTRING: [2, 3, ['SQLSERVER', 'POSTGRESQL', 'DB2']],
  CONCAT: [2, 20, null],
  ROUND: [1, 2, null],
  ABS: [1, 1, null],
  FLOOR: [1, 1, null],
  CEIL: [1, 1, ['ORACLE', 'POSTGRESQL', 'DB2']],
  CEILING: [1, 1, ['SQLSERVER', 'POSTGRESQL', 'DB2']],
  COALESCE: [1, 20, null],
  NVL: [2, 2, ['ORACLE', 'DB2']],
  ISNULL: [2, 2, ['SQLSERVER']],
  IFNULL: [2, 2, ['DB2']],
  NOW: [0, 0, ['POSTGRESQL']],
  GETDATE: [0, 0, ['SQLSERVER']],
  VERSION: [0, 0, ['POSTGRESQL']],
  CURRENT_SCHEMA: [0, 0, ['POSTGRESQL']],
  PG_SLEEP: [1, 1, ['POSTGRESQL']],
};
/** Words that are values without parentheses. */
const NILADIC: Record<DatabaseType, Set<string>> = {
  POSTGRESQL: words('CURRENT_DATE CURRENT_TIMESTAMP LOCALTIMESTAMP CURRENT_USER SESSION_USER USER CURRENT_SCHEMA'),
  ORACLE: words('SYSDATE SYSTIMESTAMP CURRENT_DATE CURRENT_TIMESTAMP LOCALTIMESTAMP USER'),
  SQLSERVER: words('CURRENT_TIMESTAMP CURRENT_USER SESSION_USER @@VERSION'),
  DB2: words('CURRENT_DATE CURRENT_TIMESTAMP CURRENT_USER SESSION_USER USER CURRENT_SCHEMA'),
};
/** Keywords that end an expression: meeting one where a value belongs is a syntax error, not a demo limit. */
const STRUCTURAL = words(`SELECT FROM WHERE GROUP BY ORDER HAVING AND OR NOT IS NULL LIKE ILIKE IN BETWEEN AS ON
  LIMIT OFFSET FETCH FIRST NEXT ROWS ROW ONLY TOP DISTINCT ALL ASC DESC NULLS LAST`);

class Parser {
  private i = 0;
  private noAggs = false;
  private inAgg = false;
  readonly aggs: Agg[] = [];

  constructor(
    private readonly t: SqlToken[],
    private readonly sql: string,
    private readonly engine: DatabaseType,
  ) {}

  private peek(o = 0): SqlToken | undefined {
    return this.t[this.i + o];
  }
  private word(o = 0): string | null {
    const t = this.peek(o);
    return isWord(t) ? t.text.toUpperCase() : null;
  }
  private at(p: string, o = 0): boolean {
    const t = this.peek(o);
    return !!t && t.kind !== 'str' && t.kind !== 'id' && t.text === p;
  }
  /** A two-character operator such as <= or ||, written without a space. */
  private at2(p: string): boolean {
    const a = this.peek();
    const b = this.peek(1);
    return !!a && !!b && a.text === p[0] && b.text === p[1] && a.end === b.start;
  }
  private eat(w: string): boolean {
    if (this.word() !== w) return false;
    this.i++;
    return true;
  }
  private eatP(p: string): boolean {
    if (!this.at(p)) return false;
    this.i++;
    return true;
  }
  private need(w: string): void {
    if (!this.eat(w)) this.fail();
  }
  private needP(p: string): void {
    if (!this.eatP(p)) this.fail();
  }
  private textFrom(start: number): string {
    return this.sql.slice(this.t[start].start, this.t[this.i - 1].end);
  }
  fail(): never {
    const t = this.peek();
    const w = isWord(t) ? t.text.toUpperCase() : null;
    if (t && ((w && !STRUCTURAL.has(w) && t.kind !== 'word') || t.text === '(' || t.text === ',')) {
      throw new SqlFailed(DEMO_LIMIT);
    }
    throw syntaxError(this.engine, t);
  }

  statement(): Query | { kind: 'show'; name: string } {
    if (this.engine === 'POSTGRESQL' && this.eat('SHOW')) {
      const t = this.peek();
      if (!isName(t)) this.fail();
      this.i++;
      if (this.peek()) this.fail();
      return { kind: 'show', name: unquote(t).toLowerCase() };
    }
    const explain = this.engine === 'POSTGRESQL' && this.eat('EXPLAIN');
    const q: Query = {
      kind: 'select',
      explain,
      distinct: false,
      items: [],
      from: null,
      where: null,
      whereText: '',
      groupBy: [],
      having: null,
      orderBy: [],
      limit: null,
      offset: 0,
      aggs: this.aggs,
    };
    if (this.engine === 'POSTGRESQL' && this.eat('TABLE')) {
      q.items.push({ star: true, qual: null });
      q.from = this.tableRef();
      this.tail(q);
      return q;
    }
    if (this.word() === 'WITH' || this.word() === 'VALUES' || this.at('(')) throw new SqlFailed(DEMO_LIMIT);
    this.need('SELECT');
    if (this.eat('DISTINCT')) q.distinct = true;
    else this.eat('ALL');
    if (this.engine === 'SQLSERVER' && this.eat('TOP')) {
      const paren = this.eatP('(');
      q.limit = this.count();
      if (paren) this.needP(')');
      if (this.word() === 'PERCENT' || this.word() === 'WITH') throw new SqlFailed(DEMO_LIMIT);
    }
    do q.items.push(this.item());
    while (this.eatP(','));
    if (this.eat('FROM')) q.from = this.tableRef();
    if (this.eat('WHERE')) {
      const start = this.i;
      this.noAggs = true;
      q.where = this.cond();
      this.noAggs = false;
      q.whereText = this.textFrom(start);
    }
    if (this.eat('GROUP')) {
      this.need('BY');
      this.noAggs = true;
      do q.groupBy.push(this.expr());
      while (this.eatP(','));
      this.noAggs = false;
    }
    if (this.eat('HAVING')) q.having = this.cond();
    this.tail(q);
    return q;
  }

  /** ORDER BY and the row limits, in each engine's syntax. */
  private tail(q: Query): void {
    if (this.eat('ORDER')) {
      this.need('BY');
      do q.orderBy.push(this.order());
      while (this.eatP(','));
    }
    if (this.word() === 'LIMIT' && this.engine !== 'ORACLE' && this.engine !== 'SQLSERVER') {
      this.i++;
      q.limit = this.count();
      if (this.eat('OFFSET')) q.offset = this.count();
    }
    if (this.eat('OFFSET')) {
      q.offset = this.count();
      if (!this.eat('ROWS')) this.eat('ROW');
    }
    if (this.eat('FETCH')) {
      if (!this.eat('FIRST')) this.need('NEXT');
      q.limit = this.word() === 'ROW' || this.word() === 'ROWS' ? 1 : this.count();
      if (!this.eat('ROWS')) this.need('ROW');
      this.need('ONLY');
    }
    if (this.peek()) this.fail();
  }

  private count(): number {
    const t = this.peek();
    if (t?.kind !== 'num' || !/^\d+$/.test(t.text)) this.fail();
    this.i++;
    return Number(t.text);
  }

  private ident(): { name: string; quoted: boolean } {
    const t = this.peek();
    if (!isName(t)) this.fail();
    this.i++;
    return { name: unquote(t), quoted: t.kind === 'id' };
  }

  private tableRef(): Query['from'] {
    if (this.at('(')) throw new SqlFailed(DEMO_LIMIT);
    let schema: string | null = null;
    let name = this.ident().name;
    if (this.eatP('.')) {
      schema = name;
      name = this.ident().name;
      if (this.at('.')) throw new SqlFailed(DEMO_LIMIT);
    }
    let alias: string | null = null;
    if (this.eat('AS')) alias = this.ident().name;
    else if (this.peek()?.kind === 'word' || this.peek()?.kind === 'id') alias = this.ident().name;
    if (this.at(',')) throw new SqlFailed(DEMO_LIMIT);
    return { schema, name, alias };
  }

  private item(): Item {
    if (this.eatP('*')) return { star: true, qual: null };
    if (isName(this.peek()) && this.at('.', 1) && this.at('*', 2)) {
      const qual = this.ident().name;
      this.i += 2;
      return { star: true, qual };
    }
    const expr = this.expr();
    let alias: string | null = null;
    if (this.eat('AS') || this.peek()?.kind === 'word' || this.peek()?.kind === 'id') {
      const a = this.ident();
      alias = a.quoted ? a.name : fold(this.engine, a.name);
    }
    return { star: false, expr, alias };
  }

  private order(): Order {
    const expr = this.expr();
    let desc = false;
    if (this.eat('DESC')) desc = true;
    else this.eat('ASC');
    let nulls: Order['nulls'] = null;
    if (this.eat('NULLS')) {
      if (this.eat('FIRST')) nulls = 'FIRST';
      else {
        this.need('LAST');
        nulls = 'LAST';
      }
    }
    return { expr, desc, nulls, out: null };
  }

  // conditions: OR < AND < NOT < predicate
  private cond(): Cond {
    let c = this.andCond();
    while (this.eat('OR')) c = { k: 'or', a: c, b: this.andCond() };
    return c;
  }
  private andCond(): Cond {
    let c = this.notCond();
    while (this.eat('AND')) c = { k: 'and', a: c, b: this.notCond() };
    return c;
  }
  private notCond(): Cond {
    if (this.eat('NOT')) return { k: 'not', a: this.notCond() };
    if (this.at('(')) {
      // "( condition )", unless the parentheses only group a value, as in (a + 1) > 2
      const start = this.i;
      const aggs = this.aggs.length;
      try {
        this.i++;
        const c = this.cond();
        this.needP(')');
        if (!this.atComparison()) return c;
      } catch {
        /* a value in parentheses */
      }
      this.i = start;
      this.aggs.length = aggs;
    }
    return this.predicate();
  }
  private atComparison(): boolean {
    const w = this.word();
    return (
      ['=', '<', '>', '!'].some((p) => this.at(p)) ||
      w === 'IS' ||
      w === 'LIKE' ||
      w === 'ILIKE' ||
      w === 'IN' ||
      w === 'BETWEEN' ||
      (w === 'NOT' && ['LIKE', 'ILIKE', 'IN', 'BETWEEN'].includes(this.word(1) ?? ''))
    );
  }
  private predicate(): Cond {
    const a = this.expr();
    for (const op of ['<=', '>=', '<>', '!=']) {
      if (this.at2(op)) {
        this.i += 2;
        return { k: 'cmp', op: op === '!=' ? '<>' : op, a, b: this.expr() };
      }
    }
    for (const op of ['=', '<', '>']) {
      if (this.eatP(op)) return { k: 'cmp', op, a, b: this.expr() };
    }
    if (this.eat('IS')) {
      const not = this.eat('NOT');
      this.need('NULL');
      return { k: 'null', a, not };
    }
    const not = this.eat('NOT');
    if (this.word() === 'LIKE' || (this.word() === 'ILIKE' && this.engine === 'POSTGRESQL')) {
      const ci = this.word() === 'ILIKE' || this.engine === 'SQLSERVER';
      this.i++;
      return { k: 'like', a, pattern: this.expr(), not, ci };
    }
    if (this.eat('IN')) {
      this.needP('(');
      if (this.word() === 'SELECT') throw new SqlFailed(DEMO_LIMIT);
      const list: Expr[] = [];
      do list.push(this.expr());
      while (this.eatP(','));
      this.needP(')');
      return { k: 'in', a, list, not };
    }
    if (this.eat('BETWEEN')) {
      const lo = this.expr();
      this.need('AND');
      return { k: 'between', a, lo, hi: this.expr(), not };
    }
    if (not) this.fail();
    return { k: 'truth', a };
  }

  // values: || < + - < * / < unary < primary
  expr(): Expr {
    const start = this.i;
    let e = this.additive();
    while (this.at2('||')) {
      this.i += 2;
      e = { k: 'op', op: '||', a: e, b: this.additive(), text: '' };
      e.text = this.textFrom(start);
    }
    return e;
  }
  private additive(): Expr {
    const start = this.i;
    let e = this.term();
    while (this.at('+') || this.at('-')) {
      const op = this.peek()!.text;
      this.i++;
      e = { k: 'op', op, a: e, b: this.term(), text: '' };
      e.text = this.textFrom(start);
    }
    return e;
  }
  private term(): Expr {
    const start = this.i;
    let e = this.unary();
    while (this.at('*') || this.at('/') || this.at('%')) {
      const op = this.peek()!.text;
      this.i++;
      e = { k: 'op', op, a: e, b: this.unary(), text: '' };
      e.text = this.textFrom(start);
    }
    return e;
  }
  private unary(): Expr {
    const start = this.i;
    if (this.eatP('-')) {
      const a = this.unary();
      return { k: 'neg', a, text: this.textFrom(start) };
    }
    this.eatP('+');
    return this.primary();
  }
  private primary(): Expr {
    const start = this.i;
    const t = this.peek();
    if (!t) this.fail();
    if (t.kind === 'num') {
      this.i++;
      return { k: 'lit', v: Number(t.text), text: t.text };
    }
    if (t.kind === 'str') {
      this.i++;
      return { k: 'lit', v: stringValue(t.text), text: t.text };
    }
    if (this.eatP('(')) {
      if (this.word() === 'SELECT') throw new SqlFailed(DEMO_LIMIT);
      const e = this.expr();
      this.needP(')');
      return { ...e, text: this.textFrom(start) };
    }
    const w = this.word();
    if (w === 'NULL' || w === 'TRUE' || w === 'FALSE') {
      this.i++;
      return { k: 'lit', v: w === 'NULL' ? null : w === 'TRUE', text: w };
    }
    if ((w === 'DATE' || w === 'TIMESTAMP') && this.peek(1)?.kind === 'str') {
      this.i += 2;
      return { k: 'lit', v: stringValue(this.t[this.i - 1].text), text: this.textFrom(start) };
    }
    if (w === 'ROWNUM' && this.engine === 'ORACLE') {
      this.i++;
      return { k: 'rownum', text: 'ROWNUM' };
    }
    if (w && this.at('(', 1)) {
      if (AGGS.has(w)) return this.aggregate(w as AggName, start);
      const f = FUNCS[w];
      if (!f) throw new SqlFailed(DEMO_LIMIT);
      if (f[2] && !f[2].includes(this.engine)) throw noFunction(this.engine, w);
      this.i += 2;
      const args: Expr[] = [];
      if (!this.at(')')) {
        do args.push(this.expr());
        while (this.eatP(','));
      }
      this.needP(')');
      if (args.length < f[0] || args.length > f[1]) throw noFunction(this.engine, w);
      return { k: 'fn', fn: w, args, text: this.textFrom(start) };
    }
    if (
      w === 'CURRENT' &&
      this.engine === 'DB2' &&
      ['DATE', 'TIMESTAMP', 'SCHEMA', 'USER'].includes(this.word(1) ?? '')
    ) {
      this.i += 2;
      return { k: 'fn', fn: `CURRENT_${this.word(-1)}`, args: [], text: this.textFrom(start) };
    }
    if (w && NILADIC[this.engine].has(w)) {
      this.i++;
      return { k: 'fn', fn: w, args: [], text: t.text };
    }
    if (isName(t) && !(w && STRUCTURAL.has(w))) {
      const first = this.ident();
      if (this.eatP('.')) {
        const second = this.ident();
        return {
          k: 'col',
          qual: first.name,
          name: second.name,
          quoted: second.quoted,
          idx: -1,
          text: this.textFrom(start),
        };
      }
      return { k: 'col', qual: null, name: first.name, quoted: first.quoted, idx: -1, text: t.text };
    }
    this.fail();
  }
  private aggregate(fn: AggName, start: number): Expr {
    if (this.noAggs) throw new SqlFailed(AGG_IN_WHERE[this.engine]);
    if (this.inAgg) throw new SqlFailed(DEMO_LIMIT);
    this.i += 2;
    let arg: Expr | null = null;
    let distinct = false;
    if (!(fn === 'COUNT' && this.eatP('*'))) {
      distinct = this.eat('DISTINCT');
      if (!distinct) this.eat('ALL');
      this.inAgg = true;
      arg = this.expr();
      this.inAgg = false;
    }
    this.needP(')');
    const a: Agg = { k: 'agg', fn, arg, distinct, slot: this.aggs.length, text: this.textFrom(start) };
    this.aggs.push(a);
    return a;
  }
}

function stringValue(text: string): string {
  if (text.startsWith('$')) {
    const tag = /^\$\w*\$/.exec(text)?.[0] ?? '$$';
    return text.slice(tag.length, -tag.length);
  }
  if (/^[Qq]'/.test(text)) return text.slice(3, -2);
  const body = text.slice(text.indexOf("'") + 1, -1).replace(/''/g, "'");
  return /^[Ee]'/.test(text) ? body.replace(/\\(.)/g, '$1') : body;
}

// ── Values ─────────────────────────────────────────────────────
interface Row {
  get(col: number): CellValue;
  rownum: number;
  aggs: CellValue[] | null;
}

function compare(a: CellValue, b: CellValue, ci: boolean): number | null {
  if (a === null || b === null) return null;
  const x = typeof a === 'boolean' ? (a ? 1 : 0) : a;
  const y = typeof b === 'boolean' ? (b ? 1 : 0) : b;
  if (typeof x === 'number' && typeof y === 'number') return x - y;
  if (typeof x === 'number' && typeof y === 'string' && y.trim() !== '' && !isNaN(Number(y))) return x - Number(y);
  if (typeof y === 'number' && typeof x === 'string' && x.trim() !== '' && !isNaN(Number(x))) return Number(x) - y;
  let s = String(x);
  let t = String(y);
  if (ci) {
    s = s.toLowerCase();
    t = t.toLowerCase();
  }
  return s < t ? -1 : s > t ? 1 : 0;
}

const pad = (n: number, w = 2) => String(n).padStart(w, '0');
function timestamp(d: Date): string {
  return (
    `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ` +
    `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`
  );
}
const tidy = (n: number) => Number(n.toPrecision(15));
const roundTo = (n: number, scale: number | null) => (scale === null ? tidy(n) : Number(n.toFixed(scale)));

class Evaluator {
  sleep = 0;

  constructor(private readonly x: EngineContext) {}

  private failNumber(v: CellValue): never {
    const s = String(v);
    throw new SqlFailed(
      {
        POSTGRESQL: `ERROR: invalid input syntax for type numeric: "${s}"`,
        ORACLE: 'ORA-01722: invalid number',
        SQLSERVER: `Conversion failed when converting the varchar value '${s}' to data type int.`,
        DB2: 'Invalid character found in a character string argument of the function "DECFLOAT". SQLCODE=-420, SQLSTATE=22018',
      }[this.x.engine],
    );
  }

  num(v: CellValue): number | null {
    if (v === null) return null;
    if (typeof v === 'number') return v;
    if (typeof v === 'boolean') return v ? 1 : 0;
    if (v.trim() === '' || isNaN(Number(v))) this.failNumber(v);
    return Number(v);
  }

  value(e: Expr, r: Row): CellValue {
    switch (e.k) {
      case 'lit':
        return e.v;
      case 'col':
        return r.get(e.idx);
      case 'rownum':
        return r.rownum;
      case 'agg':
        return r.aggs ? r.aggs[e.slot] : null;
      case 'neg': {
        const v = this.num(this.value(e.a, r));
        return v === null ? null : -v;
      }
      case 'op':
        return this.op(e.op, this.value(e.a, r), this.value(e.b, r));
      case 'fn':
        return this.fn(
          e.fn,
          e.args.map((a) => this.value(a, r)),
        );
    }
  }

  private op(op: string, a: CellValue, b: CellValue): CellValue {
    const engine = this.x.engine;
    if (op === '||' || (op === '+' && engine === 'SQLSERVER' && (typeof a === 'string' || typeof b === 'string'))) {
      if (engine === 'ORACLE') return `${a ?? ''}${b ?? ''}` || null;
      return a === null || b === null ? null : `${a}${b}`;
    }
    const x = this.num(a);
    const y = this.num(b);
    if (x === null || y === null) return null;
    switch (op) {
      case '+':
        return tidy(x + y);
      case '-':
        return tidy(x - y);
      case '*':
        return tidy(x * y);
      default:
        if (y === 0) throw new SqlFailed(DIVIDE_BY_ZERO[engine]);
        if (op === '%') return x % y;
        return Number.isInteger(x) && Number.isInteger(y) && engine !== 'ORACLE' ? Math.trunc(x / y) : tidy(x / y);
    }
  }

  private fn(name: string, v: CellValue[]): CellValue {
    const s = (i: number) => (v[i] === null ? null : String(v[i]));
    switch (name) {
      case 'UPPER':
        return s(0)?.toUpperCase() ?? null;
      case 'LOWER':
        return s(0)?.toLowerCase() ?? null;
      case 'LENGTH':
        return s(0)?.length ?? null;
      case 'LEN':
        return s(0)?.replace(/\s+$/, '').length ?? null;
      case 'TRIM':
        return s(0)?.trim() ?? null;
      case 'LTRIM':
        return s(0)?.replace(/^\s+/, '') ?? null;
      case 'RTRIM':
        return s(0)?.replace(/\s+$/, '') ?? null;
      case 'SUBSTR':
      case 'SUBSTRING': {
        const text = s(0);
        const from = this.num(v[1]);
        const len = v.length > 2 ? this.num(v[2]) : null;
        if (text === null || from === null || (v.length > 2 && len === null)) return null;
        const at = Math.max(0, from - 1);
        return len === null ? text.slice(at) : text.slice(at, Math.max(at, from - 1 + len));
      }
      case 'CONCAT':
        return v.map((x) => (x === null ? '' : String(x))).join('');
      case 'ROUND': {
        const n = this.num(v[0]);
        const d = v.length > 1 ? (this.num(v[1]) ?? 0) : 0;
        return n === null ? null : tidy(Math.round(n * 10 ** d) / 10 ** d);
      }
      case 'ABS': {
        const n = this.num(v[0]);
        return n === null ? null : Math.abs(n);
      }
      case 'FLOOR': {
        const n = this.num(v[0]);
        return n === null ? null : Math.floor(n);
      }
      case 'CEIL':
      case 'CEILING': {
        const n = this.num(v[0]);
        return n === null ? null : Math.ceil(n);
      }
      case 'COALESCE':
      case 'NVL':
      case 'ISNULL':
      case 'IFNULL':
        return v.find((x) => x !== null) ?? null;
      case 'NOW':
      case 'GETDATE':
      case 'SYSDATE':
      case 'SYSTIMESTAMP':
      case 'CURRENT_TIMESTAMP':
      case 'LOCALTIMESTAMP':
        return timestamp(new Date());
      case 'CURRENT_DATE':
        return timestamp(new Date()).slice(0, 10);
      case 'VERSION':
      case '@@VERSION':
        return this.x.version ?? `${this.x.engine} (demo)`;
      case 'CURRENT_USER':
      case 'SESSION_USER':
      case 'USER':
        return fold(this.x.engine, this.x.login);
      case 'CURRENT_SCHEMA':
        return this.x.schema;
      case 'PG_SLEEP':
        this.sleep += Math.max(0, this.num(v[0]) ?? 0);
        return '';
      default:
        throw noFunction(this.x.engine, name);
    }
  }

  /** true, false or null (unknown), as SQL's three-valued logic has it. */
  test(c: Cond, r: Row): boolean | null {
    const ci = this.x.engine === 'SQLSERVER';
    switch (c.k) {
      case 'and': {
        const a = this.test(c.a, r);
        if (a === false) return false;
        const b = this.test(c.b, r);
        return b === false ? false : a === null || b === null ? null : true;
      }
      case 'or': {
        const a = this.test(c.a, r);
        if (a === true) return true;
        const b = this.test(c.b, r);
        return b === true ? true : a === null || b === null ? null : false;
      }
      case 'not': {
        const a = this.test(c.a, r);
        return a === null ? null : !a;
      }
      case 'cmp': {
        const d = compare(this.value(c.a, r), this.value(c.b, r), ci);
        if (d === null) return null;
        return c.op === '='
          ? d === 0
          : c.op === '<>'
            ? d !== 0
            : c.op === '<'
              ? d < 0
              : c.op === '<='
                ? d <= 0
                : c.op === '>'
                  ? d > 0
                  : d >= 0;
      }
      case 'null':
        return (this.value(c.a, r) === null) !== c.not;
      case 'like': {
        const a = this.value(c.a, r);
        const p = this.value(c.pattern, r);
        if (a === null || p === null) return null;
        return likeRegex(String(p), c.ci).test(String(a)) !== c.not;
      }
      case 'in': {
        const a = this.value(c.a, r);
        if (a === null) return null;
        let unknown = false;
        for (const e of c.list) {
          const d = compare(a, this.value(e, r), ci);
          if (d === 0) return !c.not;
          if (d === null) unknown = true;
        }
        return unknown ? null : c.not;
      }
      case 'between': {
        const a = this.value(c.a, r);
        const lo = compare(a, this.value(c.lo, r), ci);
        const hi = compare(a, this.value(c.hi, r), ci);
        if (lo === null || hi === null) return null;
        return (lo >= 0 && hi <= 0) !== c.not;
      }
      case 'truth': {
        const v = this.value(c.a, r);
        if (v === null) return null;
        if (typeof v === 'boolean') return v;
        return this.num(v) !== 0;
      }
    }
  }
}

const likeCache = new Map<string, RegExp>();
function likeRegex(pattern: string, ci: boolean): RegExp {
  const key = (ci ? 'i:' : 's:') + pattern;
  let re = likeCache.get(key);
  if (!re) {
    const body = pattern
      .replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      .replace(/%/g, '[\\s\\S]*')
      .replace(/_/g, '[\\s\\S]');
    re = new RegExp(`^${body}$`, ci ? 'i' : '');
    if (likeCache.size > 200) likeCache.clear();
    likeCache.set(key, re);
  }
  return re;
}

// ── Types of result columns ────────────────────────────────────
interface TypeInfo {
  type: string;
  kind: string;
}
const NUMERIC_KINDS = new Set(['INTEGER', 'BIGINT', 'DECIMAL', 'DOUBLE']);
const NAMES = perEngine((e) => ({
  count: { POSTGRESQL: 'int8', ORACLE: 'NUMBER', SQLSERVER: 'int', DB2: 'INTEGER' }[e],
  decimal: { POSTGRESQL: 'numeric', ORACLE: 'NUMBER', SQLSERVER: 'decimal', DB2: 'DECIMAL' }[e],
  int: { POSTGRESQL: 'int4', ORACLE: 'NUMBER', SQLSERVER: 'int', DB2: 'INTEGER' }[e],
  text: { POSTGRESQL: 'text', ORACLE: 'VARCHAR2', SQLSERVER: 'varchar', DB2: 'VARCHAR' }[e],
  ts: { POSTGRESQL: 'timestamptz', ORACLE: 'DATE', SQLSERVER: 'datetime', DB2: 'TIMESTAMP' }[e],
  date: { POSTGRESQL: 'date', ORACLE: 'DATE', SQLSERVER: 'date', DB2: 'DATE' }[e],
  bool: { POSTGRESQL: 'bool', ORACLE: 'NUMBER', SQLSERVER: 'bit', DB2: 'BOOLEAN' }[e],
}));

/** The canonical kind of a column type, as the server's dialects map it. */
export function kindOfType(type: string): string {
  const t = type.toUpperCase();
  if (/^(BIGINT|INT8|BIGSERIAL)\b/.test(t)) return 'BIGINT';
  if (/^(INTEGER|INT|INT4|INT2|SMALLINT|TINYINT|SERIAL)\b/.test(t)) return 'INTEGER';
  const n = /^NUMBER(?:\((\d+)(?:,\s*(-?\d+))?\))?$/.exec(t);
  if (n) return n[1] && (!n[2] || n[2] === '0') ? (Number(n[1]) > 9 ? 'BIGINT' : 'INTEGER') : 'DECIMAL';
  if (/^(NUMERIC|DECIMAL|DEC|MONEY|SMALLMONEY|DECFLOAT)\b/.test(t)) return 'DECIMAL';
  if (/^(FLOAT|REAL|DOUBLE|BINARY_DOUBLE|BINARY_FLOAT|FLOAT8|FLOAT4)\b/.test(t)) return 'DOUBLE';
  if (/^(BOOLEAN|BOOL|BIT)\b/.test(t)) return 'BOOLEAN';
  if (/^(TIMESTAMP|DATETIME|SMALLDATETIME)/.test(t)) return 'TIMESTAMP';
  if (/^DATE\b/.test(t)) return 'DATE';
  if (/^(CLOB|NCLOB|DBCLOB|TEXT|NTEXT)\b/.test(t) || /\(MAX\)/.test(t)) return 'CLOB';
  if (/^(UUID|UNIQUEIDENTIFIER)\b/.test(t)) return 'UUID';
  if (/^(BLOB|BYTEA|VARBINARY|BINARY|RAW)\b/.test(t)) return 'BLOB';
  if (t === 'VOID') return 'OTHER';
  return 'VARCHAR';
}

function typeOf(e: Expr, table: EngineTable | null, engine: DatabaseType): TypeInfo {
  const n = NAMES[engine];
  switch (e.k) {
    case 'lit':
      if (typeof e.v === 'number')
        return Number.isInteger(e.v) ? { type: n.int, kind: 'INTEGER' } : { type: n.decimal, kind: 'DECIMAL' };
      if (typeof e.v === 'boolean') return { type: n.bool, kind: 'BOOLEAN' };
      return { type: n.text, kind: 'VARCHAR' };
    case 'col': {
      const type = table!.columns[e.idx].type;
      return { type, kind: kindOfType(type) };
    }
    case 'rownum':
      return { type: 'NUMBER', kind: 'DECIMAL' };
    case 'agg':
      if (e.fn === 'COUNT') return { type: n.count, kind: 'BIGINT' };
      if (e.fn === 'SUM' || e.fn === 'AVG') return { type: n.decimal, kind: 'DECIMAL' };
      return typeOf(e.arg!, table, engine);
    case 'neg':
      return typeOf(e.a, table, engine);
    case 'op': {
      if (e.op === '||') return { type: n.text, kind: 'VARCHAR' };
      const a = typeOf(e.a, table, engine);
      const b = typeOf(e.b, table, engine);
      if (engine === 'SQLSERVER' && e.op === '+' && (a.kind === 'VARCHAR' || b.kind === 'VARCHAR'))
        return { type: n.text, kind: 'VARCHAR' };
      const ints = (k: string) => k === 'INTEGER' || k === 'BIGINT';
      return ints(a.kind) && ints(b.kind) && e.op !== '/' ? a : { type: n.decimal, kind: 'DECIMAL' };
    }
    case 'fn':
      switch (e.fn) {
        case 'LENGTH':
        case 'LEN':
          return { type: n.int, kind: 'INTEGER' };
        case 'ROUND':
        case 'ABS':
        case 'FLOOR':
        case 'CEIL':
        case 'CEILING':
        case 'COALESCE':
        case 'NVL':
        case 'ISNULL':
        case 'IFNULL':
          return typeOf(e.args[0], table, engine);
        case 'NOW':
        case 'GETDATE':
        case 'SYSDATE':
        case 'SYSTIMESTAMP':
        case 'CURRENT_TIMESTAMP':
        case 'LOCALTIMESTAMP':
          return { type: n.ts, kind: 'TIMESTAMP' };
        case 'CURRENT_DATE':
          return { type: n.date, kind: 'DATE' };
        case 'PG_SLEEP':
          return { type: 'void', kind: 'OTHER' };
        default:
          return { type: n.text, kind: 'VARCHAR' };
      }
  }
}

/** Digits after the point a column type keeps: 2 for NUMERIC(12,2), 0 for integers, null when unknown. */
function scaleOf(t: TypeInfo): number | null {
  if (t.kind === 'INTEGER' || t.kind === 'BIGINT') return 0;
  const m = /\(\s*\d+\s*,\s*(\d+)\s*\)/.exec(t.type);
  return m ? Number(m[1]) : null;
}

/** The name a database gives a result column that has no alias. */
function autoName(e: Expr, position: number, table: EngineTable | null, engine: DatabaseType): string {
  if (e.k === 'col') return table!.columns[e.idx].name;
  switch (engine) {
    case 'POSTGRESQL':
      if (e.k === 'agg') return e.fn.toLowerCase();
      if (e.k === 'fn') return e.fn.toLowerCase();
      return '?column?';
    case 'ORACLE':
      return e.text.replace(/\s+/g, '').toUpperCase();
    case 'SQLSERVER':
      return `column ${position}`;
    case 'DB2':
      return String(position);
  }
}

// ── Running a query ────────────────────────────────────────────
const SCAN_LIMIT = 3_000_000;
const GROUP_LIMIT = 100_000;

function walkExpr(e: Expr, f: (e: Expr) => void): void {
  f(e);
  if (e.k === 'agg' && e.arg) walkExpr(e.arg, f);
  else if (e.k === 'op') {
    walkExpr(e.a, f);
    walkExpr(e.b, f);
  } else if (e.k === 'neg') walkExpr(e.a, f);
  else if (e.k === 'fn') e.args.forEach((a) => walkExpr(a, f));
}
function condExprs(c: Cond | null): Expr[] {
  if (!c) return [];
  switch (c.k) {
    case 'and':
    case 'or':
      return [...condExprs(c.a), ...condExprs(c.b)];
    case 'not':
      return condExprs(c.a);
    case 'cmp':
      return [c.a, c.b];
    case 'like':
      return [c.a, c.pattern];
    case 'in':
      return [c.a, ...c.list];
    case 'between':
      return [c.a, c.lo, c.hi];
    case 'null':
    case 'truth':
      return [c.a];
  }
}
/** Column references outside aggregates. */
function bareColumns(e: Expr, out: Col[] = []): Col[] {
  if (e.k === 'col') out.push(e);
  else if (e.k === 'op') {
    bareColumns(e.a, out);
    bareColumns(e.b, out);
  } else if (e.k === 'neg') bareColumns(e.a, out);
  else if (e.k === 'fn') e.args.forEach((a) => bareColumns(a, out));
  return out;
}
/** The most rows "ROWNUM <= n" (Oracle) lets through, when the WHERE clause says so at the top. */
function rownumCap(c: Cond | null): number | null {
  if (!c) return null;
  if (c.k === 'and') {
    const a = rownumCap(c.a);
    const b = rownumCap(c.b);
    return a === null ? b : b === null ? a : Math.min(a, b);
  }
  if (c.k === 'cmp' && c.a.k === 'rownum' && c.b.k === 'lit' && typeof c.b.v === 'number') {
    if (c.op === '<=') return Math.max(0, Math.floor(c.b.v));
    if (c.op === '<') return Math.max(0, Math.ceil(c.b.v) - 1);
    if (c.op === '=') return c.b.v === 1 ? 1 : 0;
  }
  return null;
}

/**
 * Runs one read-only statement (already through {@link guard}) and returns up to {@code fetch} rows, so the
 * caller can tell whether there were more.
 */
export function runQuery(x: EngineContext, statement: string, fetch: number): EngineResult {
  const engine = x.engine;
  const tokens = tokenize(statement).filter((t) => t.kind !== 'ws' && t.kind !== 'com');
  const parsed = new Parser(tokens, statement, engine).statement();
  const ev = new Evaluator(x);

  if (parsed.kind === 'show') {
    const value =
      parsed.name === 'search_path'
        ? `${/^[a-z_][a-z0-9_]*$/.test(x.schema) ? x.schema : `"${x.schema}"`}, public`
        : parsed.name === 'server_version'
          ? (/\d+(\.\d+)*/.exec(x.version ?? '')?.[0] ?? '17.2')
          : parsed.name === 'timezone'
            ? 'UTC'
            : null;
    if (value === null) throw new SqlFailed(`ERROR: unrecognized configuration parameter "${parsed.name}"`);
    return {
      columns: [{ name: parsed.name, type: 'text', kind: 'CLOB', numeric: false }],
      rows: [[value]],
      scanned: 0,
      sleep: 0,
    };
  }
  const q = parsed;

  // the table
  let table: EngineTable | null = null;
  const from = q.from;
  const dual =
    !!from &&
    ((engine === 'ORACLE' && !from.schema && from.name.toUpperCase() === 'DUAL') ||
      (engine === 'DB2' && from.schema?.toUpperCase() === 'SYSIBM' && from.name.toUpperCase() === 'SYSDUMMY1'));
  if (from && !dual) {
    table = x.table(from.schema, from.name);
    if (!table) throw noTable(engine, from.schema, from.name, x.schema);
  } else if (!from && NEEDS_FROM[engine]) {
    throw new SqlFailed(NEEDS_FROM[engine]!);
  }
  const tableName = table?.name ?? '';
  const qualifiers = [from?.alias, from?.name, from?.schema && `${from.schema}.${from.name}`]
    .filter((s): s is string => !!s)
    .map((s) => s.toLowerCase());

  // output aliases for ORDER BY: a position, or an alias of the select list
  const aliases = q.items.map((it) => (it.star ? null : (it.alias?.toLowerCase() ?? null)));
  for (const o of q.orderBy) {
    if (o.expr.k === 'lit' && typeof o.expr.v === 'number') o.out = o.expr.v - 1;
    else if (o.expr.k === 'col' && !o.expr.qual) {
      const a = aliases.indexOf(o.expr.name.toLowerCase());
      if (a >= 0 && !q.items.some((it) => it.star)) o.out = a;
    }
  }

  // resolve column names
  const resolve = (e: Expr) =>
    walkExpr(e, (n) => {
      if (n.k !== 'col') return;
      const shown = n.quoted ? n.name : fold(engine, n.name);
      if (n.qual && !qualifiers.includes(n.qual.toLowerCase())) {
        throw new SqlFailed(
          {
            POSTGRESQL: `ERROR: missing FROM-clause entry for table "${fold(engine, n.qual)}"`,
            ORACLE: `ORA-00904: "${n.qual.toUpperCase()}"."${shown}": invalid identifier`,
            SQLSERVER: `The multi-part identifier "${n.qual}.${n.name}" could not be bound.`,
            DB2: `"${n.qual.toUpperCase()}.${shown}" is an undefined name. SQLCODE=-206, SQLSTATE=42703`,
          }[engine],
        );
      }
      const cols = table?.columns ?? [];
      let idx = cols.findIndex((c) => c.name === n.name);
      if (idx < 0) idx = cols.findIndex((c) => c.name.toLowerCase() === n.name.toLowerCase());
      if (idx < 0) throw noColumn(engine, shown);
      n.idx = idx;
    });
  q.items.forEach((it) => !it.star && resolve(it.expr));
  condExprs(q.where).forEach(resolve);
  q.groupBy.forEach(resolve);
  condExprs(q.having).forEach(resolve);
  for (const o of q.orderBy) {
    if (o.out === null) resolve(o.expr);
    else if (o.out < 0 || o.out >= outputWidth(q, table)) {
      throw new SqlFailed(
        {
          POSTGRESQL: `ERROR: ORDER BY position ${o.out + 1} is not in select list`,
          ORACLE: 'ORA-01785: ORDER BY item must be the number of a SELECT-list expression',
          SQLSERVER: `The ORDER BY position number ${o.out + 1} is out of range of the number of items in the select list.`,
          DB2: `The ORDER BY clause is invalid. SQLCODE=-208, SQLSTATE=42707`,
        }[engine],
      );
    }
  }
  for (const it of q.items) {
    if (it.star && it.qual && !qualifiers.includes(it.qual.toLowerCase()))
      throw noTable(engine, null, it.qual, x.schema);
    if (it.star && !table) {
      throw new SqlFailed(
        engine === 'POSTGRESQL'
          ? 'ERROR: SELECT * with no tables specified is not valid'
          : 'Must specify table to select from.',
      );
    }
  }

  // the result's columns
  const grouped = q.groupBy.length > 0 || q.aggs.length > 0;
  const outExprs: Expr[] = [];
  const columns: QueryColumn[] = [];
  for (const it of q.items) {
    if (it.star) {
      table!.columns.forEach((c, idx) => {
        outExprs.push({ k: 'col', qual: null, name: c.name, quoted: true, idx, text: c.name });
        const kind = kindOfType(c.type);
        columns.push({ name: c.name, type: c.type, kind, numeric: NUMERIC_KINDS.has(kind) });
      });
    } else {
      outExprs.push(it.expr);
      const t = typeOf(it.expr, table, engine);
      columns.push({
        name: it.alias ?? autoName(it.expr, columns.length + 1, table, engine),
        type: t.type,
        kind: t.kind,
        numeric: NUMERIC_KINDS.has(t.kind),
      });
    }
  }

  // every column outside an aggregate must be grouped
  if (grouped) {
    const groupedIdx = new Set(q.groupBy.filter((g): g is Col => g.k === 'col').map((g) => g.idx));
    const groupTexts = new Set(q.groupBy.map((g) => g.text.replace(/\s+/g, '').toLowerCase()));
    const check = (e: Expr) => {
      if (groupTexts.has(e.text.replace(/\s+/g, '').toLowerCase())) return;
      for (const c of bareColumns(e)) {
        if (!groupedIdx.has(c.idx)) throw notGrouped(engine, fold(engine, tableName), table!.columns[c.idx].name);
      }
    };
    outExprs.forEach(check);
    condExprs(q.having).forEach(check);
    q.orderBy.filter((o) => o.out === null).forEach((o) => check(o.expr));
  }
  if (q.distinct) {
    for (const o of q.orderBy) {
      if (o.out !== null) continue;
      const same = outExprs.findIndex(
        (e) =>
          e.text.replace(/\s+/g, '').toLowerCase() === o.expr.text.replace(/\s+/g, '').toLowerCase() ||
          (e.k === 'col' && o.expr.k === 'col' && e.idx === o.expr.idx),
      );
      if (same < 0) throw new SqlFailed(DISTINCT_ORDER[engine]);
      o.out = same;
    }
  }

  const want = q.offset + Math.min(q.limit ?? Infinity, fetch);
  const total = table ? Math.min(table.rows, SCAN_LIMIT) : 1;
  const cap = rownumCap(q.where);
  if (q.explain) return explain(q, table, columns.length, total);

  // reading rows: one row object, its cells read once each
  let current = 0;
  const cache: CellValue[] = [];
  const seen: boolean[] = [];
  const scan: Row = {
    rownum: 0,
    aggs: null,
    get: (col) => {
      if (!seen[col]) {
        seen[col] = true;
        cache[col] = table!.cell(current, col);
      }
      return cache[col];
    },
  };
  const rowAt = (i: number, rownum: number, aggs: CellValue[] | null = null): Row => ({
    rownum,
    aggs,
    get: (col) => table!.cell(i, col),
  });

  const nullsHigh = engine !== 'SQLSERVER';
  const ci = engine === 'SQLSERVER';
  const order = (a: CellValue[], b: CellValue[]) => {
    for (let k = 0; k < q.orderBy.length; k++) {
      const o = q.orderBy[k];
      const x1 = a[k];
      const y1 = b[k];
      let d: number;
      if (x1 === null || y1 === null) {
        if (x1 === y1) continue;
        const nullsFirst = o.nulls ? o.nulls === 'FIRST' : nullsHigh === o.desc;
        d = (x1 === null ? -1 : 1) * (nullsFirst ? 1 : -1);
        return d;
      }
      d = compare(x1, y1, ci) ?? 0;
      if (d !== 0) return o.desc ? -d : d;
    }
    return 0;
  };

  let scanned = 0;
  let out: CellValue[][] = [];

  if (!grouped && !q.distinct) {
    // plain rows: keep the first rows, or the best rows of the ORDER BY
    const keep: { i: number; rownum: number; keys: CellValue[] }[] = [];
    let accepted = 0;
    for (let i = 0; i < total && want > 0; i++) {
      if (cap !== null && accepted >= cap) break;
      if (!q.orderBy.length && keep.length >= want) break;
      current = i;
      cache.length = 0;
      seen.length = 0;
      scanned++;
      scan.rownum = accepted + 1;
      if (q.where && ev.test(q.where, scan) !== true) continue;
      accepted++;
      if (!q.orderBy.length) {
        keep.push({ i, rownum: scan.rownum, keys: [] });
        continue;
      }
      const keys = q.orderBy.map((o) => ev.value(o.out !== null ? outExprs[o.out] : o.expr, scan));
      if (keep.length >= want && order(keys, keep[keep.length - 1].keys) >= 0) continue;
      let lo = 0;
      let hi = keep.length;
      while (lo < hi) {
        const mid = (lo + hi) >> 1;
        if (order(keep[mid].keys, keys) <= 0) lo = mid + 1;
        else hi = mid;
      }
      keep.splice(lo, 0, { i, rownum: scan.rownum, keys });
      if (keep.length > want) keep.pop();
    }
    out = keep.slice(q.offset, want).map((k) => {
      const r = table ? rowAt(k.i, k.rownum) : scan;
      return outExprs.map((e) => ev.value(e, r));
    });
  } else {
    // groups, or the distinct rows
    interface Group {
      first: number;
      rownum: number;
      counts: number[];
      sums: number[];
      bests: CellValue[];
      sets: (Set<string> | null)[];
    }
    const groups = new Map<string, Group>();
    const newGroup = (first: number, rownum: number): Group => ({
      first,
      rownum,
      counts: q.aggs.map(() => 0),
      sums: q.aggs.map(() => 0),
      bests: q.aggs.map(() => null),
      sets: q.aggs.map((a) => (a.distinct ? new Set<string>() : null)),
    });
    if (grouped && !q.groupBy.length) groups.set('', newGroup(-1, 0));
    let accepted = 0;
    const distinctRows: CellValue[][] = [];
    for (let i = 0; i < total; i++) {
      if (cap !== null && accepted >= cap) break;
      if (!grouped && !q.orderBy.length && distinctRows.length >= want) break;
      current = i;
      cache.length = 0;
      seen.length = 0;
      scanned++;
      scan.rownum = accepted + 1;
      if (q.where && ev.test(q.where, scan) !== true) continue;
      accepted++;
      if (!grouped) {
        const values = outExprs.map((e) => ev.value(e, scan));
        const key = JSON.stringify(values);
        if (!groups.has(key)) {
          if (groups.size >= GROUP_LIMIT)
            throw new SqlFailed(
              `The demo keeps at most ${GROUP_LIMIT.toLocaleString('en-US')} distinct rows: narrow the query`,
            );
          groups.set(key, newGroup(i, scan.rownum));
          distinctRows.push(values);
        }
        continue;
      }
      const key =
        q.groupBy.length === 1
          ? groupKey(ev.value(q.groupBy[0], scan))
          : q.groupBy.length
            ? JSON.stringify(q.groupBy.map((g) => ev.value(g, scan)))
            : '';
      let g = groups.get(key);
      if (!g) {
        if (groups.size >= GROUP_LIMIT)
          throw new SqlFailed(
            `The demo makes at most ${GROUP_LIMIT.toLocaleString('en-US')} groups: group by a column with fewer values`,
          );
        g = newGroup(i, scan.rownum);
        groups.set(key, g);
      }
      if (g.first < 0) {
        g.first = i;
        g.rownum = scan.rownum;
      }
      for (let a = 0; a < q.aggs.length; a++) {
        const agg = q.aggs[a];
        if (!agg.arg) {
          g.counts[a]++;
          continue;
        }
        const v = ev.value(agg.arg, scan);
        if (v === null) continue;
        const set = g.sets[a];
        if (set) {
          const k = JSON.stringify(v);
          if (set.has(k)) continue;
          set.add(k);
        }
        g.counts[a]++;
        if (agg.fn === 'SUM' || agg.fn === 'AVG') g.sums[a] += ev.num(v) ?? 0;
        else if (agg.fn === 'MIN' || agg.fn === 'MAX') {
          const best = g.bests[a];
          const d = best === null ? null : compare(v, best, ci);
          if (best === null || (d !== null && (agg.fn === 'MIN' ? d < 0 : d > 0))) g.bests[a] = v;
        }
      }
    }
    // sums keep the scale of what they add up, without the binary-fraction noise
    const scales = q.aggs.map((a) => (a.arg ? scaleOf(typeOf(a.arg, table, engine)) : 0));
    let entries: { values: CellValue[]; keys: CellValue[] }[];
    if (!grouped) {
      entries = distinctRows.map((values) => ({ values, keys: q.orderBy.map((o) => values[o.out!]) }));
    } else {
      entries = [];
      for (const g of groups.values()) {
        const aggs = q.aggs.map((agg, a): CellValue => {
          switch (agg.fn) {
            case 'COUNT':
              return g.counts[a];
            case 'SUM':
              return g.counts[a] ? roundTo(g.sums[a], scales[a]) : null;
            case 'AVG':
              return g.counts[a] ? tidy(roundTo(g.sums[a], scales[a]) / g.counts[a]) : null;
            default:
              return g.bests[a];
          }
        });
        const r: Row = g.first >= 0 && table ? rowAt(g.first, g.rownum, aggs) : { rownum: 0, aggs, get: () => null };
        if (q.having && ev.test(q.having, r) !== true) continue;
        const values = outExprs.map((e) => ev.value(e, r));
        entries.push({ values, keys: q.orderBy.map((o) => (o.out !== null ? values[o.out] : ev.value(o.expr, r))) });
      }
    }
    if (q.orderBy.length) entries.sort((a, b) => order(a.keys, b.keys));
    out = entries.slice(q.offset, want).map((e) => e.values);
  }

  return { columns, rows: out, scanned, sleep: ev.sleep };
}

const groupKey = (v: CellValue) =>
  v === null ? 'n' : typeof v === 'number' ? `d${v}` : typeof v === 'boolean' ? `b${v}` : `s${v}`;

function outputWidth(q: Query, table: EngineTable | null): number {
  return q.items.reduce((n, it) => n + (it.star ? (table?.columns.length ?? 0) : 1), 0);
}

/** A PostgreSQL-looking plan for EXPLAIN. */
function explain(q: Query, table: EngineTable | null, width: number, rows: number): EngineResult {
  const nodes: { title: string; details: string[] }[] = [];
  const est = q.where ? Math.max(1, Math.round(rows * 0.12)) : rows;
  const scanCost = rows * 0.0185 + (q.where ? rows * 0.0025 : 0);
  const w = 8 * Math.max(1, width) + 16;
  const cost = (from: number, to: number, n: number) =>
    `(cost=${from.toFixed(2)}..${to.toFixed(2)} rows=${n} width=${w})`;
  if (q.limit !== null)
    nodes.push({ title: `Limit  ${cost(0, Math.min(scanCost, q.limit * 0.02), q.limit)}`, details: [] });
  if (q.orderBy.length) {
    nodes.push({
      title: `Sort  ${cost(scanCost, scanCost * 1.4, est)}`,
      details: [`Sort Key: ${q.orderBy.map((o) => o.expr.text + (o.desc ? ' DESC' : '')).join(', ')}`],
    });
  }
  if (q.groupBy.length || q.aggs.length) {
    nodes.push({
      title: `${q.groupBy.length ? 'HashAggregate' : 'Aggregate'}  ${cost(scanCost, scanCost * 1.1, q.groupBy.length ? Math.max(1, Math.round(est / 50)) : 1)}`,
      details: q.groupBy.length ? [`Group Key: ${q.groupBy.map((g) => g.text).join(', ')}`] : [],
    });
  }
  nodes.push(
    table
      ? {
          title: `Seq Scan on ${table.name}  ${cost(0, scanCost, est)}`,
          details: q.where ? [`Filter: (${q.whereText})`] : [],
        }
      : { title: `Result  ${cost(0, 0.01, 1)}`, details: [] },
  );
  const lines: string[] = [];
  nodes.forEach((n, d) => {
    lines.push((d === 0 ? '' : ' '.repeat(6 * d - 4) + '->  ') + n.title);
    n.details.forEach((t) => lines.push(' '.repeat(d === 0 ? 2 : 6 * d + 2) + t));
  });
  return {
    columns: [{ name: 'QUERY PLAN', type: 'text', kind: 'CLOB', numeric: false }],
    rows: lines.map((l) => [l]),
    scanned: 0,
    sleep: 0,
  };
}
