import { TestBed } from '@angular/core/testing';
import { generatePassword, passwordProblem, Strength } from './password';

describe('the password rule', () => {
  it('asks for 8 to 128 characters with letters and numbers', () => {
    expect(passwordProblem('Ab1')).toBe('Use at least 8 characters');
    expect(passwordProblem('a1'.repeat(64) + 'x')).toBe('Use at most 128 characters');
    expect(passwordProblem('abcdefgh')).toBe('Mix letters and numbers');
    expect(passwordProblem('12345678')).toBe('Mix letters and numbers');
    expect(passwordProblem('abcdefg1')).toBeNull();
    expect(passwordProblem('a1'.repeat(64))).toBeNull();
  });

  it('makes passwords that always pass it, and never the same one twice', () => {
    const made = Array.from({ length: 200 }, () => generatePassword());
    for (const p of made) expect(passwordProblem(p), p).toBeNull();
    expect(new Set(made).size).toBeGreaterThan(190);
  });
});

describe('the strength meter', () => {
  const meter = (value: string) => {
    const fixture = TestBed.createComponent(Strength);
    fixture.componentRef.setInput('value', value);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    return { label: el.querySelector('small')!.textContent!.trim(), lit: el.querySelectorAll('span.on').length };
  };

  it('stays empty until something is typed', () => {
    expect(meter('')).toEqual({ label: '', lit: 0 });
  });

  it('calls every password the rule refuses weak', () => {
    for (const p of ['abc', 'Abc', 'abcdefgh', 'ABCDEFGHIJKLMNOP!'])
      expect(meter(p), p).toEqual({ label: 'weak', lit: 1 });
  });

  it('rates passwords the rule accepts by length, mixed case, digits and symbols', () => {
    expect(meter('abcdefg1')).toEqual({ label: 'okay', lit: 2 });
    expect(meter('Abcdefgh1234')).toEqual({ label: 'strong', lit: 3 });
    expect(meter('Abcdefgh123!')).toEqual({ label: 'excellent', lit: 4 });
    expect(meter(generatePassword()).lit).toBeGreaterThanOrEqual(3);
  });
});
