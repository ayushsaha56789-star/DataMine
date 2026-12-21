import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/** The platform's password rule: 8 to 128 characters with at least one letter and one number. */
export function passwordProblem(p: string): string | null {
  if (p.length < 8) return 'Use at least 8 characters';
  if (p.length > 128) return 'Use at most 128 characters';
  if (!/[A-Za-z]/.test(p) || !/[0-9]/.test(p)) return 'Mix letters and numbers';
  return null;
}

/** A readable random password that always passes the rule. */
export function generatePassword(): string {
  const words = ['Nova', 'Pixel', 'Orbit', 'Mango', 'Tidal', 'Ember', 'Quartz', 'Comet', 'Lumen', 'Zephyr'];
  const pick = () => words[crypto.getRandomValues(new Uint32Array(1))[0] % words.length];
  const n = (crypto.getRandomValues(new Uint32Array(1))[0] % 9000) + 1000;
  const sym = '!@#$%&*?'[crypto.getRandomValues(new Uint32Array(1))[0] % 8];
  return `${pick()}${pick()}${sym}${n}`;
}

/** Four-segment strength meter under a password field. */
@Component({
  selector: 'dm-strength',
  template: `
    <div class="meter" [attr.aria-label]="'Password strength: ' + label()">
      @for (i of [0, 1, 2, 3]; track i) {
        <span [class.on]="i < score()" [style.background]="i < score() ? color() : null"></span>
      }
    </div>
    <small [style.color]="color()">{{ label() }}</small>
  `,
  styles: `
    :host {
      display: flex;
      align-items: center;
      gap: 10px;
    }
    .meter {
      display: grid;
      grid-template-columns: repeat(4, 1fr);
      gap: 4px;
      flex: 1;
    }
    span {
      height: 5px;
      border-radius: 4px;
      background: var(--surface-active);
      transition: background 0.3s;
    }
    small {
      font-size: 0.74rem;
      font-weight: 600;
      min-width: 70px;
      text-align: right;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Strength {
  readonly value = input('');
  protected readonly score = computed(() => {
    const p = this.value();
    if (!p) return 0;
    let s = 0;
    if (p.length >= 8) s++;
    if (p.length >= 12) s++;
    if (/[a-z]/.test(p) && /[A-Z]/.test(p)) s++;
    if (/[0-9]/.test(p) && /[^A-Za-z0-9]/.test(p)) s++;
    // a password the rule refuses is weak, however long; one it accepts is at least okay
    return passwordProblem(p) ? 1 : Math.max(s, 2);
  });
  protected readonly label = computed(() => ['', 'weak', 'okay', 'strong', 'excellent'][this.score()]);
  protected readonly color = computed(
    () => ['var(--text-3)', 'var(--danger)', 'var(--warning)', 'var(--info)', 'var(--success)'][this.score()],
  );
}
