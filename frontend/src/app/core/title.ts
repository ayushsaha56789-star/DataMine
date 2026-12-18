import { inject, Injectable } from '@angular/core';
import { Title } from '@angular/platform-browser';
import { RouterStateSnapshot, TitleStrategy } from '@angular/router';

/** The route's title, with the number of unread messages in front ("(3) Migrations · DataMine"). */
@Injectable({ providedIn: 'root' })
export class UnreadTitleStrategy extends TitleStrategy {
  private readonly title = inject(Title);
  private base = 'DataMine';
  private unread = 0;

  override updateTitle(snapshot: RouterStateSnapshot): void {
    this.base = this.buildTitle(snapshot) ?? 'DataMine';
    this.apply();
  }

  setUnread(count: number): void {
    if (count === this.unread) return;
    this.unread = count;
    this.apply();
  }

  private apply(): void {
    const n = this.unread > 99 ? '99+' : String(this.unread);
    this.title.setTitle(this.unread > 0 ? `(${n}) ${this.base}` : this.base);
  }
}
