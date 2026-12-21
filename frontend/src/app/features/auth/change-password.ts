import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { AuthService } from '../../core/auth.service';
import { fieldErrors, problemMessage } from '../../core/format';
import { LANDING } from '../../core/http';
import { ToastService } from '../../core/ui.services';
import { AutofocusDirective } from '../../shared/directives';
import { Icon, Logo, ThemeToggle } from '../../shared/ui';
import { passwordProblem, Strength } from '../admin/password';

/**
 * Where a sign-in whose password someone else chose (an administrator, or DataMine's built-in one) chooses its own.
 * Nothing else works until then: the API refuses it, and the app's pages send here. The password just signed in
 * with is filled in, so only the new one is asked for.
 */
@Component({
  selector: 'dm-change-password',
  imports: [FormsModule, Icon, Logo, ThemeToggle, AutofocusDirective, Strength],
  templateUrl: './change-password.html',
  styleUrl: './change-password.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ChangePasswordPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly toast = inject(ToastService);

  protected readonly firstName = this.auth.firstName;
  protected current = this.auth.takeGivenPassword() ?? '';
  /** Filled in from the sign-in a moment ago: the field stays out of the way. */
  protected readonly knowsCurrent = signal(!!this.current);
  protected next = '';
  protected confirm = '';
  protected readonly showPassword = signal(false);
  protected readonly busy = signal(false);
  protected readonly errors = signal<Record<string, string>>({});
  private readonly nextInput = viewChild<ElementRef<HTMLInputElement>>('nextInput');

  constructor() {
    // the password signed in with is known: straight to the new one (else that field asks first, and has focus)
    afterNextRender(() => {
      if (this.knowsCurrent()) this.nextInput()?.nativeElement.focus({ preventScroll: true });
    });
  }

  submit(): void {
    if (this.busy()) return;
    const e: Record<string, string> = {};
    if (!this.current) e['currentPassword'] = 'Enter the password you signed in with';
    const p = passwordProblem(this.next);
    if (p) e['newPassword'] = p;
    else if (this.next === this.current) e['newPassword'] = 'Choose a password other than the one you were given';
    if (!e['newPassword'] && this.next !== this.confirm) e['confirm'] = 'The two new passwords differ';
    this.errors.set(e);
    if (Object.keys(e).length) return;

    this.busy.set(true);
    this.auth.changePassword(this.current, this.next).subscribe({
      next: () => {
        this.busy.set(false);
        this.toast.success('Password changed', 'From now on, sign in with the one you chose.');
        this.router.navigateByUrl(this.destination());
      },
      error: (err) => {
        this.busy.set(false);
        const fe = fieldErrors(err);
        // the password filled in from the sign-in was refused: let the user type it
        if (fe['currentPassword']) this.knowsCurrent.set(false);
        this.errors.set(Object.keys(fe).length ? fe : { form: problemMessage(err, 'The password was not changed') });
      },
    });
  }

  signOut(): void {
    this.auth.logout();
  }

  /** Where the user was going when they signed in, or their first page. */
  private destination(): string {
    const back = this.route.snapshot.queryParamMap.get('returnUrl');
    if (back && back.startsWith('/') && !back.startsWith('//') && !back.startsWith('/change-password')) return back;
    return (LANDING.find((l) => this.auth.can(l.perm)) ?? LANDING[LANDING.length - 1]).path;
  }
}
