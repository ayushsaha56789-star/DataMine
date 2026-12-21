import { TestBed } from '@angular/core/testing';
import { DEFAULT_CONNECTION_TYPES } from '../../core/db-meta';
import { ConnectionDto } from '../../core/models';
import { demoBackend, settle, signIn } from '../../../testing/demo';
import { all, el, press, text, type } from '../../../testing/dom';
import { ConnectionForm } from './connection-form';

describe('the connection form', () => {
  const open = async (connection: ConnectionDto | null = null) => {
    const fixture = TestBed.createComponent(ConnectionForm);
    fixture.componentRef.setInput('types', DEFAULT_CONNECTION_TYPES);
    fixture.componentRef.setInput('connection', connection);
    const saved: ConnectionDto[] = [];
    fixture.componentInstance.saved.subscribe((c) => saved.push(c));
    await settle(fixture);
    return { fixture, saved, url: () => text(fixture, 'code.mono'), engine: (n: number) => all(fixture, '.engine')[n] };
  };
  const ORACLE = 0;
  const POSTGRESQL = 2;

  beforeEach(async () => {
    TestBed.configureTestingModule({ providers: demoBackend() });
    await signIn('maya'); // a data engineer may add connections
  });

  it('starts with the first engine’s defaults and shows the URL it will use', async () => {
    const { fixture, url } = await open();
    expect(el<HTMLInputElement>(fixture, '#cf-port').value).toBe('1521');
    expect(el<HTMLInputElement>(fixture, '#cf-db').value).toBe('FREEPDB1');
    expect(url()).toBe('jdbc:oracle:thin:@//localhost:1521/FREEPDB1');
    type(fixture, '#cf-host', 'ora-hr.corp.local');
    expect(url()).toBe('jdbc:oracle:thin:@//ora-hr.corp.local:1521/FREEPDB1');
  });

  it('swaps the defaults nobody changed when the engine changes, and keeps the rest', async () => {
    const { fixture, url, engine } = await open();
    engine(POSTGRESQL).click();
    await settle(fixture);
    expect(url()).toBe('jdbc:postgresql://localhost:5432/postgres');

    type(fixture, '#cf-db', 'sales');
    engine(ORACLE).click();
    await settle(fixture);
    expect(url()).toBe('jdbc:oracle:thin:@//localhost:1521/sales');
  });

  it('says what is missing before it sends anything', async () => {
    const { fixture, saved } = await open();
    type(fixture, '#cf-host', '');
    type(fixture, '#cf-port', '70000');
    press(fixture, 'Save connection');
    await settle(fixture);
    const errors = all(fixture, '.error-text').map((e) => e.textContent!.trim());
    expect(errors).toEqual([
      'Give the connection a name',
      'Enter the host',
      'Use 1 to 65535',
      'Enter the database user',
    ]);
    expect(saved).toEqual([]);
  });

  it('tests the connection before it is saved', async () => {
    const { fixture } = await open();
    type(fixture, '#cf-user', 'hr_reader');
    type(fixture, '#cf-host', 'ora-hr.corp.local');
    press(fixture, 'Test');
    await settle(fixture);
    expect(text(fixture, '.callout.success .callout-body')).toMatch(/^Connected in \d+ ms Oracle 23/);

    type(fixture, '#cf-host', 'down.corp.local');
    press(fixture, 'Test');
    await settle(fixture);
    expect(text(fixture, '.callout.danger strong')).toBe('Could not connect');
    expect(text(fixture, '.callout.danger .break')).toMatch(/^Connection to down.corp.local:1521 refused/);
  });

  it('saves the connection and hands it over', async () => {
    const { fixture, saved, engine } = await open();
    engine(POSTGRESQL).click();
    await settle(fixture);
    type(fixture, '#cf-name', '  Reporting replica  ');
    type(fixture, '#cf-host', 'pg-replica.corp.local');
    type(fixture, '#cf-db', 'reports');
    type(fixture, '#cf-user', 'reader');
    type(fixture, '#cf-pass', 'Secret123');
    press(fixture, 'Save connection');
    await settle(fixture);
    expect(saved).toHaveLength(1);
    expect(saved[0]).toMatchObject({
      name: 'Reporting replica',
      type: 'POSTGRESQL',
      host: 'pg-replica.corp.local',
      port: 5432,
      database: 'reports',
      hasPassword: true,
      oracleConnectMode: null,
    });
  });

  it('shows the server’s objections where they belong', async () => {
    const { fixture, saved } = await open();
    type(fixture, '#cf-name', 'HR prod (Oracle)'); // a demo connection has this name
    type(fixture, '#cf-user', 'hr');
    press(fixture, 'Save connection');
    await settle(fixture);
    expect(text(fixture, '#cf-name + .error-text, .field .error-text')).toContain(
      'A connection named HR prod (Oracle) exists',
    );

    press(fixture, 'Advanced');
    press(fixture, 'Add', '.btn-sm');
    await settle(fixture); // a field a button has just shown listens a moment later
    type(fixture, '.prop input:nth-child(1)', 'socketFactory');
    type(fixture, '.prop input:nth-child(2)', 'com.example.Evil');
    type(fixture, '#cf-name', 'Another one');
    press(fixture, 'Save connection');
    await settle(fixture);
    expect(all(fixture, '.error-text').map((e) => e.textContent!.trim())).toContain(
      'socketFactory is not allowed: it could load code or write files on the server',
    );
    expect(saved).toEqual([]);
  });

  it('refuses the same driver property twice, and a URL of another engine', async () => {
    const { fixture } = await open();
    type(fixture, '#cf-name', 'Twice');
    type(fixture, '#cf-user', 'hr');
    press(fixture, 'Advanced');
    press(fixture, 'Add', '.btn-sm');
    press(fixture, 'Add', '.btn-sm');
    await settle(fixture);
    const [first, , second] = all(fixture, '.prop input') as HTMLInputElement[];
    for (const [input, name] of [
      [first, 'connectTimeout'],
      [second, 'CONNECTTIMEOUT'],
    ] as const) {
      input.value = name;
      input.dispatchEvent(new Event('input'));
    }
    type(fixture, '#cf-url', 'jdbc:postgresql://other/db');
    press(fixture, 'Save connection');
    await settle(fixture);
    const errors = all(fixture, '.error-text').map((e) => e.textContent!.trim());
    expect(errors).toContain('Must start with jdbc:oracle:thin:');
    expect(errors).toContain('Each property only once');
  });

  it('edits a saved connection without showing or resending its password', async () => {
    const existing = {
      id: 'c-1',
      name: 'Sales OLTP',
      type: 'SQLSERVER',
      host: 'sql-sales',
      port: 1433,
      database: 'sales',
      username: 'etl',
      hasPassword: true,
      defaultSchema: 'dbo',
      environment: 'PROD',
      ssl: true,
      oracleConnectMode: null,
      jdbcUrlOverride: null,
      properties: { loginTimeout: '10' },
      description: null,
      tags: ['core'],
    } as unknown as ConnectionDto;
    const { fixture, url } = await open(existing);
    expect(el<HTMLInputElement>(fixture, '#cf-pass').value).toBe('');
    expect(url()).toBe('jdbc:sqlserver://sql-sales:1433;databaseName=sales;encrypt=true;trustServerCertificate=true');
    expect(el<HTMLInputElement>(fixture, '.prop input').value).toBe('loginTimeout'); // advanced is open
    expect(text(fixture, 'button[type="submit"]')).toContain('Save changes');
  });

  it('adds tags in lower case, once each', async () => {
    const { fixture } = await open();
    press(fixture, 'Advanced');
    await settle(fixture);
    type(fixture, '#cf-tags', 'Prod, Nightly , prod');
    el(fixture, '#cf-tags').dispatchEvent(new Event('blur'));
    await settle(fixture);
    expect(all(fixture, '.tags .chip').map((c) => c.firstChild!.textContent!.trim())).toEqual(['#prod', '#nightly']);
  });
});
