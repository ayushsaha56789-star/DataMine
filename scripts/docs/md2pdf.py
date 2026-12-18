#!/usr/bin/env python3
"""Render DataMine's Markdown docs (headings, paragraphs, lists, tables, code) to styled A4 PDFs.

Usage:  python3 scripts/docs/md2pdf.py docs/PLAN.md docs/PLAN.pdf
Needs:  reportlab (pip install reportlab) and the DejaVu fonts (fonts-dejavu on Debian/Ubuntu).
Diagrams are inserted where the Markdown contains <!-- diagram:architecture|schema|migration -->.
"""
import os
import re
import sys

from reportlab.graphics.shapes import Drawing, Line, Polygon, Rect, String
from reportlab.lib import colors
from reportlab.lib.enums import TA_LEFT
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import (CondPageBreak, KeepTogether, Paragraph, Preformatted, SimpleDocTemplate, Spacer,
                                Table, TableStyle)

FONT_DIR = "/usr/share/fonts/truetype/dejavu"
pdfmetrics.registerFont(TTFont("Sans", os.path.join(FONT_DIR, "DejaVuSans.ttf")))
pdfmetrics.registerFont(TTFont("Sans-Bold", os.path.join(FONT_DIR, "DejaVuSans-Bold.ttf")))
pdfmetrics.registerFont(TTFont("Mono", os.path.join(FONT_DIR, "DejaVuSansMono.ttf")))
pdfmetrics.registerFontFamily("Sans", normal="Sans", bold="Sans-Bold", italic="Sans", boldItalic="Sans-Bold")

INK = colors.HexColor("#1e1b2e")
MUTED = colors.HexColor("#5b5873")
ACCENT = colors.HexColor("#7c3aed")
ACCENT2 = colors.HexColor("#0891b2")
SOFT = colors.HexColor("#f4f1fd")
LINE = colors.HexColor("#ddd6fe")
CODE_BG = colors.HexColor("#f3f4f8")
STATUS = {
    "DONE": colors.HexColor("#15803d"), "NEXT": colors.HexColor("#b45309"),
    "PLANNED": colors.HexColor("#475569"), "FOUNDATION BUILT, PAUSED": colors.HexColor("#0e7490"),
}

PAGE_W, PAGE_H = A4
MARGIN = 17 * mm
CONTENT_W = PAGE_W - 2 * MARGIN

S = {
    "title": ParagraphStyle("title", fontName="Sans-Bold", fontSize=24, leading=29, textColor=INK, spaceAfter=4),
    "subtitle": ParagraphStyle("subtitle", fontName="Sans", fontSize=10.5, leading=15, textColor=MUTED, spaceAfter=10),
    "h2": ParagraphStyle("h2", fontName="Sans-Bold", fontSize=15, leading=19, textColor=ACCENT, spaceBefore=14, spaceAfter=6, keepWithNext=1),
    "h3": ParagraphStyle("h3", fontName="Sans-Bold", fontSize=11.5, leading=15, textColor=INK, spaceBefore=9, spaceAfter=4, keepWithNext=1),
    "body": ParagraphStyle("body", fontName="Sans", fontSize=9.4, leading=13.6, textColor=INK, spaceAfter=5, alignment=TA_LEFT),
    "bullet": ParagraphStyle("bullet", fontName="Sans", fontSize=9.4, leading=13.4, textColor=INK, spaceAfter=2.5),
    "cell": ParagraphStyle("cell", fontName="Sans", fontSize=8.3, leading=11, textColor=INK),
    "head": ParagraphStyle("head", fontName="Sans-Bold", fontSize=8.3, leading=11, textColor=colors.white),
    "code": ParagraphStyle("code", fontName="Mono", fontSize=7.8, leading=10.4, textColor=INK),
}


def inline(text):
    """Markdown inline markup -> reportlab mini-HTML."""
    text = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    text = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", r"\1", text)
    text = re.sub(r"`([^`]+)`", r'<font face="Mono" backColor="#eceaf6">\1</font>', text)
    text = re.sub(r"\*\*([^*]+)\*\*", r"<b>\1</b>", text)
    return text


# ---------------------------------------------------------------- diagrams

def box(d, x, y, w, h, title, sub=None, fill=SOFT, stroke=ACCENT, title_color=INK, size=8.5):
    d.add(Rect(x, y, w, h, rx=6, ry=6, fillColor=fill, strokeColor=stroke, strokeWidth=1))
    ty = y + h / 2 + (3 if sub else -3)
    d.add(String(x + w / 2, ty, title, fontName="Sans-Bold", fontSize=size, fillColor=title_color, textAnchor="middle"))
    if sub:
        for i, line in enumerate(sub.split("\n")):
            d.add(String(x + w / 2, ty - 11 - i * 9.5, line, fontName="Sans", fontSize=6.9, fillColor=MUTED, textAnchor="middle"))


def arrow(d, x1, y1, x2, y2, color=MUTED, dashed=False):
    line = Line(x1, y1, x2, y2, strokeColor=color, strokeWidth=1.1)
    if dashed:
        line.strokeDashArray = [3, 2]
    d.add(line)
    import math
    ang = math.atan2(y2 - y1, x2 - x1)
    s = 5
    p1 = (x2 - s * math.cos(ang - 0.45), y2 - s * math.sin(ang - 0.45))
    p2 = (x2 - s * math.cos(ang + 0.45), y2 - s * math.sin(ang + 0.45))
    d.add(Polygon([x2, y2, p1[0], p1[1], p2[0], p2[1]], fillColor=color, strokeColor=color))


def diagram_architecture():
    w, h = CONTENT_W, 300
    d = Drawing(w, h)
    cx = w / 2
    box(d, cx - 95, 255, 190, 36, "Browser — Angular 22 UI", ":4200 (/api forwarded to the gateway)", fill=colors.HexColor("#ede9fe"))
    arrow(d, cx, 255, cx, 228)
    box(d, cx - 120, 190, 240, 36, "api-gateway  :8080", "Spring Cloud Gateway · JWT check · routing · CORS",
        fill=colors.HexColor("#cffafe"), stroke=ACCENT2)
    box(d, w - 128, 190, 128, 36, "discovery-server :8761", "Eureka registry", fill=colors.white, stroke=MUTED)
    arrow(d, cx + 120, 208, w - 130, 208, dashed=True)
    names = [("auth-service", ":8081", ":8081 · users · roles\nJWT · audit trail"),
             ("connection-service", ":8082", ":8082 · encrypted profiles\nexplorer · test"),
             ("schema-service", ":8083", ":8083 · type mapping\nDDL · compare · apply"),
             ("migration-service", ":8084", ":8084 · Spring Batch\ntransforms · progress")]
    bw, gap = (w - 3 * 12) / 4, 12
    for i, (n, port, sub) in enumerate(names):
        x = i * (bw + gap)
        arrow(d, cx, 190, x + bw / 2, 158)
        box(d, x, 108, bw, 50, n, sub, fill=colors.white)
        d.add(Rect(x + bw / 2 - 34, 76, 68, 20, rx=8, ry=8, fillColor=colors.HexColor("#f1f5f9"), strokeColor=MUTED, strokeWidth=0.7))
        d.add(String(x + bw / 2, 83, "own DB (H2/PG)", fontName="Sans", fontSize=6.3, fillColor=MUTED, textAnchor="middle"))
        arrow(d, x + bw / 2, 108, x + bw / 2, 97, color=colors.HexColor("#94a3b8"))
    box(d, bw * 0.75, 14, w - bw * 1.5, 40, "Source & target databases",
        "Oracle · SQL Server · PostgreSQL · IBM Db2  (via datamine-dialect engine)",
        fill=colors.HexColor("#fef3c7"), stroke=colors.HexColor("#d97706"))
    for i in (1, 2, 3):
        x = i * (bw + gap) + bw / 2
        arrow(d, x, 76, min(max(x, bw * 0.75 + 20), w - bw * 0.75 - 20), 55, color=colors.HexColor("#d97706"))
    return d


def chevrons(steps, height=64):
    w = CONTENT_W
    d = Drawing(w, height)
    n = len(steps)
    gap = 6
    bw = (w - gap * (n - 1)) / n
    palette = [colors.HexColor(c) for c in ("#ede9fe", "#e0e7ff", "#cffafe", "#dcfce7", "#fef3c7", "#fee2e2", "#f1f5f9")]
    for i, (title, sub) in enumerate(steps):
        x = i * (bw + gap)
        box(d, x, 8, bw, height - 16, title, sub, fill=palette[i % len(palette)], size=7.6)
        if i < n - 1:
            arrow(d, x + bw, height / 2, x + bw + gap, height / 2, color=ACCENT)
    return d


def diagram_schema():
    return chevrons([("1 Select", "source & target\nschemas, tables"), ("2 Read", "metadata on\nboth sides"),
                     ("3 Map types", "canonical model\n+ custom rules"), ("4 Compare", "create / alter /\nrecreate / skip"),
                     ("5 Review", "DDL, warnings,\ndownload .sql"), ("6 Apply", "tables, then\nforeign keys"),
                     ("7 History", "per-statement\nresults kept")], height=70)


def diagram_migration():
    w, h = CONTENT_W, 196
    d = Drawing(w, h)
    side, gap = 92, 20
    box(d, 0, 76, side, 92, "1  PREPARE", "check connections\ncreate missing tables\ntruncate targets\ncount source rows",
        fill=colors.HexColor("#ede9fe"), size=7.8)
    cx, cw = side + gap, w - 2 * (side + gap)
    d.add(Rect(cx, 40, cw, 152, rx=8, ry=8, fillColor=colors.HexColor("#f0fdfa"), strokeColor=ACCENT2, strokeWidth=1))
    d.add(String(cx + cw / 2, 178, "2  COPY — one partition per table, tables in parallel", fontName="Sans-Bold",
                 fontSize=8, fillColor=INK, textAnchor="middle"))
    inner_gap = 12
    sw = (cw - 20 - 2 * inner_gap) / 3
    labels = [("Reader", "streaming cursor\nWHERE filter\nrow limit"),
              ("Transform", "rename, drop, retype\n23 transforms\ncomputed cols"),
              ("Writer", "JDBC batches\n1 chunk = 1 commit\nskip bad rows")]
    for i, (title, sub) in enumerate(labels):
        x = cx + 10 + i * (sw + inner_gap)
        box(d, x, 92, sw, 70, title, sub, fill=colors.white, stroke=ACCENT2, size=7.8)
        if i < 2:
            arrow(d, x + sw, 127, x + sw + inner_gap, 127, color=ACCENT2)
    d.add(String(cx + cw / 2, 72, "bad rows logged & skipped up to the limit · progress per chunk",
                 fontName="Sans", fontSize=6.8, fillColor=MUTED, textAnchor="middle"))
    d.add(String(cx + cw / 2, 58, "stop = finish chunk · restart = resume from last commit",
                 fontName="Sans", fontSize=6.8, fillColor=MUTED, textAnchor="middle"))
    fx = cx + cw + gap
    box(d, fx, 76, side, 92, "3  FINALIZE", "add foreign keys\nreset identity values\nvalidate row counts\nset job result",
        fill=colors.HexColor("#dcfce7"), stroke=colors.HexColor("#15803d"), size=7.8)
    arrow(d, side, 122, cx, 122, color=ACCENT)
    arrow(d, cx + cw, 122, fx, 122, color=ACCENT)
    box(d, 0, 4, w, 26, "Live UI: progress ring · per-table bars · rows/s · ETA · log console (polled every 2 s)", None,
        fill=colors.HexColor("#fafafa"), stroke=MUTED, size=7.6)
    return d


DIAGRAMS = {"architecture": diagram_architecture, "schema": diagram_schema, "migration": diagram_migration}


# ---------------------------------------------------------------- markdown parsing

def make_table(rows):
    header, body = rows[0], rows[1:]
    ncol = len(header)
    def plain(t):
        return re.sub(r"[`*]", "", re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", t))

    def col_cells(i):
        return [plain(r[i]) if i < len(r) else "" for r in rows]

    pad = 11
    min_w = []
    for i in range(ncol):
        words = [w for c in col_cells(i) for w in c.split()] or [""]
        widest = max(max(pdfmetrics.stringWidth(w, "Sans-Bold", 8.3), pdfmetrics.stringWidth(w, "Mono", 8.3)) for w in words)
        min_w.append(min(widest + pad, CONTENT_W * 0.4))
    natural = [max(pdfmetrics.stringWidth(c, "Sans", 8.3) for c in col_cells(i)) + pad for i in range(ncol)]
    spare = CONTENT_W - sum(min_w)
    if spare > 0:
        extra = [max(n - m, 0) for n, m in zip(natural, min_w)]
        if sum(extra) == 0:
            widths = [m + spare / ncol for m in min_w]
        else:
            widths = [m + spare * e / sum(extra) for m, e in zip(min_w, extra)]
    else:
        widths = [CONTENT_W * m / sum(min_w) for m in min_w]
    data = [[Paragraph(inline(c), S["head"]) for c in header]]
    for r in body:
        cells = []
        for i in range(ncol):
            text = r[i] if i < len(r) else ""
            style = S["cell"]
            if text in STATUS:
                style = ParagraphStyle("st", parent=S["cell"], fontName="Sans-Bold", textColor=STATUS[text])
            cells.append(Paragraph(inline(text), style))
        data.append(cells)
    t = Table(data, colWidths=widths, repeatRows=1)
    t.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), ACCENT),
        ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, colors.HexColor("#faf8ff")]),
        ("GRID", (0, 0), (-1, -1), 0.4, LINE),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("TOPPADDING", (0, 0), (-1, -1), 3.5), ("BOTTOMPADDING", (0, 0), (-1, -1), 3.5),
        ("LEFTPADDING", (0, 0), (-1, -1), 5), ("RIGHTPADDING", (0, 0), (-1, -1), 5),
    ]))
    return t


def parse(md_text):
    story, lines, i = [], md_text.splitlines(), 0
    title_seen = False
    while i < len(lines):
        line = lines[i]
        stripped = line.strip()
        if not stripped:
            i += 1
            continue
        m = re.match(r"<!--\s*diagram:(\w+)\s*-->", stripped)
        if m:
            story += [DIAGRAMS[m.group(1)](), Spacer(1, 8)]
            i += 1
            continue
        if stripped.startswith("```"):
            block, i = [], i + 1
            while i < len(lines) and not lines[i].strip().startswith("```"):
                block.append(lines[i])
                i += 1
            i += 1
            pre = Preformatted("\n".join(block), S["code"])
            t = Table([[pre]], colWidths=[CONTENT_W])
            t.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, -1), CODE_BG), ("BOX", (0, 0), (-1, -1), 0.4, LINE),
                                   ("LEFTPADDING", (0, 0), (-1, -1), 7), ("TOPPADDING", (0, 0), (-1, -1), 5),
                                   ("BOTTOMPADDING", (0, 0), (-1, -1), 5)]))
            story += [t, Spacer(1, 6)]
            continue
        if stripped.startswith("|"):
            rows = []
            while i < len(lines) and lines[i].strip().startswith("|"):
                cells = [c.strip() for c in lines[i].strip().strip("|").split("|")]
                if not all(re.fullmatch(r":?-{2,}:?", c) for c in cells):
                    rows.append(cells)
                i += 1
            if len(rows) > 15 and story and isinstance(story[-1], Paragraph) and story[-1].style.name in ("h2", "h3"):
                # A long table may start under its heading and continue on the next page (its header row repeats),
                # instead of leaving the rest of the page empty; only avoid a heading alone at the bottom.
                head = story.pop()
                free = ParagraphStyle(head.style.name + "-free", parent=head.style, keepWithNext=0)
                story += [CondPageBreak(45 * mm), Paragraph(head.text, free)]
            story += [make_table(rows), Spacer(1, 7)]
            continue
        if stripped.startswith("# "):
            story.append(Paragraph(inline(stripped[2:]), S["title"]))
            title_seen = True
            i += 1
            # the first paragraph after the title is the subtitle
            sub = []
            while i < len(lines) and lines[i].strip() and not lines[i].startswith("#"):
                sub.append(lines[i].strip())
                i += 1
            if sub:
                story.append(Paragraph(inline(" ".join(sub)), S["subtitle"]))
            story.append(Table([[""]], colWidths=[CONTENT_W], rowHeights=[2.2],
                               style=[("BACKGROUND", (0, 0), (-1, -1), ACCENT)]))
            story.append(Spacer(1, 6))
            continue
        if stripped.startswith("## "):
            story.append(Paragraph(inline(stripped[3:]), S["h2"]))
            i += 1
            continue
        if stripped.startswith("### "):
            story.append(Paragraph(inline(stripped[4:]), S["h3"]))
            i += 1
            continue
        bullet = re.match(r"^(\s*)([*-]|\d+\.)\s+(.*)$", line)
        if bullet:
            indent = len(bullet.group(1)) // 2
            marker = bullet.group(2)
            text = bullet.group(3)
            i += 1
            while i < len(lines) and lines[i].startswith("  " * (indent + 1)) and lines[i].strip() \
                    and not re.match(r"^\s*([*-]|\d+\.)\s+", lines[i]):
                text += " " + lines[i].strip()
                i += 1
            style = ParagraphStyle("b%d" % indent, parent=S["bullet"], leftIndent=12 + indent * 12, bulletIndent=2 + indent * 12)
            symbol = marker if marker[0].isdigit() else ("•" if indent == 0 else "–")
            story.append(Paragraph(inline(text), style, bulletText=symbol))
            continue
        para = [stripped]
        i += 1
        while i < len(lines) and lines[i].strip() and not re.match(r"^\s*(#|\||```|[*-]\s|\d+\.\s|<!--)", lines[i]):
            para.append(lines[i].strip())
            i += 1
        text = " ".join(para)
        # a paragraph in bold only ("**Phase 14 - ...**") introduces what follows: never left alone at a page end
        lead = re.fullmatch(r"\*\*[^*]+\*\*", text)
        style = ParagraphStyle("body-lead", parent=S["body"], keepWithNext=1) if lead else S["body"]
        story.append(Paragraph(inline(text), style))
    return story


def build(src, dst):
    with open(src, encoding="utf-8") as f:
        text = f.read()
    title = re.search(r"^# (.+)$", text, re.M).group(1)

    def decorate(canvas, doc):
        canvas.saveState()
        canvas.setFillColor(ACCENT)
        canvas.rect(0, PAGE_H - 6, PAGE_W, 6, stroke=0, fill=1)
        canvas.setFillColor(ACCENT2)
        canvas.rect(PAGE_W * 0.62, PAGE_H - 6, PAGE_W * 0.38, 6, stroke=0, fill=1)
        canvas.setFont("Sans", 7.5)
        canvas.setFillColor(MUTED)
        canvas.drawString(MARGIN, 10 * mm, title)
        canvas.drawRightString(PAGE_W - MARGIN, 10 * mm, "Page %d" % doc.page)
        canvas.restoreState()

    doc = SimpleDocTemplate(dst, pagesize=A4, leftMargin=MARGIN, rightMargin=MARGIN, topMargin=16 * mm,
                            bottomMargin=17 * mm, title=title, author="DataMine project", subject=title)
    doc.build(parse(text), onFirstPage=decorate, onLaterPages=decorate)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    build(sys.argv[1], sys.argv[2])
    print("wrote", sys.argv[2])
