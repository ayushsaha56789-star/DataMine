// The demo backend (src/app/mock) as the test double of components that need data: the same in-browser backend
// the demo site runs on, answering at once.
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { EnvironmentProviders, Provider } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { AuthService } from '../app/core/auth.service';
import { authInterceptor } from '../app/core/http';
import { demoLatency, mockBackend, resetDemo } from '../app/mock/mock-backend';

/** The demo's people: their role decides what they may do. */
export type DemoUser = 'admin' | 'maya' | 'omar' | 'lena';

export const DEMO_ROLES: Record<DemoUser, string> = {
  admin: 'ADMIN',
  maya: 'DATA_ENGINEER',
  omar: 'OPERATOR',
  lena: 'VIEWER',
};

/**
 * The app's HTTP set-up (the sign-in interceptor included) with the demo backend behind it, and a router. The demo
 * starts again as it is first seen, whatever the tests before (in this file or another) changed.
 */
export function demoBackend(): (Provider | EnvironmentProviders)[] {
  demoLatency.scale = 0;
  resetDemo();
  return [provideHttpClient(withInterceptors([authInterceptor, mockBackend])), provideRouter([])];
}

/** Signs in to the demo backend as one of its people. */
export async function signIn(user: DemoUser = 'admin'): Promise<void> {
  const password = user === 'admin' ? 'Admin@123' : 'Demo@1234';
  await firstValueFrom(TestBed.inject(AuthService).login(user, password));
}

/** Waits until the demo backend has answered and the page shows it. */
export async function settle(fixture: { whenStable(): Promise<unknown>; detectChanges(): void }): Promise<void> {
  for (let i = 0; i < 3; i++) {
    await new Promise((resolve) => setTimeout(resolve, 0));
    await fixture.whenStable();
    fixture.detectChanges();
  }
}
