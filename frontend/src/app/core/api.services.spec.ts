import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ConnectionsApi, MigrationsApi, SystemApi } from './api.services';
import { silent, SILENT } from './auth.service';

describe('the API client', () => {
  let backend: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    backend = TestBed.inject(HttpTestingController);
  });

  afterEach(() => backend.verify());

  it('leaves empty filters out of the query', () => {
    TestBed.inject(ConnectionsApi).list({ search: 'sales db', type: '', environment: undefined }).subscribe();
    const req = backend.expectOne((r) => r.url === '/api/connections');
    expect(req.request.params.keys()).toEqual(['search']);
    expect(req.request.urlWithParams).toBe('/api/connections?search=sales%20db');
  });

  it('pages migrations and passes a quiet request on', () => {
    TestBed.inject(MigrationsApi)
      .list({ status: 'FAILED', connection: 'abc', page: 0, size: 25 }, { context: silent() })
      .subscribe();
    const req = backend.expectOne((r) => r.url === '/api/migrations');
    expect(req.request.params.get('page')).toBe('0');
    expect(req.request.params.get('size')).toBe('25');
    expect(req.request.params.get('connection')).toBe('abc');
    expect(req.request.context.get(SILENT)).toBe(true);
  });

  it('reaches the encryption keys of both services', () => {
    const system = TestBed.inject(SystemApi);
    system.encryption('connections').subscribe();
    system.encryption('webhooks').subscribe();
    system.reencrypt('webhooks').subscribe();
    expect(backend.expectOne('/api/connections/encryption').request.method).toBe('GET');
    expect(backend.expectOne('/api/integrations/encryption').request.method).toBe('GET');
    expect(backend.expectOne('/api/integrations/encryption/re-encrypt').request.method).toBe('POST');
  });
});
