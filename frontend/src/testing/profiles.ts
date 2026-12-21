import { UserProfile } from '../app/core/models';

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
    ...more,
  };
}

/** Signs a person in the way a reload finds them: a token and a profile in this browser's storage. */
export function remember(user: UserProfile, expiresAt = Date.now() + 3_600_000): void {
  localStorage.setItem('dm.token', `token-of-${user.username}`);
  localStorage.setItem('dm.user', JSON.stringify(user));
  localStorage.setItem('dm.expiresAt', String(expiresAt));
}
