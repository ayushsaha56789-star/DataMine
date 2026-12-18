// Demo-mode database catalogue: sample schemas, generated rows, type mapping and DDL text.
// Only used by the fake backend (npm run start:mock); the real logic lives in the Java engine.

import { CellValue, ColumnInfo, DatabaseType, NameCase, TableDetail } from '../core/models';

export type Kind = 'int' | 'bigint' | 'string' | 'decimal' | 'date' | 'timestamp' | 'bool' | 'text' | 'uuid';

export interface ColDef {
  name: string;
  kind: Kind;
  len?: number;
  p?: number;
  s?: number;
  nullable?: boolean;
  pk?: boolean;
  identity?: boolean;
  gen: (i: number) => CellValue;
}

export interface TableDef {
  name: string;
  rows: number;
  view?: boolean;
  remarks?: string;
  columns: ColDef[];
  indexes?: { name: string; unique: boolean; columns: string[] }[];
  fks?: { name: string; columns: string[]; refTable: string; refColumns: string[] }[];
}

// ── Deterministic pseudo-random values ─────────────────────────
export function rnd(seed: number): number {
  let x = (seed ^ 0x9e3779b9) >>> 0;
  x = Math.imul(x ^ (x >>> 16), 0x85ebca6b) >>> 0;
  x = Math.imul(x ^ (x >>> 13), 0xc2b2ae35) >>> 0;
  return ((x ^ (x >>> 16)) >>> 0) / 4294967296;
}
const pick = <T>(list: T[], seed: number): T => list[Math.floor(rnd(seed) * list.length)];

const FIRST = [
  'Ann',
  'Bo',
  'Chen',
  'Dara',
  'Eli',
  'Farah',
  'Gus',
  'Hana',
  'Ivan',
  'Jaya',
  'Kofi',
  'Lena',
  'Mateo',
  'Nia',
  'Omar',
  'Priya',
  'Quinn',
  'Rosa',
  'Sven',
  'Tara',
  'Uma',
  'Vik',
  'Wen',
  'Yusuf',
  'Zoe',
];
const LAST = [
  'Smith',
  'Okafor',
  'Ng',
  'Kowalski',
  'García',
  'Haddad',
  'Ivanova',
  'Jensen',
  'Khan',
  'Lopez',
  'Müller',
  'Nakamura',
  'Patel',
  'Rossi',
  'Silva',
  'Tanaka',
  'Weber',
  'Yilmaz',
];
const CITIES = ['Pune', 'Berlin', 'Austin', 'Lagos', 'Osaka', 'Lyon', 'Toronto', 'Sydney', 'Madrid', 'Seoul'];
const COUNTRIES = ['IN', 'DE', 'US', 'NG', 'JP', 'FR', 'CA', 'AU', 'ES', 'KR'];
const PRODUCTS = [
  'Nebula Lamp',
  'Pixel Mug',
  'Orbit Chair',
  'Quartz Desk',
  'Comet Bottle',
  'Lumen Bulb',
  'Tidal Fan',
  'Ember Kettle',
];

const day = (i: number, base = Date.UTC(2019, 0, 1), spanDays = 2400) =>
  new Date(base + Math.floor(rnd(i) * spanDays) * 86400000);
const dateText = (d: Date) => d.toISOString().slice(0, 10);
const tsText = (d: Date, i: number) =>
  `${d.toISOString().slice(0, 10)} ${String(Math.floor(rnd(i + 7) * 24)).padStart(2, '0')}:${String(Math.floor(rnd(i + 8) * 60)).padStart(2, '0')}:${String(Math.floor(rnd(i + 9) * 60)).padStart(2, '0')}.000`;
const money = (i: number, min: number, max: number) => Math.round((min + rnd(i) * (max - min)) * 100) / 100;

const id: ColDef = { name: 'ID', kind: 'bigint', pk: true, identity: true, gen: (i) => i + 1 };

export const TABLES: Record<string, TableDef> = {
  EMPLOYEES: {
    name: 'EMPLOYEES',
    rows: 10734,
    remarks: 'Everyone on the payroll',
    columns: [
      id,
      { name: 'FIRST_NAME', kind: 'string', len: 50, gen: (i) => pick(FIRST, i * 3) },
      { name: 'LAST_NAME', kind: 'string', len: 50, gen: (i) => pick(LAST, i * 5) },
      {
        name: 'EMAIL',
        kind: 'string',
        len: 120,
        nullable: true,
        gen: (i) => (rnd(i * 11) < 0.05 ? null : `  ${pick(FIRST, i * 3)}.${pick(LAST, i * 5)}${i}@Corp.IO `),
      },
      {
        name: 'PHONE',
        kind: 'string',
        len: 30,
        nullable: true,
        gen: (i) => (rnd(i * 13) < 0.1 ? '' : `+49 30 ${String(1000000 + Math.floor(rnd(i * 17) * 8999999))}`),
      },
      {
        name: 'SSN',
        kind: 'string',
        len: 11,
        nullable: true,
        gen: (i) => `${100 + (i % 800)}-${10 + (i % 89)}-${String(1000 + ((i * 37) % 8999))}`,
      },
      { name: 'HIRE_DATE', kind: 'date', gen: (i) => dateText(day(i * 19)) },
      { name: 'SALARY', kind: 'decimal', p: 12, s: 2, gen: (i) => money(i * 23, 32000, 185000) },
      { name: 'DEPT_ID', kind: 'int', nullable: true, gen: (i) => 1 + Math.floor(rnd(i * 29) * 27) },
      { name: 'ACTIVE_FLAG', kind: 'string', len: 1, gen: (i) => (rnd(i * 31) < 0.88 ? 'Y' : 'N') },
      { name: 'STATUS', kind: 'string', len: 1, gen: (i) => pick(['A', 'A', 'A', 'I', 'L'], i * 37) },
      {
        name: 'NOTES',
        kind: 'text',
        nullable: true,
        gen: (i) => (rnd(i * 41) < 0.7 ? null : 'Relocated from the ' + pick(CITIES, i) + ' office'),
      },
    ],
    indexes: [
      { name: 'IX_EMP_NAME', unique: false, columns: ['LAST_NAME', 'FIRST_NAME'] },
      { name: 'UX_EMP_EMAIL', unique: true, columns: ['EMAIL'] },
    ],
    fks: [{ name: 'FK_EMP_DEPT', columns: ['DEPT_ID'], refTable: 'DEPARTMENTS', refColumns: ['ID'] }],
  },
  DEPARTMENTS: {
    name: 'DEPARTMENTS',
    rows: 27,
    columns: [
      id,
      {
        name: 'NAME',
        kind: 'string',
        len: 80,
        gen: (i) =>
          ['Finance', 'People', 'Platform', 'Data', 'Sales', 'Legal', 'Design', 'Support', 'Security'][i % 9] +
          (i >= 9 ? ` ${Math.floor(i / 9) + 1}` : ''),
      },
      { name: 'LOCATION_ID', kind: 'int', nullable: true, gen: (i) => 1 + (i % 23) },
      { name: 'BUDGET', kind: 'decimal', p: 14, s: 2, nullable: true, gen: (i) => money(i * 7, 200000, 5000000) },
    ],
    fks: [{ name: 'FK_DEPT_LOC', columns: ['LOCATION_ID'], refTable: 'LOCATIONS', refColumns: ['ID'] }],
  },
  LOCATIONS: {
    name: 'LOCATIONS',
    rows: 23,
    columns: [
      id,
      { name: 'CITY', kind: 'string', len: 60, gen: (i) => CITIES[i % CITIES.length] },
      { name: 'COUNTRY_CODE', kind: 'string', len: 2, gen: (i) => COUNTRIES[i % COUNTRIES.length] },
      {
        name: 'POSTAL_CODE',
        kind: 'string',
        len: 12,
        nullable: true,
        gen: (i) => String(10000 + Math.floor(rnd(i) * 89999)),
      },
    ],
  },
  JOBS: {
    name: 'JOBS',
    rows: 19,
    columns: [
      {
        name: 'JOB_ID',
        kind: 'string',
        len: 10,
        pk: true,
        gen: (i) =>
          ['AD_PRES', 'FI_MGR', 'IT_PROG', 'SA_REP', 'HR_REP', 'PU_CLERK', 'ST_MAN', 'MK_MAN'][i % 8] +
          (i >= 8 ? i : ''),
      },
      {
        name: 'TITLE',
        kind: 'string',
        len: 80,
        gen: (i) =>
          [
            'President',
            'Finance Manager',
            'Programmer',
            'Sales Rep',
            'HR Rep',
            'Purchasing Clerk',
            'Stock Manager',
            'Marketing Manager',
          ][i % 8],
      },
      { name: 'MIN_SALARY', kind: 'decimal', p: 10, s: 2, gen: (i) => money(i, 20000, 60000) },
      { name: 'MAX_SALARY', kind: 'decimal', p: 10, s: 2, gen: (i) => money(i, 80000, 240000) },
    ],
  },
  CUSTOMERS: {
    name: 'CUSTOMERS',
    rows: 48210,
    columns: [
      id,
      { name: 'NAME', kind: 'string', len: 120, gen: (i) => `${pick(FIRST, i * 7)} ${pick(LAST, i * 11)}` },
      {
        name: 'EMAIL',
        kind: 'string',
        len: 160,
        nullable: true,
        gen: (i) => `${pick(FIRST, i * 7).toLowerCase()}${i}@mail.example`,
      },
      { name: 'COUNTRY', kind: 'string', len: 2, gen: (i) => pick(COUNTRIES, i * 13) },
      { name: 'SEGMENT', kind: 'string', len: 1, gen: (i) => pick(['B', 'C', 'C', 'E'], i * 17) },
      {
        name: 'SIGNUP_DATE',
        kind: 'string',
        len: 10,
        nullable: true,
        gen: (i) => {
          const d = day(i * 3);
          return `${String(d.getUTCDate()).padStart(2, '0')}/${String(d.getUTCMonth() + 1).padStart(2, '0')}/${d.getUTCFullYear()}`;
        },
      },
      { name: 'CREATED_AT', kind: 'timestamp', gen: (i) => tsText(day(i * 3), i) },
    ],
  },
  ORDERS: {
    name: 'ORDERS',
    rows: 412880,
    columns: [
      id,
      { name: 'CUSTOMER_ID', kind: 'bigint', gen: (i) => 1 + Math.floor(rnd(i * 5) * 48210) },
      { name: 'ORDER_DATE', kind: 'timestamp', gen: (i) => tsText(day(i * 7, Date.UTC(2022, 0, 1), 1000), i) },
      {
        name: 'STATUS',
        kind: 'string',
        len: 12,
        gen: (i) => pick(['NEW', 'PAID', 'SHIPPED', 'SHIPPED', 'DELIVERED', 'CANCELLED'], i),
      },
      { name: 'TOTAL', kind: 'decimal', p: 12, s: 2, gen: (i) => money(i * 9, 5, 2400) },
      { name: 'CURRENCY', kind: 'string', len: 3, gen: (i) => pick(['EUR', 'USD', 'INR', 'GBP'], i * 3) },
    ],
    fks: [{ name: 'FK_ORD_CUST', columns: ['CUSTOMER_ID'], refTable: 'CUSTOMERS', refColumns: ['ID'] }],
    indexes: [{ name: 'IX_ORD_CUST', unique: false, columns: ['CUSTOMER_ID'] }],
  },
  ORDER_ITEMS: {
    name: 'ORDER_ITEMS',
    rows: 1250331,
    columns: [
      { name: 'ORDER_ID', kind: 'bigint', pk: true, gen: (i) => 1 + Math.floor(i / 3) },
      { name: 'LINE_NO', kind: 'int', pk: true, gen: (i) => 1 + (i % 3) },
      { name: 'PRODUCT_ID', kind: 'int', gen: (i) => 1 + Math.floor(rnd(i) * 1840) },
      { name: 'QTY', kind: 'int', gen: (i) => 1 + Math.floor(rnd(i * 3) * 6) },
      { name: 'UNIT_PRICE', kind: 'decimal', p: 10, s: 2, gen: (i) => money(i * 5, 3, 400) },
    ],
    fks: [
      { name: 'FK_ITEM_ORDER', columns: ['ORDER_ID'], refTable: 'ORDERS', refColumns: ['ID'] },
      { name: 'FK_ITEM_PRODUCT', columns: ['PRODUCT_ID'], refTable: 'PRODUCTS', refColumns: ['ID'] },
    ],
  },
  PRODUCTS: {
    name: 'PRODUCTS',
    rows: 1840,
    columns: [
      id,
      { name: 'SKU', kind: 'string', len: 20, gen: (i) => `SKU-${String(i + 1).padStart(5, '0')}` },
      {
        name: 'NAME',
        kind: 'string',
        len: 120,
        gen: (i) => `${pick(PRODUCTS, i)} ${['Mini', 'Pro', 'Max', 'Lite'][i % 4]}`,
      },
      { name: 'PRICE', kind: 'decimal', p: 10, s: 2, gen: (i) => money(i * 3, 4, 900) },
      { name: 'CATEGORY', kind: 'string', len: 40, gen: (i) => pick(['Home', 'Office', 'Kitchen', 'Lighting'], i * 7) },
      { name: 'IS_ACTIVE', kind: 'bool', gen: (i) => rnd(i * 11) < 0.9 },
      { name: 'PUBLIC_ID', kind: 'uuid', gen: (i) => uuidFrom(i) },
    ],
  },
  ACCOUNTS: {
    name: 'ACCOUNTS',
    rows: 912,
    columns: [
      id,
      {
        name: 'ACCOUNT_NO',
        kind: 'string',
        len: 18,
        gen: (i) => `DE${String(10 + (i % 89))}${String(37040044 + i).padStart(10, '0')}`,
      },
      { name: 'OWNER', kind: 'string', len: 120, gen: (i) => `${pick(FIRST, i)} ${pick(LAST, i * 3)}` },
      { name: 'BALANCE', kind: 'decimal', p: 18, s: 2, gen: (i) => money(i, -5000, 250000) },
      { name: 'OPENED_ON', kind: 'date', gen: (i) => dateText(day(i * 5)) },
    ],
  },
  LEDGER_ENTRIES: {
    name: 'LEDGER_ENTRIES',
    rows: 2384112,
    columns: [
      id,
      { name: 'ACCOUNT_ID', kind: 'bigint', gen: (i) => 1 + Math.floor(rnd(i) * 912) },
      { name: 'BOOKED_AT', kind: 'timestamp', gen: (i) => tsText(day(i * 3, Date.UTC(2023, 0, 1), 700), i) },
      { name: 'AMOUNT', kind: 'decimal', p: 18, s: 2, gen: (i) => money(i * 7, -9000, 9000) },
      {
        name: 'MEMO',
        kind: 'string',
        len: 200,
        nullable: true,
        gen: (i) => (rnd(i) < 0.4 ? null : pick(['Invoice', 'Refund', 'Fee', 'Transfer', 'Salary'], i) + ` #${i}`),
      },
    ],
    fks: [{ name: 'FK_LEDGER_ACC', columns: ['ACCOUNT_ID'], refTable: 'ACCOUNTS', refColumns: ['ID'] }],
  },
  V_EMP_DIRECTORY: {
    name: 'V_EMP_DIRECTORY',
    rows: 10734,
    view: true,
    remarks: 'Phone book view over EMPLOYEES',
    columns: [
      { name: 'ID', kind: 'bigint', gen: (i) => i + 1 },
      { name: 'FULL_NAME', kind: 'string', len: 101, gen: (i) => `${pick(FIRST, i * 3)} ${pick(LAST, i * 5)}` },
      {
        name: 'PHONE',
        kind: 'string',
        len: 30,
        nullable: true,
        gen: (i) => `+49 30 ${String(1000000 + Math.floor(rnd(i * 17) * 8999999))}`,
      },
    ],
  },
  CURRENCIES: {
    name: 'CURRENCIES',
    rows: 4,
    columns: [
      { name: 'CODE', kind: 'string', len: 3, pk: true, gen: (i) => ['EUR', 'USD', 'INR', 'GBP'][i] },
      { name: 'NAME', kind: 'string', len: 40, gen: (i) => ['Euro', 'US dollar', 'Indian rupee', 'Pound sterling'][i] },
      { name: 'RATE_TO_EUR', kind: 'decimal', p: 12, s: 6, gen: (i) => [1, 0.92, 0.011, 1.17][i] },
    ],
  },
};

export function uuidFrom(i: number): string {
  const h = (n: number) =>
    Math.floor(rnd(i * 97 + n) * 0xffffffff)
      .toString(16)
      .padStart(8, '0');
  const s = h(1) + h(2) + h(3) + h(4);
  return `${s.slice(0, 8)}-${s.slice(8, 12)}-4${s.slice(13, 16)}-a${s.slice(17, 20)}-${s.slice(20, 32)}`;
}

// ── Naming per engine ──────────────────────────────────────────
export const NATURAL_CASE: Record<DatabaseType, 'UPPER' | 'LOWER' | 'PRESERVE'> = {
  ORACLE: 'UPPER',
  SQLSERVER: 'PRESERVE',
  POSTGRESQL: 'LOWER',
  DB2: 'UPPER',
};

/** How a sample table/column is spelled natively on an engine (SQL Server gets PascalCase). */
export function nativeName(name: string, type: DatabaseType): string {
  if (type === 'POSTGRESQL') return name.toLowerCase();
  if (type === 'SQLSERVER') return name.toLowerCase().replace(/(^|_)([a-z])/g, (_, __, c: string) => c.toUpperCase());
  return name.toUpperCase();
}

export function applyCase(name: string, target: DatabaseType, nameCase: NameCase | null | undefined): string {
  const eff = !nameCase || nameCase === 'TARGET_DEFAULT' ? NATURAL_CASE[target] : nameCase;
  return eff === 'UPPER' ? name.toUpperCase() : eff === 'LOWER' ? name.toLowerCase() : name;
}

// ── Types ──────────────────────────────────────────────────────
export function nativeType(c: Pick<ColDef, 'kind' | 'len' | 'p' | 's'>, type: DatabaseType): string {
  const n = c.len ?? 255;
  switch (c.kind) {
    case 'int':
      return { ORACLE: 'NUMBER(10)', SQLSERVER: 'INT', POSTGRESQL: 'INTEGER', DB2: 'INTEGER' }[type];
    case 'bigint':
      return { ORACLE: 'NUMBER(19)', SQLSERVER: 'BIGINT', POSTGRESQL: 'BIGINT', DB2: 'BIGINT' }[type];
    case 'string':
      return {
        ORACLE: `VARCHAR2(${n} CHAR)`,
        SQLSERVER: `NVARCHAR(${n})`,
        POSTGRESQL: `VARCHAR(${n})`,
        DB2: `VARCHAR(${n})`,
      }[type];
    case 'decimal':
      return {
        ORACLE: `NUMBER(${c.p},${c.s})`,
        SQLSERVER: `DECIMAL(${c.p},${c.s})`,
        POSTGRESQL: `NUMERIC(${c.p},${c.s})`,
        DB2: `DECIMAL(${c.p},${c.s})`,
      }[type];
    case 'date':
      return { ORACLE: 'DATE', SQLSERVER: 'DATE', POSTGRESQL: 'DATE', DB2: 'DATE' }[type];
    case 'timestamp':
      return { ORACLE: 'TIMESTAMP(6)', SQLSERVER: 'DATETIME2(6)', POSTGRESQL: 'TIMESTAMP(6)', DB2: 'TIMESTAMP(6)' }[
        type
      ];
    case 'bool':
      return { ORACLE: 'NUMBER(1)', SQLSERVER: 'BIT', POSTGRESQL: 'BOOLEAN', DB2: 'BOOLEAN' }[type];
    case 'text':
      return { ORACLE: 'CLOB', SQLSERVER: 'NVARCHAR(MAX)', POSTGRESQL: 'TEXT', DB2: 'CLOB(1M)' }[type];
    case 'uuid':
      return { ORACLE: 'RAW(16)', SQLSERVER: 'UNIQUEIDENTIFIER', POSTGRESQL: 'UUID', DB2: 'CHAR(16) FOR BIT DATA' }[
        type
      ];
  }
}

/** The DDL type written on a target for a source column (text into Db2 from elsewhere gets CODEUNITS32). */
export function targetType(
  c: Pick<ColDef, 'kind' | 'len' | 'p' | 's'>,
  source: DatabaseType,
  target: DatabaseType,
): string {
  if (target === 'DB2' && source !== 'DB2' && c.kind === 'string') return `VARCHAR(${c.len ?? 255} CODEUNITS32)`;
  return nativeType(c, target);
}

/** Portable type names (as the UI's target-type field uses them) to a target engine's type. */
export function portableToTarget(portable: string, target: DatabaseType): string {
  const m = /^([A-Z_]+)\s*(?:\((\d+)(?:\s*,\s*(\d+))?\))?$/.exec(portable.trim().toUpperCase());
  if (!m) return portable.toUpperCase();
  const [, base, a, b] = m;
  const n = a ? Number(a) : undefined;
  switch (base) {
    case 'BOOLEAN':
      return nativeType({ kind: 'bool' }, target);
    case 'SMALLINT':
      return target === 'ORACLE' ? 'NUMBER(5)' : 'SMALLINT';
    case 'INTEGER':
      return nativeType({ kind: 'int' }, target);
    case 'BIGINT':
      return nativeType({ kind: 'bigint' }, target);
    case 'DECIMAL':
    case 'NUMERIC':
      return nativeType({ kind: 'decimal', p: n ?? 38, s: b ? Number(b) : n ? 0 : 10 }, target);
    case 'REAL':
      return { ORACLE: 'BINARY_FLOAT', SQLSERVER: 'REAL', POSTGRESQL: 'REAL', DB2: 'REAL' }[target];
    case 'DOUBLE':
      return { ORACLE: 'BINARY_DOUBLE', SQLSERVER: 'FLOAT(53)', POSTGRESQL: 'DOUBLE PRECISION', DB2: 'DOUBLE' }[target];
    case 'CHAR':
    case 'NCHAR':
      return {
        ORACLE: `CHAR(${n ?? 1} CHAR)`,
        SQLSERVER: `NCHAR(${n ?? 1})`,
        POSTGRESQL: `CHAR(${n ?? 1})`,
        DB2: `CHAR(${n ?? 1})`,
      }[target];
    case 'VARCHAR':
    case 'NVARCHAR':
      return targetType({ kind: 'string', len: n ?? 255 }, 'POSTGRESQL', target);
    case 'CLOB':
    case 'NCLOB':
      return nativeType({ kind: 'text' }, target);
    case 'DATE':
      return 'DATE';
    case 'TIME':
      return target === 'ORACLE' ? 'TIMESTAMP(0)' : 'TIME';
    case 'TIMESTAMP':
      return nativeType({ kind: 'timestamp' }, target);
    case 'TIMESTAMP_TZ':
      return {
        ORACLE: 'TIMESTAMP(6) WITH TIME ZONE',
        SQLSERVER: 'DATETIMEOFFSET(6)',
        POSTGRESQL: 'TIMESTAMPTZ(6)',
        DB2: 'TIMESTAMP(6)',
      }[target];
    case 'UUID':
      return nativeType({ kind: 'uuid' }, target);
    case 'JSON':
      return { ORACLE: 'JSON', SQLSERVER: 'NVARCHAR(MAX)', POSTGRESQL: 'JSONB', DB2: 'CLOB(1M)' }[target];
    case 'XML':
      return { ORACLE: 'XMLTYPE', SQLSERVER: 'XML', POSTGRESQL: 'XML', DB2: 'XML' }[target];
    case 'BLOB':
    case 'BINARY':
    case 'VARBINARY':
      return { ORACLE: 'BLOB', SQLSERVER: 'VARBINARY(MAX)', POSTGRESQL: 'BYTEA', DB2: 'BLOB(1M)' }[target];
    default:
      return portable.toUpperCase();
  }
}

/** Representative native types of each engine for the type matrix: [native, portable, lossy note]. */
export const MATRIX: Record<DatabaseType, [string, string, string | null][]> = {
  ORACLE: [
    ['NUMBER(10)', 'INTEGER', null],
    ['NUMBER(19)', 'BIGINT', null],
    ['NUMBER(12,2)', 'DECIMAL(12,2)', null],
    ['NUMBER', 'DECIMAL(38,10)', 'Unbounded NUMBER gets 38 digits with 10 decimals'],
    ['BINARY_FLOAT', 'REAL', null],
    ['BINARY_DOUBLE', 'DOUBLE', null],
    ['VARCHAR2(100 CHAR)', 'VARCHAR(100)', null],
    ['NVARCHAR2(100)', 'NVARCHAR(100)', null],
    ['CHAR(2)', 'CHAR(2)', null],
    ['CLOB', 'CLOB', null],
    ['DATE', 'TIMESTAMP', 'Oracle DATE carries a time of day'],
    ['TIMESTAMP(6)', 'TIMESTAMP', null],
    ['TIMESTAMP(6) WITH TIME ZONE', 'TIMESTAMP_TZ', null],
    ['RAW(16)', 'VARBINARY(16)', null],
    ['BLOB', 'BLOB', null],
    ['XMLTYPE', 'XML', null],
    ['JSON', 'JSON', null],
  ],
  SQLSERVER: [
    ['INT', 'INTEGER', null],
    ['BIGINT', 'BIGINT', null],
    ['SMALLINT', 'SMALLINT', null],
    ['TINYINT', 'SMALLINT', null],
    ['BIT', 'BOOLEAN', null],
    ['DECIMAL(12,2)', 'DECIMAL(12,2)', null],
    ['MONEY', 'DECIMAL(19,4)', null],
    ['FLOAT', 'DOUBLE', null],
    ['NVARCHAR(100)', 'NVARCHAR(100)', null],
    ['VARCHAR(100)', 'VARCHAR(100)', null],
    ['NVARCHAR(MAX)', 'NCLOB', null],
    ['DATE', 'DATE', null],
    ['DATETIME', 'TIMESTAMP', null],
    ['DATETIME2(7)', 'TIMESTAMP', 'Fractions beyond microseconds are cut'],
    ['DATETIMEOFFSET(7)', 'TIMESTAMP_TZ', null],
    ['UNIQUEIDENTIFIER', 'UUID', null],
    ['VARBINARY(MAX)', 'BLOB', null],
    ['XML', 'XML', null],
  ],
  POSTGRESQL: [
    ['INTEGER', 'INTEGER', null],
    ['BIGINT', 'BIGINT', null],
    ['SMALLINT', 'SMALLINT', null],
    ['BOOLEAN', 'BOOLEAN', null],
    ['NUMERIC(12,2)', 'DECIMAL(12,2)', null],
    ['NUMERIC', 'DECIMAL(38,10)', 'Unbounded NUMERIC gets 38 digits with 10 decimals'],
    ['DOUBLE PRECISION', 'DOUBLE', null],
    ['VARCHAR(100)', 'VARCHAR(100)', null],
    ['TEXT', 'CLOB', null],
    ['DATE', 'DATE', null],
    ['TIMESTAMP(6)', 'TIMESTAMP', null],
    ['TIMESTAMPTZ(6)', 'TIMESTAMP_TZ', null],
    ['UUID', 'UUID', null],
    ['BYTEA', 'BLOB', null],
    ['JSONB', 'JSON', null],
    ['INTERVAL', 'VARCHAR(100)', 'Intervals are copied as text'],
  ],
  DB2: [
    ['INTEGER', 'INTEGER', null],
    ['BIGINT', 'BIGINT', null],
    ['SMALLINT', 'SMALLINT', null],
    ['BOOLEAN', 'BOOLEAN', null],
    ['DECIMAL(12,2)', 'DECIMAL(12,2)', null],
    ['DECFLOAT(34)', 'DECIMAL(38,10)', 'DECFLOAT has a wider range than DECIMAL'],
    ['DOUBLE', 'DOUBLE', null],
    ['VARCHAR(100)', 'VARCHAR(100)', null],
    ['GRAPHIC(10)', 'NCHAR(10)', null],
    ['CLOB(1M)', 'CLOB', null],
    ['DATE', 'DATE', null],
    ['TIME', 'TIME', null],
    ['TIMESTAMP(6)', 'TIMESTAMP', null],
    ['BLOB(1M)', 'BLOB', null],
    ['XML', 'XML', null],
  ],
};

export function lossyTarget(portable: string, target: DatabaseType): string | null {
  if (portable === 'TIMESTAMP_TZ' && target === 'DB2') return 'Db2 has no time zone type: values are stored in UTC';
  if (portable === 'BOOLEAN' && target === 'ORACLE') return 'Stored as NUMBER(1): 1 = true, 0 = false';
  if (portable === 'TIME' && target === 'ORACLE') return 'Oracle has no TIME type: a timestamp on 1970-01-01';
  return null;
}

// ── Table metadata & rows ──────────────────────────────────────
export function tableDetail(def: TableDef, schema: string, type: DatabaseType): TableDetail {
  const n = (s: string) => nativeName(s, type);
  const columns: ColumnInfo[] = def.columns.map((c, i) => {
    const t = nativeType(c, type);
    const base = t.replace(/\(.*$/, '');
    return {
      name: n(c.name),
      position: i + 1,
      typeName: base,
      size: c.len ?? c.p ?? null,
      scale: c.s ?? null,
      nullable: !!c.nullable,
      defaultValue: null,
      autoIncrement: !!c.identity,
      remarks: null,
      displayType: t,
    };
  });
  const pk = def.columns.filter((c) => c.pk).map((c) => n(c.name));
  return {
    schema,
    name: n(def.name),
    type: def.view ? 'VIEW' : 'TABLE',
    remarks: def.remarks ?? null,
    columns,
    primaryKey: pk.length ? { name: n(`PK_${def.name}`), columns: pk } : null,
    indexes: (def.indexes ?? []).map((i) => ({ name: n(i.name), unique: i.unique, columns: i.columns.map(n) })),
    foreignKeys: (def.fks ?? []).map((f) => ({
      name: n(f.name),
      columns: f.columns.map(n),
      refSchema: schema,
      refTable: n(f.refTable),
      refColumns: f.refColumns.map(n),
      onDelete: 'NO_ACTION' as const,
    })),
  };
}

/** Row i of a table as the engine returns it (booleans as 1/0 on Oracle, dates as text). */
export function row(def: TableDef, i: number, type: DatabaseType): CellValue[] {
  return def.columns.map((_, k) => cell(def, i, k, type));
}

/** Column k of row i, as {@link row} has it: the SQL workspace reads only the cells a query needs. */
export function cell(def: TableDef, i: number, k: number, type: DatabaseType): CellValue {
  const c = def.columns[k];
  const v = c.gen(i);
  if (c.kind === 'bool' && type === 'ORACLE' && typeof v === 'boolean') return v ? 1 : 0;
  if (c.kind === 'date' && type === 'ORACLE' && typeof v === 'string') return `${v} 00:00:00.000`;
  return v;
}
