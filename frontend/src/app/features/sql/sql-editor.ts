import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  effect,
  inject,
  input,
  model,
  output,
  signal,
  viewChild,
} from '@angular/core';
import { DomSanitizer } from '@angular/platform-browser';
import {
  SQL_FUNCTIONS,
  SQL_KEYWORDS,
  formatSql,
  highlight,
  lineOf,
  statementAt,
  statements,
  tokenize,
} from '../../core/sql-text';

/** Something the editor can complete: a table, view or column (from the parent), a keyword or a function. */
export interface Completion {
  label: string;
  insert: string;
  kind: 'table' | 'view' | 'column' | 'keyword' | 'function';
  detail?: string;
  /** Lower-case table of a column, or schema of a table: offered after "parent." */
  parent?: string;
}

/** What Run would execute: the selection, or the statement under the cursor. */
export interface RunTarget {
  kind: 'selection' | 'statement' | 'none';
  text: string;
  fromLine: number;
  toLine: number;
  /** Statements in the editor. */
  count: number;
}

interface Suggestions {
  items: Completion[];
  index: number;
  top: number;
  left: number;
  from: number;
  to: number;
}

const KEYWORD_ITEMS: Completion[] = [
  ...[...SQL_KEYWORDS].map((k) => ({ label: k, insert: k, kind: 'keyword' as const })),
  ...[...SQL_FUNCTIONS].map((f) => ({ label: f, insert: f, kind: 'function' as const, detail: 'function' })),
];

const KIND_ICON: Record<Completion['kind'], string> = {
  table: 'table',
  view: 'visibility',
  column: 'view_column',
  keyword: 'key',
  function: 'function',
};

/**
 * A SQL editor: a textarea over a highlighted copy of its text, with line numbers. Ctrl/Cmd+Enter runs the
 * selection or the statement under the cursor, Ctrl/Cmd+S saves, Ctrl+/ comments lines out, Tab indents,
 * Shift+Alt+F formats and Ctrl+Space (or typing) completes names. Edits go through the browser's undo history.
 */
@Component({
  selector: 'dm-sql-editor',
  template: `
    <div class="ed" [class.focus]="focused()" [style.height]="height()">
      <div class="gutter" aria-hidden="true">
        <div class="lines" [style.transform]="'translateY(' + -scrollTop() + 'px)'">
          @for (n of lineNumbers(); track n) {
            <div [class.cur]="n >= target().fromLine && n <= target().toLine">{{ n }}</div>
          }
        </div>
      </div>
      <div class="area">
        <pre class="hl sql-hl" #hl aria-hidden="true" [innerHTML]="html()"></pre>
        <textarea
          #ta
          class="ta"
          spellcheck="false"
          autocapitalize="off"
          autocomplete="off"
          wrap="off"
          aria-label="SQL query"
          [attr.placeholder]="placeholder()"
          (input)="onInput($event)"
          (keydown)="onKey($event)"
          (scroll)="onScroll()"
          (keyup)="caretMoved()"
          (mouseup)="caretMoved()"
          (select)="caretMoved()"
          (focus)="focused.set(true); caretMoved()"
          (blur)="focused.set(false); suggest.set(null)"
        ></textarea>
        @if (suggest(); as s) {
          <ul class="ac" role="listbox" [style.top.px]="s.top" [style.left.px]="s.left">
            @for (it of s.items; track it.kind + it.label + (it.parent ?? ''); let i = $index) {
              <li
                role="option"
                [class.on]="i === s.index"
                [attr.aria-selected]="i === s.index"
                (mousedown)="$event.preventDefault(); accept(i)"
              >
                <span class="k" [class]="'k k-' + it.kind">{{ kindIcon[it.kind] }}</span>
                <span class="l">{{ it.label }}</span>
                @if (it.detail) {
                  <span class="d">{{ it.detail }}</span>
                }
              </li>
            }
          </ul>
        }
      </div>
    </div>
  `,
  styles: `
    :host {
      display: block;
    }
    .ed {
      position: relative;
      display: flex;
      min-height: 150px;
      max-height: 75vh;
      resize: vertical;
      overflow: hidden;
      border-radius: var(--radius);
      background: var(--code-bg);
      border: 1px solid rgba(255, 255, 255, 0.07);
      transition:
        border-color 0.15s,
        box-shadow 0.15s;
    }
    .ed.focus {
      border-color: rgba(var(--a-rgb), 0.55);
      box-shadow: 0 0 0 3px rgba(var(--a-rgb), 0.14);
    }
    .gutter {
      flex: 0 0 auto;
      min-width: 44px;
      overflow: hidden;
      padding: 12px 0;
      border-right: 1px solid rgba(255, 255, 255, 0.06);
      background: rgba(255, 255, 255, 0.015);
      user-select: none;
    }
    .lines div {
      padding: 0 10px 0 8px;
      text-align: right;
      color: #4f4c72;
      font: 0.8rem/1.65 var(--font-mono);
      height: calc(0.8rem * 1.65);
    }
    .lines div.cur {
      color: #c4b5fd;
      background: rgba(var(--a-rgb), 0.1);
    }
    .area {
      position: relative;
      flex: 1;
      min-width: 0;
    }
    .hl,
    .ta {
      position: absolute;
      inset: 0;
      margin: 0;
      padding: 12px 14px;
      border: 0;
      font: 0.8rem/1.65 var(--font-mono);
      letter-spacing: 0;
      white-space: pre;
      tab-size: 2;
      overflow: auto;
    }
    .hl {
      color: #e7e5f7;
      overflow: hidden;
      pointer-events: none;
    }
    .ta {
      background: transparent;
      color: transparent;
      -webkit-text-fill-color: transparent;
      caret-color: #f5f3ff;
      resize: none;
      outline: none;
    }
    .ta::placeholder {
      color: #6b6890;
      -webkit-text-fill-color: #6b6890;
    }
    .ta::selection {
      background: rgba(var(--a-rgb), 0.35);
    }
    .ac {
      position: absolute;
      z-index: 5;
      margin: 0;
      padding: 4px;
      list-style: none;
      min-width: 220px;
      max-width: 420px;
      max-height: 260px;
      overflow-y: auto;
      border-radius: 10px;
      background: var(--surface-solid, #1b1833);
      border: 1px solid var(--border-strong, rgba(255, 255, 255, 0.14));
      box-shadow: 0 12px 32px rgba(0, 0, 0, 0.45);
      font: 0.8rem var(--font-mono);
    }
    .ac li {
      display: flex;
      align-items: center;
      gap: 8px;
      padding: 5px 8px;
      border-radius: 7px;
      color: var(--text-2);
      cursor: pointer;
      white-space: nowrap;
    }
    .ac li.on {
      background: rgba(var(--a-rgb), 0.18);
      color: var(--text);
    }
    .k {
      font-family: 'Material Symbols Rounded';
      font-size: 16px;
      color: var(--text-3);
      flex: 0 0 auto;
    }
    .k-table,
    .k-view {
      color: #67e8f9;
    }
    .k-column {
      color: #c4b5fd;
    }
    .k-function {
      color: #fdba74;
    }
    .l {
      overflow: hidden;
      text-overflow: ellipsis;
    }
    .d {
      margin-left: auto;
      padding-left: 12px;
      color: var(--text-3);
      font-size: 0.72rem;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SqlEditor {
  /** The text; two-way. */
  readonly value = model('');
  readonly placeholder = input('');
  readonly height = input('280px');
  /** Tables, views and columns to complete (keywords and functions are built in). */
  readonly completions = input<Completion[]>([]);
  readonly runRequested = output<void>();
  readonly saveRequested = output<void>();

  private readonly sanitizer = inject(DomSanitizer);
  private readonly ta = viewChild.required<ElementRef<HTMLTextAreaElement>>('ta');
  private readonly hl = viewChild.required<ElementRef<HTMLPreElement>>('hl');

  protected readonly kindIcon = KIND_ICON;
  protected readonly focused = signal(false);
  protected readonly scrollTop = signal(0);
  protected readonly suggest = signal<Suggestions | null>(null);
  readonly target = signal<RunTarget>({ kind: 'none', text: '', fromLine: 0, toLine: 0, count: 0 });

  protected readonly html = computed(() => this.sanitizer.bypassSecurityTrustHtml(highlight(this.value()) + '\n'));
  protected readonly lineNumbers = computed(() => {
    const v = this.value();
    let n = 1;
    for (let i = 0; i < v.length; i++) if (v.charCodeAt(i) === 10) n++;
    return Array.from({ length: n }, (_, i) => i + 1);
  });

  private quiet = false;
  private canvas: HTMLCanvasElement | null = null;

  constructor() {
    // text set from outside (a history entry, a saved query) reaches the textarea; typing does not loop back
    effect(() => {
      const v = this.value();
      const el = this.ta().nativeElement;
      if (el.value !== v) {
        el.value = v;
        this.caretMoved();
      }
    });
  }

  // ------------------------------------------------------------------ public API

  focus(): void {
    this.ta().nativeElement.focus();
  }

  /** Puts text at the cursor (replacing a selection), as if typed. */
  insert(text: string): void {
    const el = this.ta().nativeElement;
    this.replaceRange(el.selectionStart, el.selectionEnd, text);
  }

  /** Replaces the whole text; Ctrl+Z brings the old one back. */
  setText(text: string): void {
    this.replaceRange(0, this.ta().nativeElement.value.length, text);
    this.setCaret(text.length);
  }

  /** Adds a statement after the others and puts the cursor in it, so Run runs it. */
  appendStatement(sql: string): void {
    const el = this.ta().nativeElement;
    const v = el.value;
    const trimmed = v.replace(/\s+$/, '');
    const sep = !trimmed ? '' : trimmed.endsWith(';') ? '\n\n' : ';\n\n';
    const text = sep + sql + ';';
    this.replaceRange(trimmed.length, v.length, text);
    this.setCaret(trimmed.length + sep.length + sql.length);
  }

  format(): void {
    const v = this.ta().nativeElement.value;
    const formatted = formatSql(v);
    if (formatted !== v) this.setText(formatted);
  }

  // ------------------------------------------------------------------ events

  protected onInput(e: Event): void {
    const el = this.ta().nativeElement;
    this.value.set(el.value);
    this.caretMoved();
    const typed = (e as InputEvent).data;
    if (this.quiet) return;
    if (typed && /^[A-Za-z_.]$/.test(typed)) this.openSuggestions(false);
    else if (this.suggest()) this.openSuggestions(false);
  }

  protected onScroll(): void {
    const el = this.ta().nativeElement;
    const hl = this.hl().nativeElement;
    hl.scrollTop = el.scrollTop;
    hl.scrollLeft = el.scrollLeft;
    this.scrollTop.set(el.scrollTop);
    if (this.suggest()) this.suggest.set(null);
  }

  protected onKey(e: KeyboardEvent): void {
    const mod = e.ctrlKey || e.metaKey;
    const s = this.suggest();
    if (s) {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        const n = s.items.length;
        this.suggest.set({ ...s, index: (s.index + (e.key === 'ArrowDown' ? 1 : n - 1)) % n });
        return;
      }
      if ((e.key === 'Enter' && !mod) || e.key === 'Tab') {
        e.preventDefault();
        this.accept(s.index);
        return;
      }
      if (e.key === 'Escape') {
        e.preventDefault();
        e.stopPropagation();
        this.suggest.set(null);
        return;
      }
    }
    if (mod && e.key === 'Enter') {
      e.preventDefault();
      this.caretMoved();
      this.runRequested.emit();
    } else if (mod && e.key.toLowerCase() === 's') {
      e.preventDefault();
      this.saveRequested.emit();
    } else if (mod && e.key === '/') {
      e.preventDefault();
      this.toggleComment();
    } else if (mod && e.key === ' ') {
      e.preventDefault();
      this.openSuggestions(true);
    } else if (e.shiftKey && e.altKey && (e.key === 'F' || e.key === 'f' || e.code === 'KeyF')) {
      e.preventDefault();
      this.format();
    } else if (e.key === 'Tab' && !mod && !e.altKey) {
      e.preventDefault();
      this.tab(e.shiftKey);
    } else if (e.key === 'Enter' && !mod && !e.shiftKey && !e.altKey) {
      e.preventDefault();
      this.newline();
    }
  }

  /** Recomputes what Run would execute. */
  caretMoved(): void {
    const el = this.ta().nativeElement;
    const v = el.value;
    const s = el.selectionStart;
    const e = el.selectionEnd;
    const count = statements(v).length;
    if (e > s && v.slice(s, e).trim()) {
      this.target.set({ kind: 'selection', text: v.slice(s, e), fromLine: lineOf(v, s), toLine: lineOf(v, e), count });
      return;
    }
    const st = statementAt(v, s);
    this.target.set(
      st
        ? { kind: 'statement', text: st.text, fromLine: lineOf(v, st.start), toLine: lineOf(v, st.end), count }
        : { kind: 'none', text: '', fromLine: 0, toLine: 0, count },
    );
  }

  // ------------------------------------------------------------------ editing

  private replaceRange(start: number, end: number, text: string): void {
    const el = this.ta().nativeElement;
    el.focus();
    el.setSelectionRange(start, end);
    this.quiet = true;
    let done = false;
    try {
      done = text ? document.execCommand('insertText', false, text) : document.execCommand('delete');
    } catch {
      done = false;
    }
    if (!done) {
      el.setRangeText(text, start, end, 'end');
      el.dispatchEvent(new Event('input', { bubbles: true }));
    }
    this.quiet = false;
  }

  private setCaret(pos: number): void {
    const el = this.ta().nativeElement;
    el.setSelectionRange(pos, pos);
    this.caretMoved();
  }

  private newline(): void {
    const el = this.ta().nativeElement;
    const v = el.value;
    const s = el.selectionStart;
    const lineStart = v.lastIndexOf('\n', s - 1) + 1;
    const indent = /^[ \t]*/.exec(v.slice(lineStart, s))![0];
    const extra = /\(\s*$/.test(v.slice(lineStart, s)) ? '  ' : '';
    this.replaceRange(s, el.selectionEnd, '\n' + indent + extra);
  }

  private tab(outdent: boolean): void {
    const el = this.ta().nativeElement;
    const v = el.value;
    const multiLine = v.slice(el.selectionStart, el.selectionEnd).includes('\n');
    if (!outdent && !multiLine) {
      this.replaceRange(el.selectionStart, el.selectionEnd, '  ');
      return;
    }
    this.editLines((line) => (outdent ? line.replace(/^ {1,2}|^\t/, '') : line ? '  ' + line : line));
  }

  private toggleComment(): void {
    const el = this.ta().nativeElement;
    const v = el.value;
    const { from, to } = this.lineBlock(v, el.selectionStart, el.selectionEnd);
    const lines = v.slice(from, to).split('\n');
    const commented = lines.filter((l) => l.trim()).every((l) => /^\s*--/.test(l));
    this.editLines((l) => (commented ? l.replace(/^(\s*)-- ?/, '$1') : l.trim() ? l.replace(/^(\s*)/, '$1-- ') : l));
  }

  private lineBlock(v: string, s: number, e: number): { from: number; to: number } {
    const from = v.lastIndexOf('\n', s - 1) + 1;
    const last = e > s && v[e - 1] === '\n' ? e - 1 : e;
    const nl = v.indexOf('\n', last);
    return { from, to: nl < 0 ? v.length : nl };
  }

  private editLines(change: (line: string) => string): void {
    const el = this.ta().nativeElement;
    const v = el.value;
    const { from, to } = this.lineBlock(v, el.selectionStart, el.selectionEnd);
    const text = v.slice(from, to).split('\n').map(change).join('\n');
    if (text === v.slice(from, to)) return;
    this.replaceRange(from, to, text);
    el.setSelectionRange(from, from + text.length);
    this.caretMoved();
  }

  // ------------------------------------------------------------------ completion

  protected accept(index: number): void {
    const s = this.suggest();
    const item = s?.items[index];
    if (!s || !item) return;
    this.suggest.set(null);
    const text = item.kind === 'function' ? item.insert + '()' : item.insert;
    this.replaceRange(s.from, s.to, text);
    if (item.kind === 'function') this.setCaret(s.from + text.length - 1);
    else this.caretMoved();
  }

  private openSuggestions(force: boolean): void {
    const el = this.ta().nativeElement;
    const pos = el.selectionStart;
    if (el.selectionEnd !== pos) return this.suggest.set(null);
    const before = el.value.slice(0, pos);
    if (insideText(before)) return this.suggest.set(null);
    const m = /(?:([A-Za-z_][\w$#]*|"[^"\n]+"|\[[^\]\n]+\])\.)?([A-Za-z_][\w$#]*)?$/.exec(before);
    const qualifier = m?.[1] ? unquote(m[1]) : null;
    const prefix = m?.[2] ?? '';
    if (!force && !qualifier && prefix.length < 2) return this.suggest.set(null);

    const all = this.completions();
    let pool: Completion[];
    if (qualifier) {
      const q = qualifier.toLowerCase();
      const table = aliasTable(el.value, qualifier) ?? q;
      pool = all.filter(
        (c) =>
          (c.kind === 'column' && c.parent === table) || ((c.kind === 'table' || c.kind === 'view') && c.parent === q),
      );
    } else {
      pool = [...all, ...KEYWORD_ITEMS];
    }
    const p = prefix.toLowerCase();
    const starts = pool.filter((c) => c.label.toLowerCase().startsWith(p));
    const contains = p
      ? pool.filter((c) => !c.label.toLowerCase().startsWith(p) && c.label.toLowerCase().includes(p))
      : [];
    const seen = new Set<string>();
    const items = [...starts, ...contains]
      .filter((c) => {
        const key = c.kind + ':' + c.label + ':' + (c.kind === 'column' && !qualifier ? '' : (c.parent ?? ''));
        if (seen.has(key)) return false;
        seen.add(key);
        return true;
      })
      .slice(0, 14);
    if (!items.length || (!force && items.length === 1 && items[0].label.toLowerCase() === p)) {
      return this.suggest.set(null);
    }

    const { cw, lh, pt, pl } = this.metrics(el);
    const line = lineOf(before, before.length) - 1;
    const col = before.length - (before.lastIndexOf('\n') + 1) - prefix.length;
    const top = pt + (line + 1) * lh - el.scrollTop + 4;
    const left = Math.max(4, Math.min(pl + col * cw - el.scrollLeft - 8, el.clientWidth - 240));
    this.suggest.set({ items, index: 0, top, left, from: pos - prefix.length, to: pos });
  }

  private metrics(el: HTMLTextAreaElement): { cw: number; lh: number; pt: number; pl: number } {
    const cs = getComputedStyle(el);
    this.canvas ??= document.createElement('canvas');
    const ctx = this.canvas.getContext('2d');
    let cw = parseFloat(cs.fontSize) * 0.6;
    if (ctx) {
      ctx.font = `${cs.fontSize} ${cs.fontFamily}`;
      cw = ctx.measureText('M'.repeat(20)).width / 20;
    }
    const lh = parseFloat(cs.lineHeight) || parseFloat(cs.fontSize) * 1.65;
    return { cw, lh, pt: parseFloat(cs.paddingTop) || 0, pl: parseFloat(cs.paddingLeft) || 0 };
  }
}

/** The cursor is inside a string or a comment. */
function insideText(before: string): boolean {
  const last = tokenize(before.slice(-4000)).at(-1);
  if (!last) return false;
  if (last.kind === 'com') return last.text.startsWith('--') || !last.text.endsWith('*/');
  if (last.kind === 'str') {
    const t = last.text;
    if (t.startsWith('$')) {
      const tag = /^\$\w*\$/.exec(t)?.[0] ?? '$$';
      return t.length < tag.length * 2 || !t.endsWith(tag);
    }
    return t.length < 2 || !t.endsWith("'") || /^[A-Za-z]?'$/.test(t);
  }
  return false;
}

function unquote(name: string): string {
  if (name.startsWith('"')) return name.slice(1, -1).replace(/""/g, '"');
  if (name.startsWith('[')) return name.slice(1, -1).replace(/]]/g, ']');
  return name;
}

/** The table an alias stands for: "FROM orders o" or "JOIN customers AS c". */
function aliasTable(sql: string, alias: string): string | null {
  const re =
    /\b(?:FROM|JOIN)\s+((?:"[^"]+"|\[[^\]]+\]|[\w$#]+)(?:\.(?:"[^"]+"|\[[^\]]+\]|[\w$#]+))?)(?:\s+(?:AS\s+)?([A-Za-z_][\w$#]*))?/gi;
  const a = alias.toLowerCase();
  let m: RegExpExecArray | null;
  while ((m = re.exec(sql))) {
    const parts = m[1].match(/"[^"]+"|\[[^\]]+\]|[\w$#]+/g) ?? [];
    const table = unquote(parts[parts.length - 1] ?? '').toLowerCase();
    const al = m[2];
    if (al && al.toLowerCase() === a && !SQL_KEYWORDS.has(al.toUpperCase())) return table;
    if (table === a) return table;
  }
  return null;
}
