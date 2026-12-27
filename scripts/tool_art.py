"""Draws the tool and place pictures.

Run from the repository root: python scripts/tool_art.py
Writes Android vector drawables to app/src/main/res/drawable and matching SVGs
to artwork/tools, so other versions of the app can use the same pictures.
"""
import math
from pathlib import Path

INK, IRON, STEEL, LIGHT = "#263238", "#455A64", "#90A4AE", "#D5DEE3"
WOOD, DARK_WOOD, YELLOW, ORANGE = "#C08147", "#8A5527", "#FFC02E", "#F07F13"
RED, DARK_RED, BLUE, GREEN, WHITE = "#D9473D", "#A93027", "#2F7DC1", "#2E8B67", "#FFFFFF"
SKY, MINT, SAND, ROSE, FOG = "#D6E8F7", "#D3EEDF", "#FBE9C8", "#F9DAD5", "#E4E9F2"


def num(value):
    return f"{value:.2f}".rstrip("0").rstrip(".")


def shape(d, fill=None, stroke=None, width=0):
    return {"d": d, "fill": fill, "stroke": stroke, "width": width}


def line(d, color, width):
    return shape(d, stroke=color, width=width)


def box(x, y, w, h, r, fill):
    if not r:
        return shape(f"M{num(x)},{num(y)}h{num(w)}v{num(h)}h{num(-w)}z", fill)
    a = f"a{num(r)},{num(r)} 0 0 1 "
    return shape(f"M{num(x + r)},{num(y)}h{num(w - 2 * r)}{a}{num(r)},{num(r)}v{num(h - 2 * r)}{a}{num(-r)},{num(r)}"
                 f"h{num(2 * r - w)}{a}{num(-r)},{num(-r)}v{num(2 * r - h)}{a}{num(r)},{num(-r)}z", fill)


def ring(x, y, r):
    return f"M{num(x - r)},{num(y)}a{num(r)},{num(r)} 0 1 0 {num(2 * r)},0a{num(r)},{num(r)} 0 1 0 {num(-2 * r)},0z"


def dot(x, y, r, fill):
    return shape(ring(x, y, r), fill)


def blade(x, y, r, teeth=18):
    points = []
    for i in range(teeth):
        for radius, turn in ((r, i / teeth), (r - 1.8, (i + 0.35) / teeth)):
            points.append(f"{num(x + radius * math.cos(turn * 2 * math.pi))},{num(y + radius * math.sin(turn * 2 * math.pi))}")
    return [shape("M" + "L".join(points) + "z", LIGHT), dot(x, y, r * 0.55, "#BCC9D0"), dot(x, y, r * 0.22, IRON)]


def saw_teeth(x1, y1, x2, y2, count, depth):
    points = [f"{num(x1)},{num(y1)}"]
    for i in range(count):
        points.append(f"{num(x1 + (x2 - x1) * (i + .5) / count)},{num(y1 + (y2 - y1) * (i + .5) / count + depth)}")
        points.append(f"{num(x1 + (x2 - x1) * (i + 1) / count)},{num(y1 + (y2 - y1) * (i + 1) / count)}")
    return "L".join(points)


# name: (background, rotation, shapes)
ART = {
    "tool_hammer": (SKY, 45, [box(22, 15, 4.6, 29, 2, WOOD), box(22, 31, 4.6, 13, 2, DARK_WOOD),
        shape("M15,8L5,9.5C7,13 11,16 15,16z", IRON), box(14, 8, 17, 8, 1.5, IRON), box(30, 6.5, 5, 11, 1.5, STEEL)]),
    "tool_drill": (SAND, 0, [line("M37,18H44", STEEL, 2.2), box(31, 14.5, 6.5, 7, 1.5, IRON),
        shape("M13,20H23L20.5,35H12z", INK), box(22, 23, 3, 5, 1, RED), box(8, 12, 24, 12, 4.5, YELLOW),
        box(8, 34, 16, 6.5, 2, ORANGE), line("M13,16V20M16.5,16V20M20,16V20", ORANGE, 1.6)]),
    "tool_circular_saw": (ROSE, 0, [*blade(25, 28, 14, 20), shape("M10,28A15,15 0 0 1 40,28z", RED),
        line("M13,20C10,8 26,5 31,13", INK, 4.5), box(28, 18, 12, 7, 3, DARK_RED), box(5, 28, 38, 3.4, 1, IRON)]),
    "tool_hand_saw": (MINT, 0, [shape("M5,29L33,14L37,28L" + saw_teeth(36, 28, 6, 34, 11, 2.2) + "z", LIGHT),
        line("M8,30L31,18", STEEL, 1.2), shape("M31,12L40,10C44,11 45,15 44,19L43,28C42,32 38,32 35,30z", WOOD),
        shape("M36,16L40,15.5L39.3,26L37.4,26z", MINT)]),
    "tool_miter_saw": (SAND, 0, [line("M10,34L14,17", IRON, 4), *blade(26, 21, 12.5, 20),
        shape("M12.5,21A13.5,13.5 0 0 1 39.5,21z", BLUE), line("M35,12L42,7", INK, 4.5),
        box(6, 31, 36, 4.5, 1, STEEL), box(4, 35, 40, 6, 2, INK), box(31, 27, 9, 4, .8, WOOD)]),
    "tool_nail_gun": (MINT, 0, [box(29, 18, 6, 18, 1, IRON), shape("M12,30L30,27V32L13,36z", STEEL),
        box(10, 16, 7.5, 22, 2.5, INK), box(9, 9, 28, 12, 4.5, ORANGE), box(18, 21, 3, 5, 1, RED),
        line("M32,36V42", STEEL, 1.8), line("M14,12.5V17.5M18,12.5V17.5", WHITE, 1.6)]),
    "tool_grinder": (SKY, 0, [line("M8,24C4,24 5,32 3,35", INK, 2.2), dot(34, 28, 10, STEEL), dot(34, 28, 3.2, IRON),
        shape("M23,28A11,11 0 0 1 45,28z", YELLOW), box(7, 18, 24, 11, 5, GREEN), box(27, 15, 13, 10, 3, IRON),
        box(31.5, 5, 5, 11, 2.2, INK), box(12, 21, 9, 3, 1.5, MINT)]),
    "tool_sander": (SAND, 0, [box(4, 18, 13, 9, 3.5, INK), shape("M13,31C12,17 18,11 27,11C35,11 37,18 36,31z", BLUE),
        box(18, 15, 14, 4.5, 2.2, SKY), box(9, 30, 30, 5, 1.8, IRON), box(9, 35, 30, 3.5, 1, WOOD)]),
    "tool_screwdriver": (MINT, 45, [box(22.4, 24, 3.2, 17, .5, STEEL), shape("M21.6,40H26.4L25,46H23z", IRON),
        box(18.5, 3, 11, 20, 4.5, RED), line("M22,7V18M26,7V18", DARK_RED, 1.6), box(20.5, 22, 7, 3.5, 1, INK)]),
    "tool_wrench": (ROSE, 45, [box(20.5, 12, 7, 26, 2, STEEL), dot(24, 10, 8.5, STEEL), box(20.5, 0, 7, 11, 1, ROSE),
        dot(24, 38, 6.8, STEEL), dot(24, 38, 3.2, ROSE), box(22.8, 19, 2.4, 13, 1.2, IRON)]),
    "tool_pliers": (SKY, 0, [line("M22,23C13,28 13,35 15,42", RED, 5.5), line("M26,23C35,28 35,35 33,42", RED, 5.5),
        shape("M17,23L20,7L23.4,5V24z", IRON), shape("M31,23L28,7L24.6,5V24z", IRON), dot(24, 22.5, 5, STEEL), dot(24, 22.5, 1.8, INK)]),
    "tool_tape_measure": (SKY, 0, [box(31, 32, 14, 4.6, 0, "#FFE08A"), line("M35,32V34.4M38,32V34.4M41,32V34.4", INK, 1.1),
        box(43, 31, 2.4, 8.5, .6, IRON), box(7, 9, 28, 28, 7.5, YELLOW), dot(21, 23, 9.5, INK), dot(21, 23, 4.2, YELLOW)]),
    "tool_level": (ROSE, 0, [box(3.5, 17, 41, 14, 2.5, YELLOW), box(17, 20, 14, 8, 3.5, "#A8E05F"), dot(24.5, 23.6, 2.3, WHITE),
        line("M21,20V28M28,20V28", INK, 1.2), dot(10, 24, 3.6, "#A8E05F"), line("M8.6,20.6V27.4M11.4,20.6V27.4", INK, 1),
        dot(38, 24, 3.6, "#A8E05F"), line("M34.6,22.6H41.4M34.6,25.4H41.4", INK, 1)]),
    "tool_utility_knife": (MINT, -40, [shape("M31,19.5H44L36,28.5H31z", LIGHT), line("M36.5,20L32.8,28", STEEL, 1),
        box(4, 18, 28, 12, 5, ORANGE), box(13, 20.5, 11, 4, 1.8, INK), line("M8,26.5H18", "#FFD0A0", 1.6)]),
    "tool_ladder": (SKY, 0, [line("M29,8L41,42", STEEL, 3), line("M32,18H16M34,29H14", STEEL, 1.6),
        line("M17,8L10,42M26,8L33,42", ORANGE, 3.6), line("M16,15H27.5M14.6,22H29M13.2,29H30.4M11.8,36H31.8", YELLOW, 3),
        box(14, 5, 17, 4.5, 1.5, INK)]),
    "tool_shovel": (SAND, 45, [box(22.2, 6, 3.6, 24, 1, WOOD), box(17, 2, 14, 4.6, 2.2, INK),
        shape("M16,27H32V36C32,41 27,44 24,46C21,44 16,41 16,36z", IRON), line("M24,27V39", STEEL, 1.8)]),
    "tool_wheelbarrow": (SKY, 0, [shape("M15,16C20,7 33,7 38,16z", DARK_WOOD), line("M4,19L19,31H36", IRON, 2.6),
        line("M19,31L16,41H22", IRON, 2.6), shape("M11,15H43L36,30H19z", GREEN), line("M3.6,18.7L9,23", RED, 4.4),
        dot(37, 36, 6.5, INK), dot(37, 36, 2.5, STEEL)]),
    "tool_paint_roller": (SAND, 0, [line("M34,13.5H41V25H24V31", IRON, 2.6), box(6, 7, 29, 13, 3.5, BLUE),
        box(9, 9.5, 22, 2.6, 1.3, "#8EC1EA"), box(20.8, 29, 6.4, 15, 3, RED), shape("M10,20H16V25A3,3 0 0 1 10,25z", BLUE)]),
    "tool_bucket": (MINT, 0, [line("M12,18C12,2 36,2 36,18", STEEL, 2.4), shape("M11,19H37L33.5,43H14.5z", ORANGE),
        box(9, 16, 30, 5.5, 2, "#FFA64D"), shape("M12.6,29H35.4L34.4,36H13.6z", WHITE)]),
    "tool_generator": (SAND, 0, [box(5, 8, 38, 30, 5, INK), box(8, 11, 32, 24, 3, SAND), box(12, 11, 24, 8, 2.5, RED),
        box(20, 8.5, 8, 3, 1, STEEL), box(10, 20, 28, 15, 2, IRON), dot(17, 27.5, 4, YELLOW), dot(27, 27.5, 4, YELLOW),
        line("M15.8,26.4V28.6M18.2,26.4V28.6M25.8,26.4V28.6M28.2,26.4V28.6", INK, 1), dot(34.5, 27.5, 1.6, RED),
        dot(13, 39, 4, INK), dot(35, 39, 4, INK), dot(13, 39, 1.4, STEEL), dot(35, 39, 1.4, STEEL)]),
    "tool_compressor": (SKY, 0, [line("M38,27L44,19", INK, 3), box(12, 10, 15, 14, 2.5, IRON),
        line("M15,14H24M15,17.5H24", STEEL, 1.6), line("M32,20V25", STEEL, 2.2), dot(32, 16, 5, INK), dot(32, 16, 3.6, WHITE),
        line("M32,16L34,14.4", RED, 1.1), box(4, 23, 36, 14, 7, RED), line("M10,27.5H26", "#F2A099", 1.8),
        box(31, 36, 3.6, 6, 1, INK), dot(12, 38, 5, INK), dot(12, 38, 1.8, STEEL)]),
    "tool_vacuum": (MINT, 0, [line("M32,28C46,30 46,6 36,7", INK, 3.2), box(29, 4.8, 8, 4.6, 1.5, STEEL),
        box(9, 21, 25, 17, 3, IRON), shape("M9,22C9,9 34,9 34,22z", RED), box(17, 10.5, 9, 3, 1.5, INK),
        box(9, 21, 25, 3, 1, INK), box(14, 28, 11, 6, 1.5, YELLOW), dot(14, 40, 3.2, INK), dot(29, 40, 3.2, INK)]),
    "tool_extension_cord": (ROSE, 0, [line("M30,33L37,39", ORANGE, 3.4), line(ring(22, 21, 14), ORANGE, 4),
        line(ring(22, 21, 9), "#C9620A", 4), line("M16.4,25.2L9.6,30.6", INK, 3), line("M40,37L43.5,33.5M42.5,39.5L46,36", STEEL, 1.8),
        shape("M34,38L39,33.5L45,39.5L40,44z", INK)]),
    "tool_work_light": (FOG, 0, [line("M24,26V33M24,32L14,43M24,32L34,43M24,32V43", INK, 3), box(8, 7, 32, 20, 4, YELLOW),
        box(11.5, 10.5, 25, 13, 2, "#FFF8D8"), line("M19.8,10.5V23.5M28.2,10.5V23.5", "#FFDD80", 1.4), box(19, 4, 10, 4, 1.8, INK)]),
    "tool_toolbox": (FOG, 0, [line("M16,17V10H32V17", INK, 3.4), box(5, 21, 38, 19, 3, RED), box(5, 16, 38, 8.5, 3, DARK_RED),
        box(11, 21.5, 6, 6.5, 1.2, YELLOW), box(31, 21.5, 6, 6.5, 1.2, YELLOW)]),
    "place_house": (SKY, 0, [box(32, 10, 5, 10, .5, DARK_RED), box(10, 22, 28, 20, 0, "#FFF6E3"), shape("M4,25L24,7L44,25L41,27.5L24,12.5L7,27.5z", RED),
        shape("M10,25L24,12.5L38,25z", "#FFF6E3"), box(21, 30, 7, 12, .8, DARK_WOOD), dot(26.3, 36.4, .8, YELLOW),
        box(12.8, 28, 5.6, 6, .6, BLUE), box(30, 28, 5.6, 6, .6, BLUE)]),
    "place_storage": (SAND, 0, [box(6, 12, 36, 30, 1, STEEL), box(3.5, 8, 41, 7, 1.5, IRON), box(11, 19, 26, 23, 0, ORANGE),
        line("M11,23.6H37M11,28.2H37M11,32.8H37M11,37.4H37", "#C9620A", 1.3), box(21, 38.6, 6, 2, .8, INK)]),
    "place_vehicle": (MINT, 0, [shape("M3,23H23V13H33L38.5,22L45,24.5V35H3z", BLUE), shape("M26,16H31.4L35,22H26z", "#D9F0FF"),
        line("M5,26.5H21", "#8EC1EA", 1.6), box(42.4, 26, 2.6, 3.6, .6, YELLOW), box(2, 32.5, 44, 3, 1.2, INK),
        dot(12.5, 35.5, 5.6, INK), dot(12.5, 35.5, 2.3, LIGHT), dot(35, 35.5, 5.6, INK), dot(35, 35.5, 2.3, LIGHT)]),
    "place_jobsite": (ROSE, 0, [line("M10,40V23M38,40V23M19.3,40V15M28.7,40V15", WOOD, 3.4), line("M7,24L24,9L41,24", DARK_WOOD, 4),
        line("M10,24H38", DARK_WOOD, 3), line("M10,38L19,26", WOOD, 2.2), box(5, 39, 38, 4, 1, IRON)]),
    "place_other": (FOG, 0, [box(7, 18, 34, 24, 1.5, "#D3A06B"), shape("M7,19L12,10H36L41,19z", "#B98350"),
        shape("M21,10H27L28,19V28L24,25.5L20,28V19z", "#F3DDB9"), box(29, 34, 8, 4, .8, "#F3DDB9")]),
}


def svg(name, background, turn, shapes):
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">', f'<path d="{box(0, 0, 48, 48, 11, "")["d"]}" fill="{background}"/>',
           '<g transform="translate(4.8 4.8) scale(.8)">', f'<g transform="rotate({turn} 24 24)">']
    for s in shapes:
        paint = f'fill="{s["fill"]}"' if s["fill"] else \
            f'fill="none" stroke="{s["stroke"]}" stroke-width="{s["width"]}" stroke-linecap="round" stroke-linejoin="round"'
        out.append(f'<path d="{s["d"]}" {paint}/>')
    return "\n".join(out + ["</g>", "</g>", "</svg>", ""])


def drawable(name, background, turn, shapes):
    out = ['<!-- Generated by scripts/tool_art.py. Edit the picture there. -->',
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    android:width="48dp" android:height="48dp" android:viewportWidth="48" android:viewportHeight="48">',
           f'    <path android:fillColor="{background}" android:pathData="{box(0, 0, 48, 48, 11, "")["d"]}" />',
           f'    <group android:pivotX="24" android:pivotY="24" android:scaleX="0.8" android:scaleY="0.8" android:rotation="{turn}">']
    for s in shapes:
        paint = f'android:fillColor="{s["fill"]}"' if s["fill"] else \
            f'android:strokeColor="{s["stroke"]}" android:strokeWidth="{s["width"]}" android:strokeLineCap="round" android:strokeLineJoin="round"'
        out.append(f'        <path {paint} android:pathData="{s["d"]}" />')
    return "\n".join(out + ["    </group>", "</vector>", ""])


if __name__ == "__main__":
    root = Path(__file__).resolve().parent.parent
    (root / "artwork/tools").mkdir(parents=True, exist_ok=True)
    for name, art in ART.items():
        (root / f"artwork/tools/{name}.svg").write_text(svg(name, *art), encoding="utf-8", newline="\n")
        (root / f"app/src/main/res/drawable/{name}.xml").write_text(drawable(name, *art), encoding="utf-8", newline="\n")
    print(f"Wrote {len(ART)} pictures")
