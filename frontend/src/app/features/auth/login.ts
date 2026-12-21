import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { environment } from '../../../environments/environment';
import { AuthService } from '../../core/auth.service';
import { problemMessage } from '../../core/format';
import { LANDING } from '../../core/http';
import { DB_META } from '../../core/db-meta';
import { DatabaseType } from '../../core/models';
import { AutofocusDirective, CountUpDirective } from '../../shared/directives';
import { TiltDirective } from '../../shared/fx';
import { DbBadge, Icon, Logo, ThemeToggle } from '../../shared/ui';

@Component({
  selector: 'dm-login',
  imports: [FormsModule, Icon, Logo, DbBadge, ThemeToggle, AutofocusDirective, CountUpDirective, TiltDirective],
  templateUrl: './login.html',
  styleUrl: './login.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly mock = environment.mock;
  protected readonly engines: DatabaseType[] = ['ORACLE', 'SQLSERVER', 'POSTGRESQL', 'DB2'];
  protected readonly engineColor = (type: DatabaseType) => DB_META[type].from;
  /** Numbers under the headline: engines, ordered engine pairs (same engine included), transforms. */
  protected readonly proof = [
    { value: 4, label: 'engines' },
    { value: 16, label: 'directions' },
    { value: 23, label: 'transforms' },
  ];
  protected readonly features = [
    { icon: 'account_tree', title: 'Schema sync', text: 'Compare, map types, generate & apply DDL' },
    { icon: 'rocket_launch', title: 'Parallel migration', text: 'Spring Batch chunks, stop & resume' },
    { icon: 'auto_fix_high', title: 'Transform on the way', text: 'Mask, map, trim, compute — with preview' },
    { icon: 'shield_person', title: 'Roles & audit', text: 'Fine-grained permissions, every action logged' },
  ];

  protected username = '';
  protected password = '';
  protected readonly showPassword = signal(false);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly shaking = signal(false);

  fillDemo(): void {
    this.username = 'admin';
    this.password = 'Admin@123';
  }

  submit(): void {
    if (this.busy()) return;
    if (!this.username.trim() || !this.password) {
      this.fail('Enter your username and password.');
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.auth.login(this.username.trim(), this.password).subscribe({
      next: (user) => {
        this.busy.set(false);
        const back = this.route.snapshot.queryParamMap.get('returnUrl');
        const safeBack = back && back.startsWith('/') && !back.startsWith('//') ? back : null;
        if (user.mustChangePassword) {
          // someone else chose this password: the user chooses their own first, then goes where they were going
          this.router.navigate(['/change-password'], { queryParams: safeBack ? { returnUrl: safeBack } : undefined });
          return;
        }
        const landing = LANDING.find((l) => this.auth.can(l.perm)) ?? LANDING[LANDING.length - 1];
        this.router.navigateByUrl(safeBack ?? landing.path);
      },
      error: (err) => {
        this.busy.set(false);
        const status = (err as { status?: number }).status;
        this.fail(
          status === 0
            ? 'Cannot reach DataMine. Is the API gateway running on http://localhost:8080?'
            : status === 403
              ? `The API gateway does not accept requests from ${location.origin}. Open DataMine at http://localhost:4200, or add this address to DATAMINE_CORS_ORIGINS.`
              : problemMessage(err, 'Sign-in failed'),
        );
      },
    });
  }

  private fail(message: string): void {
    this.error.set(message);
    // Remove and re-add the class so the shake plays on every failure.
    this.shaking.set(false);
    setTimeout(() => this.shaking.set(true), 16);
  }
}
