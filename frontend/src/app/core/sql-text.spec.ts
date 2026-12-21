import { QueryColumn } from './models';
import { formatSql, highlight, lineOf, quoteIdent, statementAt, statements, toCsv, tokenize, toTsv } from './sql-text';

const kinds = (sql: string) =>
  tokenize(sql)
    .filter((t) => t.kind !== 'ws')
    .map((t) => `${t.kind}:${t.text}`);

describe('tokens', () => {
  it('tells keywords, functions, names, numbers and strings apart', () => {
    expect(kinds("SELECT count(*), name, 4.5e2 FROM t WHERE s = 'it''s'")).toEqual([
      'kw:SELECT',
      'fn:count',
      'punc:(',
      'punc:*',
      'punc:)',
      'punc:,',
      'word:name',
      'punc:,',
      'num:4.5e2',
      'kw:FROM',
      'word:t',
      'kw:WHERE',
      'word:s',
      'punc:=',
      "str:'it''s'",
    ]);
  });

  it('marks the words the server refuses', () => {
    expect(kinds('delete from t')[0]).toBe('warn:delete');
    expect(kinds('SELECT * INTO copy FROM t')).toContain('warn:INTO');
    expect(kinds('CAST(x AS VARCHAR2)')).toContain('type:VARCHAR2');
  });

  it('keeps strings, comments and quoted names whole, whatever they hold', () => {
    const one = (sql: string) => tokenize(sql).map((t) => t.kind);
    expect(one("'a;b -- c'")).toEqual(['str']);
    expect(one('/* ; SELECT */')).toEqual(['com']);
    expect(one('-- ; DELETE')).toEqual(['com']);
    expect(one('$$ a; b $$')).toEqual(['str']);
    expect(one('$fn$ a; $$ b $fn$')).toEqual(['str']);
    expect(one("q'[it's; fine]'")).toEqual(['str']);
    expect(one('"Order; Details"')).toEqual(['id']);
    expect(one('[Order Details]')).toEqual(['id']);
    expect(one("'never closed")).toEqual(['str']);
  });

  it('covers the whole text, in order', () => {
    const sql = 'SELECT a -- x\n, \'b\' FROM "T";\n';
    expect(
      tokenize(sql)
        .map((t) => t.text)
        .join(''),
    ).toBe(sql);
    for (const t of tokenize(sql)) expect(sql.slice(t.start, t.end)).toBe(t.text);
  });

  it('escapes HTML when it highlights', () => {
    const html = highlight("SELECT '<img src=x onerror=alert(1)>' & 1 FROM t");
    expect(html).not.toContain('<img');
    expect(html).toContain('&lt;img src=x onerror=alert(1)&gt;');
    expect(html).toContain('&amp;');
    expect(html).toContain('<span class="tk-kw">SELECT</span>');
  });
});

describe('statements', () => {
  const sql = "SELECT 1;\nSELECT ';' AS semi;\n\n;  ;\n  SELECT 2 -- last\n";

  it('splits at semicolons outside strings and comments, and leaves out empty ones', () => {
    const all = statements(sql);
    expect(all.map((s) => s.text)).toEqual(['SELECT 1', "SELECT ';' AS semi", 'SELECT 2 -- last']);
    for (const s of all) expect(sql.slice(s.start, s.end)).toBe(s.text);
    expect(statements('SELECT 1; -- done').map((s) => s.text)).toEqual(['SELECT 1']);
    expect(statements('  \n ')).toEqual([]);
  });

  it('finds the statement under the cursor, or the one just before it', () => {
    const [first, second, third] = statements(sql);
    expect(statementAt(sql, 3)).toEqual(first);
    expect(statementAt(sql, first.end + 1)).toEqual(first); // right after its ";"
    expect(statementAt(sql, second.start + 2)).toEqual(second);
    expect(statementAt(sql, sql.indexOf(';  ;'))).toEqual(second); // in the empty ones between
    expect(statementAt(sql, sql.length)).toEqual(third);
    expect(statementAt('', 0)).toBeNull();
  });

  it('counts lines from one', () => {
    expect(lineOf(sql, 0)).toBe(1);
    expect(lineOf(sql, sql.indexOf('SELECT 2'))).toBe(5);
    expect(lineOf(sql, 10_000)).toBe(6);
  });
});

describe('the formatter', () => {
  it('puts each clause on a line of its own, with the select list and conditions indented', () => {
    expect(
      formatSql(
        "select id, name from shop.customers c join shop.orders o on o.customer_id = c.id where c.country = 'DE' and o.total > 10 order by name",
      ),
    ).toBe(
      [
        'SELECT',
        '  id,',
        '  name',
        'FROM shop.customers c',
        'JOIN shop.orders o ON o.customer_id = c.id',
        "WHERE c.country = 'DE'",
        '  AND o.total > 10',
        'ORDER BY name',
      ].join('\n'),
    );
  });

  it('keeps strings, quoted names and comments as they were', () => {
    const out = formatSql('select \'two  spaces\',  "Mixed Case" from t -- keep me\nwhere x = 1');
    expect(out).toContain("'two  spaces'");
    expect(out).toContain('"Mixed Case"');
    expect(out).toContain('-- keep me');
  });

  it('formats every statement and keeps a final semicolon', () => {
    expect(formatSql('select 1 from t1; select 2 from t2;')).toBe('SELECT\n  1\nFROM t1;\n\nSELECT\n  2\nFROM t2;');
    expect(formatSql('select 1 from t1')).toBe('SELECT\n  1\nFROM t1');
    expect(formatSql('   ')).toBe('   ');
  });
});

describe('names in SQL', () => {
  it('quotes a name only when the engine needs it', () => {
    expect(quoteIdent('POSTGRESQL', 'orders')).toBe('orders');
    expect(quoteIdent('POSTGRESQL', 'Orders')).toBe('"Orders"');
    expect(quoteIdent('POSTGRESQL', 'order')).toBe('"order"');
    expect(quoteIdent('ORACLE', 'ORDERS')).toBe('ORDERS');
    expect(quoteIdent('ORACLE', 'orders')).toBe('"orders"');
    expect(quoteIdent('DB2', 'DATE')).toBe('"DATE"');
    expect(quoteIdent('SQLSERVER', 'Orders')).toBe('Orders');
    expect(quoteIdent('SQLSERVER', 'Order Details')).toBe('[Order Details]');
  });

  it('doubles the quote characters inside a quoted name', () => {
    expect(quoteIdent('POSTGRESQL', 'say "hi"')).toBe('"say ""hi"""');
    expect(quoteIdent('SQLSERVER', 'a]b')).toBe('[a]]b]');
  });
});

describe('CSV and TSV', () => {
  const col = (name: string, numeric = false): QueryColumn => ({ name, type: 'x', kind: 'x', numeric });

  it('writes CSV a spreadsheet opens as it is', () => {
    const csv = toCsv(
      [col('id', true), col('note'), col('amount', true)],
      [
        [1, 'plain', -5],
        [2, 'a, "quoted"\nline', 3.5],
        [3, null, null],
        [4, ' padded', 0],
      ],
    );
    expect(csv.charCodeAt(0)).toBe(0xfeff);
    expect(csv.slice(1).split('\r\n')).toEqual([
      'id,note,amount',
      '1,plain,-5',
      '2,"a, ""quoted""\nline",3.5',
      '3,,',
      '4," padded",0',
      '',
    ]);
  });

  it('keeps a spreadsheet from running text as a formula', () => {
    const csv = toCsv(
      [col('text'), col('number', true)],
      [
        ['=HYPERLINK("http://x")', '-5'],
        ['+1', '@sum'],
        ['-2', '=1'],
      ],
    );
    const rows = csv.slice(1).split('\r\n');
    expect(rows[1]).toBe(`"'=HYPERLINK(""http://x"")",-5`);
    expect(rows[2]).toBe("'+1,@sum");
    expect(rows[3]).toBe("'-2,=1");
  });

  it('writes TSV with tabs and new lines in values made spaces', () => {
    expect(
      toTsv(
        [col('a'), col('b')],
        [
          ['x\ty', 'line\r\nbreak'],
          [null, true],
        ],
      ),
    ).toBe('a\tb\nx y\tline break\n\ttrue');
  });
});
