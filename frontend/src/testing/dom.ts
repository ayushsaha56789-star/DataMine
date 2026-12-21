// Small helpers to use a component as a person would: type into a field, press a button, read what is shown.
import { ComponentFixture } from '@angular/core/testing';

export function el<T extends Element = HTMLElement>(fixture: ComponentFixture<unknown>, selector: string): T {
  const found = (fixture.nativeElement as HTMLElement).querySelector<T>(selector);
  if (!found) throw new Error(`Nothing matches ${selector}`);
  return found;
}

export function all(fixture: ComponentFixture<unknown>, selector: string): HTMLElement[] {
  return [...(fixture.nativeElement as HTMLElement).querySelectorAll<HTMLElement>(selector)];
}

export function text(fixture: ComponentFixture<unknown>, selector?: string): string {
  const node = selector ? el(fixture, selector) : (fixture.nativeElement as HTMLElement);
  return (node.textContent ?? '').replace(/\s+/g, ' ').trim();
}

/** Types into a field as a person would: the value, then the input event forms listen to. */
export function type(fixture: ComponentFixture<unknown>, selector: string, value: string): void {
  const input = el<HTMLInputElement | HTMLTextAreaElement>(fixture, selector);
  input.value = value;
  input.dispatchEvent(new Event('input'));
  fixture.detectChanges();
}

/** Presses the button whose text contains this label, within the selector's elements. */
export function press(fixture: ComponentFixture<unknown>, label: string, selector = 'button'): void {
  const button = all(fixture, selector).find((b) => (b.textContent ?? '').includes(label));
  if (!button) throw new Error(`No ${selector} says "${label}"`);
  button.click();
  fixture.detectChanges();
}

export function key(target: EventTarget, init: KeyboardEventInit): KeyboardEvent {
  const event = new KeyboardEvent('keydown', { bubbles: true, cancelable: true, ...init });
  target.dispatchEvent(event);
  return event;
}
