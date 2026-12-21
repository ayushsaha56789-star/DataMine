// Runs before each test file (angular.json, test, setupFiles), once Angular's TestBed is ready.
import { beforeEach } from 'vitest';

// jsdom has no matchMedia: answer "no" to every media query (dark scheme, reduced motion).
if (!window.matchMedia) {
  Object.defineProperty(window, 'matchMedia', {
    configurable: true,
    writable: true,
    value: (query: string): MediaQueryList =>
      ({
        matches: false,
        media: query,
        onchange: null,
        addEventListener: () => undefined,
        removeEventListener: () => undefined,
        addListener: () => undefined,
        removeListener: () => undefined,
        dispatchEvent: () => false,
      }) as MediaQueryList,
  });
}

// Each test starts as a new browser would: nobody signed in, nothing remembered.
beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});
