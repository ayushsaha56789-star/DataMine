// Small motion helpers with no Angular components, so the root bundle can use them without pulling in the
// effect components of shared/fx.ts.

/** True when the user asked the system for less motion. */
export function prefersReducedMotion(): boolean {
  return typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches === true;
}

let spotlightInstalled = false;

/**
 * Cards light up around the mouse pointer: one passive listener for the whole app writes the pointer position
 * into --mx / --my of the card under it (CSS draws the glow, see `.card::before/::after` in _components.scss).
 */
export function installSpotlight(): void {
  if (spotlightInstalled || typeof document === 'undefined') return;
  spotlightInstalled = true;
  let last: PointerEvent | null = null;
  let frame = 0;
  document.addEventListener(
    'pointermove',
    (e) => {
      if (e.pointerType !== 'mouse') return;
      last = e;
      if (frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        const target = last?.target as Element | null;
        const el = target?.closest?.('.card, dm-stat') as HTMLElement | null;
        if (!el || !last) return;
        const r = el.getBoundingClientRect();
        el.style.setProperty('--mx', `${Math.round(last.clientX - r.left)}px`);
        el.style.setProperty('--my', `${Math.round(last.clientY - r.top)}px`);
      });
    },
    { passive: true },
  );
}
