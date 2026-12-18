import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { forkJoin } from 'rxjs';
import { IntegrationsApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { copyText, dateTime, duration, fieldErrors, problemMessage, timeAgo, timeUntil } from '../../core/format';
import {
  DeliveryStatus,
  EventType,
  EventTypeInfo,
  Page,
  Webhook,
  WebhookDelivery,
  WebhookKind,
  WebhookRequest,
} from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { Drawer } from '../../shared/overlays';
import { PageArt } from '../../shared/page-art';
import { Icon, Pager } from '../../shared/ui';

export interface KindInfo {
  kind: WebhookKind;
  label: string;
  glyph: string;
  color: string;
  hint: string;
  placeholder: string;
  help: string;
}

export const WEBHOOK_KINDS: KindInfo[] = [
  {
    kind: 'SLACK',
    label: 'Slack',
    glyph: '#',
    color: '#e01e5a',
    hint: 'A message in a channel',
    placeholder: 'https://hooks.slack.com/services/T…/B…/…',
    help: 'In Slack, add an Incoming Webhook to the channel and paste its address here.',
  },
  {
    kind: 'TEAMS',
    label: 'Microsoft Teams',
    glyph: 'T',
    color: '#5b5fc7',
    hint: 'A card in a channel',
    placeholder: 'https://….logic.azure.com/workflows/…',
    help:
      'In Teams, create a workflow from the template "Post to a channel when a webhook request is received"' +
      ' and paste its address here.',
  },
  {
    kind: 'JSON',
    label: 'JSON',
    glyph: '{ }',
    color: '#0ea5e9',
    hint: 'Any tool that takes a POST',
    placeholder: 'https://example.com/hooks/datamine',
    help: 'DataMine posts each event as JSON, signed in the X-DataMine-Signature header.',
  },
];

/** What most teams want to hear about: things that need a person. */
const PROBLEMS: EventType[] = ['RUN_FAILED', 'RUN_COMPLETED_WITH_WARNINGS', 'SCHEDULE_NOT_STARTED', 'SCHEDULE_PAUSED'];

const STATUS_META: Record<DeliveryStatus, { label: string; tone: string; icon: string }> = {
  DELIVERED: { label: 'Delivered', tone: 'success', icon: 'check_circle' },
  FAILED: { label: 'Failed', tone: 'danger', icon: 'error' },
  RETRYING: { label: 'Retrying', tone: 'warning', icon: 'schedule' },
  PENDING: { label: 'Sending', tone: 'accent', icon: 'send' },
};

interface Draft {
  name: string;
  kind: WebhookKind;
  url: string;
  events: EventType[];
  enabled: boolean;
}

const SNIPPETS = {
  python: `import hashlib, hmac, time

def from_datamine(secret: str, headers, body: bytes) -> bool:
    timestamp = headers.get("X-DataMine-Timestamp", "")
    if not timestamp.isdigit():
        return False
    if abs(time.time() - int(timestamp)) > 300:  # 5 minutes
        return False
    signed = timestamp.encode() + b"." + body
    digest = hmac.new(secret.encode(), signed, hashlib.sha256)
    expected = "sha256=" + digest.hexdigest()
    given = headers.get("X-DataMine-Signature", "")
    return hmac.compare_digest(expected, given)`,
  node: `const crypto = require('node:crypto');

function fromDataMine(secret, headers, rawBody) {
  const timestamp = headers['x-datamine-timestamp'];
  const age = Math.abs(Date.now() / 1000 - Number(timestamp));
  if (!(age <= 300)) return false; // missing, or over 5 minutes
  const expected = 'sha256=' + crypto
    .createHmac('sha256', secret)
    .update(\`\${timestamp}.\${rawBody}\`)
    .digest('hex');
  const given = Buffer.from(headers['x-datamine-signature'] ?? '');
  const want = Buffer.from(expected);
  if (given.length !== want.length) return false;
  return crypto.timingSafeEqual(given, want);
}`,
} as const;

/** Webhooks: DataMine's events in Slack, Microsoft Teams or any tool that takes JSON, with a delivery log. */
@Component({
  selector: 'dm-integrations',
  imports: [FormsModule, Icon, Drawer, PageArt, Pager],
  templateUrl: './integrations.html',
  styleUrls: ['./admin.scss', './integrations.scss'],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class IntegrationsPage {
  private readonly api = inject(IntegrationsApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  protected readonly kinds = WEBHOOK_KINDS;
  protected readonly statusMeta = STATUS_META;
  protected readonly ago = timeAgo;
  protected readonly until = timeUntil;
  protected readonly took = duration;
  protected readonly when = dateTime;

  protected readonly hooks = signal<Webhook[] | null>(null);
  protected readonly events = signal<EventTypeInfo[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly testing = signal<number | null>(null);

  // the editor
  protected readonly formOpen = signal(false);
  protected readonly editing = signal<Webhook | null>(null);
  protected readonly saving = signal(false);
  protected readonly errors = signal<Record<string, string>>({});
  protected draft: Draft = this.emptyDraft('SLACK');

  // a signing secret, shown once
  protected readonly secret = signal<{ id: number; name: string; value: string; isNew: boolean } | null>(null);
  protected readonly snippetLang = signal<keyof typeof SNIPPETS>('python');
  protected readonly snippet = computed(() => SNIPPETS[this.snippetLang()]);
  protected readonly copied = signal<string | null>(null);

  // the delivery log
  protected readonly logFor = signal<Webhook | null>(null);
  protected readonly log = signal<Page<WebhookDelivery> | null>(null);
  protected readonly logStatus = signal<DeliveryStatus | null>(null);
  protected readonly logPage = signal(0);
  protected readonly expanded = signal<number | null>(null);
  protected readonly resending = signal<number | null>(null);

  protected readonly eventGroups = computed(() => [
    { label: 'Runs', items: this.events().filter((e) => e.type.startsWith('RUN_')) },
    { label: 'Schedules', items: this.events().filter((e) => e.type.startsWith('SCHEDULE_')) },
  ]);
  private readonly labels = computed(() => new Map(this.events().map((e) => [e.type, e.label])));
  protected readonly counts = computed(() => {
    const list = this.hooks() ?? [];
    return {
      total: list.length,
      on: list.filter((h) => h.enabled).length,
      paused: list.filter((h) => !h.enabled && h.pausedReason).length,
      waiting: list.reduce((n, h) => n + h.openDeliveries, 0),
    };
  });

  constructor() {
    this.load();
  }

  load(): void {
    forkJoin({ hooks: this.api.list(), events: this.api.events() }).subscribe({
      next: ({ hooks, events }) => {
        this.hooks.set(hooks);
        this.events.set(events);
        this.error.set(null);
      },
      error: (e) => this.error.set(problemMessage(e, 'Could not load the webhooks')),
    });
  }

  private refresh(): void {
    this.api.list({ context: silent() }).subscribe({ next: (hooks) => this.hooks.set(hooks), error: () => undefined });
  }

  protected kindOf(kind: WebhookKind): KindInfo {
    return WEBHOOK_KINDS.find((k) => k.kind === kind) ?? WEBHOOK_KINDS[2];
  }

  protected label(type: EventType): string {
    return this.labels().get(type) ?? type;
  }

  // ── editor ──────────────────────────────────────────────────

  private emptyDraft(kind: WebhookKind): Draft {
    return { name: '', kind, url: '', events: [...PROBLEMS], enabled: true };
  }

  openNew(kind: WebhookKind = 'SLACK'): void {
    this.editing.set(null);
    this.draft = this.emptyDraft(kind);
    this.errors.set({});
    this.formOpen.set(true);
  }

  openEdit(h: Webhook): void {
    this.editing.set(h);
    this.draft = { name: h.name, kind: h.kind, url: '', events: [...h.events], enabled: h.enabled };
    this.errors.set({});
    this.formOpen.set(true);
  }

  protected hasEvent(type: EventType): boolean {
    return this.draft.events.includes(type);
  }

  protected toggleEvent(type: EventType): void {
    this.draft.events = this.hasEvent(type)
      ? this.draft.events.filter((t) => t !== type)
      : [...this.draft.events, type];
  }

  protected preset(which: 'problems' | 'all'): void {
    this.draft.events = which === 'all' ? this.events().map((e) => e.type) : [...PROBLEMS];
  }

  save(): void {
    const d = this.draft;
    const editing = this.editing();
    const e: Record<string, string> = {};
    if (!d.name.trim()) e['name'] = 'Enter a name';
    if (!editing && !d.url.trim()) e['url'] = 'Paste the address to send to';
    if (!d.events.length) e['events'] = 'Choose at least one event';
    this.errors.set(e);
    if (Object.keys(e).length) return;

    const req: WebhookRequest = {
      name: d.name.trim(),
      kind: d.kind,
      url: d.url.trim() || null,
      events: d.events,
      enabled: d.enabled,
    };
    this.saving.set(true);
    if (editing) {
      this.api.update(editing.id, req).subscribe({
        next: (w) => {
          this.saving.set(false);
          this.formOpen.set(false);
          this.replace(w);
          this.toast.success('Webhook saved', w.name);
        },
        error: (err) => this.failed(err),
      });
    } else {
      this.api.create(req).subscribe({
        next: (created) => {
          this.saving.set(false);
          this.formOpen.set(false);
          this.hooks.update((list) => [...(list ?? []), created.webhook].sort((a, b) => a.name.localeCompare(b.name)));
          this.secret.set({ id: created.webhook.id, name: created.webhook.name, value: created.secret, isNew: true });
        },
        error: (err) => this.failed(err),
      });
    }
  }

  private failed(err: unknown): void {
    this.saving.set(false);
    const fe = fieldErrors(err);
    this.errors.set(Object.keys(fe).length ? fe : { form: problemMessage(err) });
  }

  private replace(w: Webhook): void {
    this.hooks.update((list) => list?.map((h) => (h.id === w.id ? w : h)) ?? null);
    if (this.logFor()?.id === w.id) this.logFor.set(w);
  }

  // ── actions ─────────────────────────────────────────────────

  test(h: Webhook): void {
    if (this.testing()) return;
    this.testing.set(h.id);
    this.api.test(h.id).subscribe({
      next: (r) => {
        this.testing.set(null);
        if (r.ok) {
          this.toast.success(
            'Test message delivered',
            `${h.name} answered HTTP ${r.responseStatus} in ${duration(r.durationMs)}.`,
          );
        } else {
          this.toast.error('Test message not delivered', r.error ?? 'The receiver did not answer.');
        }
        this.refresh();
        if (this.logFor()?.id === h.id) this.loadLog();
      },
      error: (e) => {
        this.testing.set(null);
        this.toast.error('Could not send the test', problemMessage(e));
      },
    });
  }

  toggle(h: Webhook): void {
    this.api.update(h.id, { name: h.name, kind: h.kind, events: h.events, enabled: !h.enabled }).subscribe({
      next: (w) => {
        this.replace(w);
        this.toast.info(w.enabled ? 'Webhook switched on' : 'Webhook switched off', w.name);
      },
      error: (e) => this.toast.error('Could not change the webhook', problemMessage(e)),
    });
  }

  async remove(h: Webhook): Promise<void> {
    const ok = await this.confirm.ask({
      title: `Delete ${h.name}?`,
      message:
        'DataMine stops sending to it at once. Its delivery log goes too' +
        (h.openDeliveries ? `, with ${h.openDeliveries} message(s) still waiting to be sent.` : '.'),
      confirmText: 'Delete webhook',
      danger: true,
      icon: 'delete',
    });
    if (!ok) return;
    this.api.delete(h.id).subscribe({
      next: () => {
        this.hooks.update((list) => list?.filter((x) => x.id !== h.id) ?? null);
        if (this.logFor()?.id === h.id) this.logFor.set(null);
        this.toast.success('Webhook deleted', h.name);
      },
      error: (e) => this.toast.error('Could not delete the webhook', problemMessage(e)),
    });
  }

  async regenerate(h: Webhook): Promise<void> {
    const ok = await this.confirm.ask({
      title: 'Make a new signing secret?',
      message:
        'The old secret stops working at once: messages from now on are signed with the new one, so update the' +
        ' receiver right after.',
      confirmText: 'Make a new secret',
      icon: 'key',
    });
    if (!ok) return;
    this.api.regenerateSecret(h.id).subscribe({
      next: (s) => {
        this.formOpen.set(false);
        this.secret.set({ id: h.id, name: h.name, value: s.secret, isNew: false });
      },
      error: (e) => this.toast.error('Could not make a new secret', problemMessage(e)),
    });
  }

  async copy(text: string, what: string): Promise<void> {
    if (await copyText(text)) {
      this.copied.set(what);
      setTimeout(() => this.copied.set(null), 1600);
    } else {
      this.toast.warn('Could not copy', 'Select the text and copy it by hand.');
    }
  }

  testFromSecret(): void {
    const s = this.secret();
    const h = this.hooks()?.find((x) => x.id === s?.id);
    if (h) this.test(h);
  }

  // ── delivery log ────────────────────────────────────────────

  openLog(h: Webhook): void {
    this.logFor.set(h);
    this.logStatus.set(null);
    this.logPage.set(0);
    this.expanded.set(null);
    this.log.set(null);
    this.loadLog();
  }

  filterLog(status: DeliveryStatus | null): void {
    this.logStatus.set(status);
    this.logPage.set(0);
    this.loadLog();
  }

  goToPage(page: number): void {
    this.logPage.set(page);
    this.loadLog();
  }

  loadLog(): void {
    const h = this.logFor();
    if (!h) return;
    this.api.deliveries(h.id, { status: this.logStatus(), page: this.logPage(), size: 20 }).subscribe({
      next: (p) => this.log.set(p),
      error: (e) => {
        this.log.set({ content: [], page: 0, size: 20, totalElements: 0, totalPages: 0 });
        this.toast.error('Could not load the delivery log', problemMessage(e));
      },
    });
  }

  protected pretty(payload: string): string {
    try {
      return JSON.stringify(JSON.parse(payload), null, 2);
    } catch {
      return payload;
    }
  }

  resend(d: WebhookDelivery): void {
    const h = this.logFor();
    if (!h || this.resending()) return;
    this.resending.set(d.id);
    this.api.resend(h.id, d.id).subscribe({
      next: () => {
        this.resending.set(null);
        this.toast.info('Sending it again', 'It goes out within a few seconds.');
        this.loadLog();
        this.refresh();
        setTimeout(() => this.loadLog(), 4000);
      },
      error: (e) => {
        this.resending.set(null);
        this.toast.error('Could not send it again', problemMessage(e));
      },
    });
  }
}
