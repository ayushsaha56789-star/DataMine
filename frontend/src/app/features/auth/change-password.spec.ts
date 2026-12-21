import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { demoBackend, settle } from '../../../testing/demo';
import { AuthService } from '../../core/auth.service';
import { ToastService } from '../../core/ui.services';
import { ChangePasswordPage } from './change-password';

describe('choosing your own password, after someone else chose one', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: demoBackend() }));

  const open = async () => {
    // in the demo, an administrator has just set Priya a new password
    const user = await firstValueFrom(TestBed.inject(AuthService).login('priya', 'Demo@1234'));
    expect(user.mustChangePassword).toBe(true);
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    const fixture = TestBed.createComponent(ChangePasswordPage);
    await settle(fixture);
    const el = fixture.nativeElement as HTMLElement;
    const type = (id: string, value: string) => {
      const input = el.querySelector<HTMLInputElement>(`#${id}`)!;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    };
    const save = async () => {
      el.querySelector<HTMLButtonElement>('button[type=submit]')!.click();
      await settle(fixture);
    };
    const errors = () => [...el.querySelectorAll('.error-text')].map((e) => e.textContent?.trim());
    return { el, type, save, errors, navigate };
  };

  it('asks only for the new one, then goes on, with nothing asking any more', async () => {
    const { el, type, save, navigate } = await open();
    expect(el.querySelector('#cp-current')).toBeNull(); // the password signed in with is known

    type('cp-next', 'Priya-own-1');
    type('cp-confirm', 'Priya-own-1');
    await save();

    expect(navigate).toHaveBeenCalledTimes(1);
    expect(TestBed.inject(AuthService).user()?.mustChangePassword).toBe(false);
    expect(
      TestBed.inject(ToastService)
        .toasts()
        .map((t) => t.title),
    ).toContain('Password changed');
  });

  it('says what is wrong with a new password, next to it', async () => {
    const { type, save, errors, navigate } = await open();
    type('cp-next', 'Priya-own-1');
    type('cp-confirm', 'Priya-own-2');
    await save();
    expect(errors()).toEqual(['The two new passwords differ']);

    // DataMine's own answer
    type('cp-next', 'Admin@123');
    type('cp-confirm', 'Admin@123');
    await save();
    expect(errors()).toEqual(["This is DataMine's built-in password, which everyone can look up. Choose another."]);
    expect(navigate).not.toHaveBeenCalled();
  });
});
