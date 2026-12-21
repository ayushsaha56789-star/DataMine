import { HttpTestingController } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { AuthService } from '../app/core/auth.service';
import { LoginResponse, UserProfile } from '../app/core/models';

/** A signed-in person's profile, with the permissions a test needs. */
export function profile(username: string, permissions: string[] = [], more: Partial<UserProfile> = {}): UserProfile {
  return {
    id: 1,
    username,
    fullName: username === 'maya' ? 'Maya Rao' : username,
    email: null,
    roles: [],
    permissions,
    theme: 'dark',
    accent: 'violet',
    lastLoginAt: null,
    createdAt: '2026-12-01T09:00:00Z',
    mustChangePassword: false,
    ...more,
  };
}

/** auth-service's answer to signing in and renewing: a token, how long it lasts, and the profile. */
export function tokenFor(user: UserProfile, expiresIn = 900, accessToken = `token-of-${user.username}`): LoginResponse {
  return { accessToken, tokenType: 'Bearer', expiresIn, user };
}

/** Signs a person in through a test backend: the sign-in request, answered with their token. */
export function signInWith(backend: HttpTestingController, user: UserProfile, expiresIn = 900): void {
  TestBed.inject(AuthService).login(user.username, 'Secret123').subscribe();
  backend.expectOne('/api/auth/login').flush(tokenFor(user, expiresIn));
}
