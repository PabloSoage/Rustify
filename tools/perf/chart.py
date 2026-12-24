"""Draws the README's timings, performance-light.svg and performance-dark.svg, from results.json.

    python tools/perf/chart.py
"""
import json
from pathlib import Path
from xml.sax.saxutils import escape

HERE = Path(__file__).parent
DATA = json.loads((HERE / "results.json").read_text(encoding="utf-8"))
THEMES = {
    "light": dict(surface="#ffffff", ink="#191919", soft="#666666", grid="#e6e6e6", before="#b5b5b5", after="#257de0"),
    "dark": dict(surface="#191919", ink="#efefef", soft="#9c9c9c", grid="#333333", before="#6b6b6b", after="#338ced"),
}
WIDTH, LEFT, RIGHT, BAR, ROW = 860, 330, 70, 12, 44


def number(v):
    return f"{v:,.0f}" if v >= 100 else f"{v:g}"


def bar(x, y, w, fill):
    w = max(w, 2)
    r = min(4, w / 2)
    return (f'<path fill="{fill}" d="M{x},{y}h{w - r:.1f}a{r},{r} 0 0 1 {r},{r}v{BAR - 2 * r}'
            f'a{r},{r} 0 0 1 -{r},{r}h-{w - r:.1f}z"/>')


def draw(t):
    out, y = [], 34
    text = lambda x, y, s, fill, size=13, extra="": out.append(
        f'<text x="{x:.1f}" y="{y:.1f}" fill="{fill}" font-size="{size}" {extra}>{escape(s)}</text>')
    text(24, y, "How long each part takes, and the memory it needs", t["ink"], 18, 'font-weight="600"')
    y += 26
    for x, key, name in ((24, "before", DATA["before"]), (150, "after", DATA["after"])):
        out.append(f'<rect x="{x}" y="{y - 10}" width="12" height="12" rx="3" fill="{t[key]}"/>')
        text(x + 18, y, name, t["soft"])
    text(276, y, "Shorter is better", t["soft"])
    for panel in DATA["panels"]:
        y += 40
        text(24, y, panel["title"], t["ink"], 14, 'font-weight="600"')
        text(24, y + 18, panel["where"], t["soft"], 12)
        y += 32
        scale = (WIDTH - LEFT - RIGHT) / panel["max"]
        bottom = y + ROW * len(panel["rows"])
        for tick in panel["ticks"]:
            x = LEFT + tick * scale
            out.append(f'<line x1="{x:.1f}" x2="{x:.1f}" y1="{y}" y2="{bottom}" stroke="{t["grid"]}"/>')
            label = number(tick) + (f" {panel['unit']}" if tick == panel["ticks"][-1] else "")
            text(x, bottom + 16, label, t["soft"], 11, 'text-anchor="middle"')
        for name, before, after in panel["rows"]:
            top = y + (ROW - 2 * BAR - 2) / 2
            text(LEFT - 12, y + ROW / 2 + 4, name, t["ink"], 13, 'text-anchor="end"')
            # No "before" where nothing changed: two timings of the same code only differ by noise.
            values = [(v, key) for v, key in ((before, "before"), (after, "after")) if v is not None]
            top += (2 - len(values)) * (BAR + 2) / 2
            for i, (v, key) in enumerate(values):
                by = top + i * (BAR + 2)
                out.append(bar(LEFT, by, v * scale, t[key]))
                text(LEFT + max(v * scale, 2) + 6, by + BAR - 2, number(v), t["ink"] if key == "after" else t["soft"], 11)
            y += ROW
        y = bottom + 16
    height = y + 24
    label = escape(f"Bar charts of how long each part of Rustify takes in {DATA['before']} and {DATA['after']}", {'"': "&quot;"})
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {WIDTH} {height:.0f}" width="{WIDTH}" role="img" aria-label="{label}" '
            f'font-family="system-ui, -apple-system, Segoe UI, Roboto, sans-serif">'
            f'<rect width="100%" height="100%" rx="8" fill="{t["surface"]}"/>' + "".join(out) + "</svg>\n")


for name, theme in THEMES.items():
    (HERE / f"performance-{name}.svg").write_text(draw(theme), encoding="utf-8", newline="\n")
