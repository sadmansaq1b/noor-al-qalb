"""The time, next prayer, weather and a dhikr counter on the desktop: letters straight on
the wallpaper, behind all windows, each piece set on one shared grid.

It is a process of its own (engine.py -widget), started by the engine and the Noor window while it is
on, so the engine stays small for those who don't use it. Changes in config.json show within a second.
"""
from __future__ import annotations

import datetime as dt
import math
import os
import subprocess
import threading
import time

from PIL import Image, ImageChops, ImageDraw, ImageFilter

import desktop
import engine
import wallpaper_core as core

COLOURS = {"cream": (248, 243, 232), "white": (255, 255, 255), "gold": (232, 201, 134), "sage": (200, 218, 190),
           "sky": (190, 214, 236), "rose": (242, 205, 202), "night": (24, 30, 46)}
FONTS = {  # large figures, headings, small lines
    "elegant": ("DMSerifDisplay-Regular.ttf", "Inter-SemiBold.ttf", "Inter-Regular.ttf"),
    "classic": ("Marcellus-Regular.ttf", "Marcellus-Regular.ttf", "Marcellus-Regular.ttf"),
    "modern": ("Inter-Regular.ttf", "Inter-SemiBold.ttf", "Inter-Regular.ttf"),
    "airy": ("Poppins-ExtraLight.ttf", "Poppins-Light.ttf", "Poppins-Light.ttf"),
    "soft": ("CormorantGaramond-Medium.ttf", "CormorantGaramond-Medium.ttf", "Inter-Regular.ttf"),
}
PIECES = ("clock", "hijri", "prayer", "fasting", "ramadan", "weather", "dhikr", "note")
SLOTS = tuple(row + column for row in "tmb" for column in "lcr")  # top, middle, bottom; left, centre, right
HOME_SLOTS = {"clock": "tl", "hijri": "tr", "prayer": "ml", "fasting": "ml", "ramadan": "tc", "weather": "bl",
              "dhikr": "br", "note": "bc"}
MARGIN, GAP = 64, 30  # on a screen 1080 pixels high: around the edges, and between two in one place
# What each piece may have of its own; the rest it shares with the others
STYLE = ("font", "colour", "scale", "strength", "align", "words")
LEAST, MOST = 50, 180  # per cent
LOCK_PATH = engine.DATA_DIR / "widget.lock"
STOP_NAME = engine.DATA_DIR / "widget"  # its own "please stop" signal, apart from the engine's


def shows_weather(look) -> bool:
    return bool(look["weather"] and look["city"])


def shows_prayer(look) -> bool:
    return bool(look["prayer"] and look["city"])


def shows_fasting(look) -> bool:
    return bool(look["fasting"] != "off" and look["city"])


def pieces(look) -> list[str]:
    """The ones that are on."""
    on = {"clock": look["time"] or look["date"], "hijri": look["hijri"], "prayer": shows_prayer(look),
          "fasting": shows_fasting(look), "ramadan": look["ramadan"], "weather": shows_weather(look),
          "dhikr": look["dhikr"], "note": look["note_on"] and look["note"].strip()}
    return [p for p in PIECES if on[p]]


def style(look, piece) -> dict:
    """The settings as they are for this piece: its own ones over those of all."""
    own = (look["own"] or {}).get(piece)
    return {**look, **own} if isinstance(own, dict) else look


def with_own(look, piece, **new) -> dict:
    """own for config.json after these changed for this piece. None takes one away."""
    own = {p: dict(o) for p, o in (look["own"] or {}).items() if isinstance(o, dict)}
    own[piece] = {k: v for k, v in {**own.get(piece, {}), **new}.items() if v is not None}
    return {p: o for p, o in own.items() if o}


def free_at(look, piece):
    """Where it stands if it was put outside the nine places: x and y as parts of the screen, and the side x is of."""
    at = style(look, piece).get("at")
    try:
        x, y, side = at
        return min(1.0, max(0.0, float(x))), min(1.0, max(0.0, float(y))), side if side in "lcr" else "c"
    except (TypeError, ValueError):
        return None


# ── ready-made ones, and those that were kept ──
OFF = {"time": False, "date": False, "hijri": False, "prayer": False, "fasting": "off", "ramadan": False, "weather": False,
       "dhikr": False, "note_on": False, "face": "figures", "prayers": "next", "slots": None, "own": None,
       "colour": "auto", "scale": 100, "strength": 100, "align": None}
READY = {
    "Quiet": {"time": True, "date": True, "font": "elegant", "slots": {"clock": "bl"}},
    "Worship": {"hijri": True, "prayer": True, "prayers": "all", "dhikr": True, "font": "modern",
                "slots": {"hijri": "tl", "prayer": "ml", "dhikr": "bl"}},
    "Ramadan": {"time": True, "hijri": True, "fasting": "always", "ramadan": True, "font": "classic",
                "slots": {"clock": "tl", "hijri": "ml", "fasting": "ml", "ramadan": "bl"}},
    "Focus": {"time": True, "face": "stacked", "note_on": True, "font": "airy", "slots": {"clock": "ml", "note": "bl"}},
    "Dial": {"time": True, "date": True, "hijri": True, "face": "dial", "font": "soft", "slots": {"clock": "ml", "hijri": "bl"}},
    "Clear": {"font": "elegant"},
}
KEPT = (*OFF, "font", "hours", "words", "count", "note")  # what a layout of your own remembers


def clock24(look) -> bool:
    """As the computer's clock, unless 12 or 24 hours was chosen."""
    return desktop.clock24() if look["hours"] not in ("12", "24") else look["hours"] == "24"


def clock(t: dt.datetime, h24: bool) -> str:
    t = t.astimezone()
    return f"{t:%H:%M}" if h24 else f"{t:%I:%M %p}".lstrip("0")


# ── dhikr: "Subhanallah thirty-three times, Al-hamdulillah thirty-three times, and Allahu Akbar thirty-four times"
# after every prescribed prayer (Sahih Muslim 596, HadeethEnc.com 6259) ──
DHIKR = (("Subhanallah", 33), ("Al-hamdulillah", 33), ("Allahu Akbar", 34))
DHIKR_WORDS = {"bn": ("সুবহানাল্লাহ", "আলহামদুলিল্লাহ", "আল্লাহু আকবার"), "ar": ("سُبْحَانَ اللّٰهِ", "الْحَمْدُ لِلّٰهِ", "اللّٰهُ أَكْبَرُ")}
DHIKR_PATH = engine.DATA_DIR / "dhikr.json"


def dhikr_state(today: dt.date | None = None) -> dict:
    """Which of the three it is at, how many so far, and how many times all three were finished today."""
    today = (today or dt.date.today()).isoformat()
    st = engine._read_json(DHIKR_PATH, {})
    if not isinstance(st, dict) or st.get("day") != today or st.get("step") not in (0, 1, 2):
        return {"day": today, "step": 0, "count": 0, "rounds": 0, "free": 0}
    return {"free": 0, **st}


def count_dhikr(st: dict, free=False) -> dict:
    """One more. After the last of one, the next one begins. free counts on without an end."""
    if free:
        st = {**st, "free": st["free"] + 1}
        engine._write_json(DHIKR_PATH, st)
        return st
    st = {**st, "count": st["count"] + 1}
    if st["count"] >= DHIKR[st["step"]][1]:
        st = {**st, "count": 0, "step": (st["step"] + 1) % 3, "rounds": st["rounds"] + (st["step"] == 2)}
    engine._write_json(DHIKR_PATH, st)
    return st


def fasting_line(look, now: dt.datetime, hijri_offset: int) -> tuple[str, str] | None:
    """When sehri ends and when iftar is, on this computer's clock. In Ramadan only, unless it is on for every day."""
    import prayer
    found = prayer.fasting(now.astimezone(), look["city"]["lat"], look["city"]["lon"], look["method"],
                           hijri_offset if look["fasting"] == "ramadan" else None)
    return found and tuple(clock(t, clock24(look)) for t in found)


# ── words in Bangla and Arabic ──
HIJRI = {"bn": ("মুহাররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি", "জমাদিউল আউয়াল", "জমাদিউস সানি", "রজব", "শাবান", "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ"),
         "ar": ("محرم", "صفر", "ربيع الأول", "ربيع الآخر", "جمادى الأولى", "جمادى الآخرة", "رجب", "شعبان", "رمضان", "شوال", "ذو القعدة", "ذو الحجة")}
DAYS = ("সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার", "রবিবার")
MONTHS = ("জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর")
PRAYERS = {"Fajr": "ফজর", "Dhuhr": "যোহর", "Asr": "আসর", "Maghrib": "মাগরিব", "Isha": "এশা"}
SKY = {"Clear": "পরিষ্কার আকাশ", "Mostly clear": "প্রায় পরিষ্কার", "Partly cloudy": "আংশিক মেঘলা", "Cloudy": "মেঘলা", "Fog": "কুয়াশা",
       "Drizzle": "গুঁড়ি গুঁড়ি বৃষ্টি", "Rain": "বৃষ্টি", "Snow": "তুষার", "Showers": "বৃষ্টির ঝাপটা", "Thunderstorm": "বজ্রসহ বৃষ্টি", "Weather": "আবহাওয়া"}
DIGITS = {"bn": str.maketrans("0123456789", "০১২৩৪৫৬৭৮৯"), "ar": str.maketrans("0123456789", "٠١٢٣٤٥٦٧٨٩")}


def lines_of(piece: str, look, now: dt.datetime, hijri_offset: int, weather: dict | None, waiting=True, dhikr=None) -> list[tuple]:
    """What a piece says: (text, one of KINDS). A tab stands between the two columns of a row."""
    import prayer
    look = style(look, piece)
    h24, words = clock24(look), look["words"]
    bn = words == "bn"

    def num(text):
        return str(text).translate(DIGITS["bn"]) if bn else str(text)

    def at(t):
        t = clock(t, h24)
        return num(t[:-3] if bn and not h24 else t)  # with the name of a prayer it is clear which half of the day it is
    if piece == "clock":
        hour = f"{now:%H}" if h24 else f"{now:%I}".lstrip("0")
        face = {"dial": [(f"{now:%H:%M}", "dial")], "stacked": [(num(hour.zfill(2)), "huge"), (num(f"{now:%M}"), "huge")]
                }.get(look["face"], [(num(f"{hour}:{now:%M}"), "huge")])
        out = face if look["time"] else []
        day = f"{DAYS[now.weekday()]}, {num(now.day)} {MONTHS[now.month - 1]}" if bn else f"{now:%A}, {now.day} {now:%B}"
        return out + ([(day, "line" if out else "head")] if look["date"] else [])
    if piece == "hijri":
        y, m, day = core.to_hijri(now.date(), hijri_offset)
        text = f"{day} {HIJRI[words][m - 1] if words in HIJRI else core.HIJRI_MONTHS[m - 1]} {y}"
        if words == "ar":  # set from right to left, but numbers run the other way
            text = f"{str(day)[::-1]} {HIJRI['ar'][m - 1]} {str(y)[::-1]}"
        return [(text.translate(DIGITS[words]) if words in DIGITS else text, "head")]
    if piece == "prayer":
        here = now.astimezone()
        city = look["city"]
        found = prayer.next_prayer(here, city["lat"], city["lon"], look["method"], look["hanafi"])
        if not found:
            return []
        names = PRAYERS if bn else {n: n for n in prayer.NAMES}
        if look["prayers"] == "all":  # the five of the day that the next one belongs to
            for n in (-1, 0, 1):
                day = prayer.times(found[1].astimezone(prayer.UTC).date() + dt.timedelta(days=n), city["lat"], city["lon"], look["method"], look["hanafi"])
                if day and day.get(found[0]) == found[1]:
                    return [(f"{names[p]}\t{at(day[p])}", "row_on" if p == found[0] else "row") for p in prayer.NAMES]
        left = int((found[1] - here).total_seconds() + 59) // 60
        if bn:
            wait = "আর " + (f"{num(left // 60)} ঘণ্টা {num(left % 60)} মিনিট" if left >= 60 else f"{num(left)} মিনিট")
        else:
            wait = "in " + (f"{left // 60} h {left % 60} min" if left >= 60 else f"{left} min")
        return [(f"{names[found[0]]} {at(found[1])}", "head"), (wait, "small")]
    if piece == "fasting":
        ends = fasting_line(look, now, hijri_offset)
        if ends and bn:
            ends = [num(t.removesuffix(" AM").removesuffix(" PM")) for t in ends]
            return [(f"ইফতার {ends[1]}", "head"), (f"সেহরি শেষ {ends[0]}", "small")]
        return [(f"Iftar {ends[1]}", "head"), (f"Sehri ends {ends[0]}", "small")] if ends else []
    if piece == "ramadan":
        number, word, rest = prayer.ramadan(now.date(), hijri_offset).partition(" to ")
        if bn:
            digits = num("".join(c for c in number if c.isdigit()))
            return ([(f"{digits} দিন", "head"), ("রমজানের বাকি", "small")] if rest else
                    [(f"রমজান, দিন {digits}" if digits else "কাল থেকে রমজান", "head")])
        return [(number, "head")] + ([(word.strip() + " " + rest, "small")] if rest else [])
    if piece == "weather":
        from weather import sky
        if not weather:
            if bn:
                return [("আবহাওয়া আনা হচ্ছে…" if waiting else "আবহাওয়া পাওয়া যায়নি", "small")]
            return [("Getting the weather…" if waiting else "No recent weather", "small")]
        c, seen = weather["celsius"], sky(weather["code"], weather["day"])[0]
        return [(num(round(c * 9 / 5 + 32 if look["fahrenheit"] else c)) + "°", "large"), (SKY[seen] if bn else seen, "line"),
                (look["city"]["name"], "small")]
    if piece == "dhikr":
        st = dhikr or dhikr_state(now.date())
        if look["count"] == "free":
            return [(num(st["free"]), "large"), ("আজকের যিকির" if bn else "counted today", "small")]
        name, most = DHIKR[st["step"]]
        done = f"আজ {num(st['rounds'])} বার শেষ" if bn else f"{st['rounds']} done today"
        return [(num(f"{st['count']} / {most}") if bn else f"{st['count']} of {most}", "head"),
                (DHIKR_WORDS[words][st["step"]] if words in DHIKR_WORDS else name, "line")] + ([(done, "small")] if st["rounds"] else [])
    return [(look["note"].strip(), "line")]


# which of the three fonts, how large, and how much space above it
KINDS = {"huge": (0, 92, 26), "large": (0, 66, 20), "head": (1, 25, 13), "line": (2, 20, 12), "small": (2, 15.5, 10),
         "row": (2, 19, 15), "row_on": (1, 19, 15), "dial": (0, 168, 0)}
FAINT = {"small": 215, "row": 200}  # the opacity of the quieter lines, of 255


def _dial(text: str, size: float) -> Image.Image:
    """A clock face in thin lines."""
    hour, minute = (int(n) for n in text.split(":"))
    n = 4
    side = round(size)
    im = Image.new("L", (side * n,) * 2)
    d, c = ImageDraw.Draw(im), side * n / 2
    thin = max(n, round(size * n * .008))

    def hand(turn, a, b, width):
        x, y = math.sin(turn * math.tau), -math.cos(turn * math.tau)
        d.line([c + x * c * a, c + y * c * a, c + x * c * b, c + y * c * b], fill=255, width=width)
        for e in (a, b):
            d.ellipse([c + x * c * e - width / 2, c + y * c * e - width / 2, c + x * c * e + width / 2, c + y * c * e + width / 2], fill=255)
    d.ellipse([0, 0, side * n - 1, side * n - 1], outline=150, width=thin)
    for i in range(12):
        hand(i / 12, .84 if i % 3 else .78, .9, thin if i % 3 else thin * 2)
    hand((hour % 12 + minute / 60) / 12, 0, .46, thin * 4)
    hand(minute / 60, 0, .72, thin * 2 + thin // 2)
    d.ellipse([c - thin * 4, c - thin * 4, c + thin * 4, c + thin * 4], fill=255)
    return im.resize((side, side), Image.LANCZOS)


def _script(text: str) -> str:
    """"bangla", "arabic" or "" for Latin."""
    return "bangla" if any("\u0980" <= ch <= "\u09ff" for ch in text) else "arabic" if any("\u0600" <= ch <= "\u06ff" for ch in text) else ""


_heights: dict = {}


def _letters(text: str, which: int, size: float, files) -> tuple[Image.Image, int, int]:
    """One line as a mask cut to its width, and where its capitals or figures begin and end in it."""
    script = _script(text) or ("lined" if files[which].startswith("Cormorant") else "")
    if not script:
        f = core.font(files[which], max(6, round(size)))
        big = Image.new("L", (round(f.getlength(text) + size * 2), round(size * 3)))
        ImageDraw.Draw(big).text((size, size * 2), text, font=f, fill=255, anchor="ls")
        # The height is that of the capitals and figures, the same for every text in this size
        top, base = round(size * 2 + f.getbbox("H0", anchor="ls")[1]), round(size * 2)
        low = f.getbbox("3579", anchor="ls")[3]
        if which == 0 and low > size * .08:  # figures that hang below the line, as in Marcellus
            base += low
    else:
        name, more, sample = {"bangla": ("TiroBangla-Regular.ttf", 1.1, "০ক"), "arabic": ("Amiri-Regular.ttf", 1.25, "ال"),
                              "lined": (files[which], 1.15, "H0")}[script]
        if which == 0:
            more *= .86 if script == "bangla" else 1
        f = core.arfont(name, max(6, round(size * more)))
        if script == "lined":
            f.features = {"lnum": True}  # figures as tall as the capitals; the font's own ones go up and down

        def ink(words):
            layer = Image.new("RGBA", (round(f.width(words) + size * 2), round(size * 4)), (255, 255, 255, 0))
            f.draw(layer, size, size * .8, words, (255, 255, 255, 255))
            return layer.getchannel("A")
        key = (name, max(6, round(size * more)), round(size))
        if key not in _heights:
            box = ink(sample).getbbox()
            _heights[key] = box[1], box[3]
        big, (top, base) = ink(text), _heights[key]
    box = big.getbbox() or (0, 0, 1, 1)
    return big.crop((box[0], 0, box[2], big.height)), top, base


def draw(lines: list[tuple], look, k: float, side="l", colour=None, haze=.6) -> tuple[Image.Image, tuple]:
    """The lines as an RGBA picture, and where the letters themselves are in it: (left, top, right, bottom).
    side is "l", "c" or "r". Every line is set by its visible edge, not by the empty space fonts keep
    around letters, so that pieces above each other line up exactly. k is 1 on a screen 1080 pixels high.
    haze is how much help the letters need from what is behind them, from 0 to 1."""
    k *= percent(look["scale"], LEAST, MOST)
    strong = colour or COLOURS.get(look["colour"]) or COLOURS["cream"]
    files = FONTS.get(look["font"], FONTS["elegant"])
    done = []  # (mask of the letters, or two for a row, where they begin and end, space above, alpha)
    for i, (text, kind) in enumerate(lines):
        which, size, space = KINDS[kind]
        if kind == "dial":
            parts = [(face := _dial(text, size * k), 0, face.height)]
        else:
            parts = [_letters(t, which, size * k, files) for t in text.split("\t")]
        after = lines[i - 1][1] == "dial" if i else False
        done.append((parts, (space + 8 * after) * k if i else 0, FAINT.get(kind, 255)))
    pad = round(22 * k)
    rows = [p for p, *_ in done if len(p) > 1]
    if rows:  # names on the left, times ending in one line on the right
        first, last = (max(p[n][0].width for p in rows) for n in (0, 1))
        across = first + last + round(34 * k)
    wide = max([p[0][0].width for p, *_ in done if len(p) == 1] + ([across] if rows else []))
    tall = sum(max(base - top for _, top, base in p) + space for p, space, _ in done)
    out = Image.new("RGBA", (wide + pad * 2, round(tall) + pad * 2), (*strong, 0))
    letters, y = Image.new("L", out.size), float(pad)
    for parts, space, alpha in done:
        y += space
        height = max(base - top for _, top, base in parts)
        for n, (mask, top, base) in enumerate(parts):
            if len(parts) > 1:
                x = pad + (wide - across) * {"l": 0, "c": .5, "r": 1}[side] + (across - mask.width if n else 0)
            else:
                x = pad + {"l": 0, "c": (wide - mask.width) / 2, "r": wide - mask.width}[side]
            part = Image.new("L", out.size)
            part.paste(mask, (round(x), round(y + height) - base))
            letters = ImageChops.lighter(letters, part.point(lambda v, a=alpha: v * a // 255))
        y += height
    strength = percent(look["strength"], 30, 100)
    if strength < 1:
        letters = letters.point(lambda v: round(v * strength))
    # Dark letters stand on the photo as it is. Light ones get a faint, wide haze where their colour isn't enough
    if sum(strong) < 300:
        haze = 0
    shade = letters.filter(ImageFilter.GaussianBlur(9 * k)).point(lambda v: 1 + min(round(42 * haze), round(v * .5 * haze)))
    out = Image.new("RGBA", out.size, (*((8, 12, 22) if haze else (128, 128, 128)), 0))
    out.putalpha(shade)  # never quite 0, so that the whole piece can be taken with the mouse
    over = Image.new("RGBA", out.size, (*strong, 0))
    over.putalpha(letters)
    out.alpha_composite(over)
    return out, (pad, pad, pad + wide, pad + round(tall))


def percent(value, least, most) -> float:
    try:
        return min(most, max(least, float(value))) / 100
    except (TypeError, ValueError):
        return 1.0


def slot_of(look, piece) -> str:
    slot = (look["slots"] or {}).get(piece)
    return slot if slot in SLOTS else HOME_SLOTS[piece]


def order(look) -> list[str]:
    """The pieces that are on, in the order in which those in one place are stacked."""
    kept = [p for p in look["slots"] or {} if p in PIECES]
    return [p for p in kept + [p for p in PIECES if p not in kept] if p in pieces(look)]


def room(text_box, area) -> tuple[float, float]:
    """The part of the screen the grid is on, from left to right: all of it, or beside the text."""
    l, _, r, _ = area
    if text_box:
        gap = (r - l) * 0.012
        x0, _, x1, _ = text_box
        if (x0 + x1) / 2 > (l + r) / 2 + (r - l) * .08:
            r = x0 - gap
        elif (x0 + x1) / 2 < (l + r) / 2 - (r - l) * .08:
            l = x1 + gap
    return l, r


def arrange(sizes: dict[str, tuple], look, area, k, text_box=None) -> dict[str, tuple[int, int]]:
    """The top left corner of the letters of each piece. sizes: how wide and tall its letters are.
    area is the screen without the taskbar and text_box where the wallpaper's own text is, both as
    (left, top, right, bottom) in pixels."""
    left, right = room(text_box, area)
    m, gap = MARGIN * k, GAP * k * percent(look["scale"], LEAST, MOST)
    top, bottom = area[1] + m, area[3] - m
    left, right = left + m, right - m
    stacks: dict[str, list] = {s: [] for s in SLOTS}
    out = {}
    for p in order(look):
        if p in sizes and (at := free_at(look, p)):  # where it was put, but never over the edge
            (x, y, side), (w, h), edge = at, sizes[p], 8 * k
            x = area[0] + x * (area[2] - area[0]) - {"l": 0, "c": w / 2, "r": w}[side]
            y = area[1] + y * (area[3] - area[1]) - h / 2
            out[p] = (round(max(area[0] + edge, min(x, area[2] - edge - w))), round(max(area[1] + edge, min(y, area[3] - edge - h))))
        elif p in sizes:
            stacks[slot_of(look, p)].append(p)

    def height(names):
        return sum(sizes[p][1] for p in names) + gap * (len(names) - 1)
    if text_box and room(text_box, area) == (area[0], area[2]):  # text in the middle: keep the middle column off it
        for slot, to, space in (("mc", "bc", 0), ("tc", "tl", text_box[1] - m / 2 - top), ("bc", "bl", bottom - text_box[3] - m / 2)):
            if stacks[slot] and height(stacks[slot]) > space:
                stacks[to] += stacks[slot]
                stacks[slot] = []
    starts = {}
    for c in "lcr":  # a tall stack pushes the next one on, so that none lies over another
        t, m_, b = (height(stacks[r + c]) + gap if stacks[r + c] else 0 for r in "tmb")
        middle = max(top + t, min((top + bottom - m_ + gap) / 2, bottom + gap - b - m_))
        starts |= {"t" + c: top, "m" + c: middle, "b" + c: max(middle + m_ if m_ else top + t, bottom + gap - b)}
    for slot, names in stacks.items():
        y = starts[slot]
        for p in names:
            w, h = sizes[p]
            out[p] = (round({"l": left, "c": (left + right - w) / 2, "r": right - w}[slot[1]]), round(y))
            y += h + gap
    return out


def move(look, piece: str, slot: str, above: str | None = None) -> dict:
    """slots for config.json with this piece in this place, above another one or below all that are there."""
    slots = {p: slot_of(look, p) for p in order(look)} | {p: s for p, s in (look["slots"] or {}).items() if p in PIECES and p not in order(look)}
    slots.pop(piece, None)
    out = {}
    for p, s in slots.items():
        if p == above:
            out[piece] = slot
        out[p] = s
    out.setdefault(piece, slot)
    return out


def above_which(scene, look, piece: str, slot: str, y: float) -> str | None:
    """The first piece already in that place whose middle is below y."""
    for p in order(look):
        if p != piece and p in scene.pictures and slot_of(look, p) == slot and not free_at(look, p):
            pic, (_, top) = scene.pictures[p]
            if top + pic.height / 2 > y:
                return p
    return None


class Scene:
    """Everything needed to draw the pieces for one screen, or a small copy of it."""

    def __init__(self, look, now, hijri_offset, screen, area, k, weather=None, waiting=True, dhikr=None, text_box=None, behind=None,
                 zoom=1.0):
        self.look, self.area, self.k = look, area, k
        self.text_box = text_box and tuple(v * n for v, n in zip(text_box, screen * 2))
        self.lines = {p: lines_of(p, look, now, hijri_offset, weather, waiting, dhikr) for p in pieces(look)}
        self.lines = {p: x for p, x in self.lines.items() if x}
        sizes = {}
        for p, x in self.lines.items():
            _, box = draw(x, style(look, p), k * zoom, "l", COLOURS["cream"])
            sizes[p] = (box[2] - box[0], box[3] - box[1])
        self.places = arrange(sizes, look, area, k, self.text_box)
        self.pictures, self.boxes = {}, {}
        colours = self.colours(behind, screen, sizes) if behind else {}
        for p, (x, y) in self.places.items():
            w, h = sizes[p]
            colour, haze = colours.get(p, (None, .6))
            own = style(look, p)
            side = own["align"] if own["align"] in ("l", "c", "r") else at[2] if (at := free_at(look, p)) else self.side(x, w)
            pic, box = draw(self.lines[p], own, k * zoom, side, colour, haze)
            self.boxes[p] = box
            self.pictures[p] = (pic, (x - box[0], y - box[1]))

    def colours(self, behind, screen, sizes) -> dict[str, tuple]:
        """The chosen colour of each piece, or cream or a deep blue by what is behind it: all get the one that suits
        most of them, except where the other stands out clearly better. With it, how much haze it needs."""
        light, dark, found, out = COLOURS["cream"], COLOURS["night"], {}, {}
        for p, (x, y) in self.places.items():
            r = [v * n / s for v, n, s in zip((x, y, x + sizes[p][0], y + sizes[p][1]), behind.size * 2, screen * 2)]
            part = behind.crop((max(0, int(r[0])), max(0, int(r[1])), int(r[2]) + 1, int(r[3]) + 1)).convert("RGB").resize((12, 6), Image.BOX)
            data = part.tobytes()
            levels = sorted(core.luminance(data[i:i + 3]) for i in range(0, len(data), 3))
            if chosen := COLOURS.get(style(self.look, p)["colour"]):
                out[p] = (chosen, max(0, min(1, (5 - core.contrast(core.luminance(chosen), levels[-8])) / 3)))
                continue
            found[p] = (core.contrast(core.luminance(light), levels[-8]), core.contrast(core.luminance(dark), levels[7]))
        main = sum(d for _, d in found.values()) > sum(c for c, _ in found.values())
        for p, (c, d) in found.items():
            deep = not (c > 1.3 * d and d < 4.5) if main else d > 1.3 * c and c < 4.5
            out[p] = (dark, max(0, min(1, (5 - d) / 3))) if deep else (light, max(0, min(1, (5 - c) / 3)))
        return out

    def snap(self, piece, x, y) -> tuple:
        """Where this piece goes if the corner of its picture is let go at x, y. It is drawn to the lines of the grid and
        to the edges and middles of the other pieces, and otherwise stays there. Returns the corner, the place on the
        grid or None, and the lines it was drawn to: ("x" or "y", where)."""
        l, t, r, b = self.boxes[piece]
        w, h, x, y = r - l, b - t, x + l, y + t
        left, right = room(self.text_box, self.area)
        m, reach, gap = MARGIN * self.k, max(5, 14 * self.k), GAP * self.k * percent(self.look["scale"], LEAST, MOST)
        up, down = self.area[1] + m, self.area[3] - m
        columns = {"l": (left + m, 0), "c": ((left + right) / 2, w / 2), "r": (right - m, w)}
        rows = {"t": (up, 0), "m": ((up + down) / 2, h / 2), "b": (down, h)}
        others = {p: (pos[0] + bx[0], pos[1] + bx[1], pos[0] + bx[2], pos[1] + bx[3])
                  for p, (_, pos) in self.pictures.items() if p != piece for bx in [self.boxes[p]]}
        across = [(*v, c) for c, v in columns.items()] + [
            (*v, None) for a, _, c, _ in others.values() for v in ((a, 0), ((a + c) / 2, w / 2), (c, w))]
        along = [(*v, c) for c, v in rows.items()] + [
            (*v, None) for _, a, _, c in others.values() for v in ((a, 0), ((a + c) / 2, h / 2), (c, h), (c + gap, 0), (a - gap, h))]
        to_x = min(across, key=lambda v: abs(x + v[1] - v[0]))
        to_y = min(along, key=lambda v: abs(y + v[1] - v[0]))
        lines, column, row = [], None, None
        if abs(x + to_x[1] - to_x[0]) <= reach:
            x, column = to_x[0] - to_x[1], next((c for c, v in columns.items() if abs(to_x[0] - to_x[1] - v[0] + v[1]) <= 1), None)
            lines.append(("x", to_x[0]))
        if abs(y + to_y[1] - to_y[0]) <= reach:
            y, row = to_y[0] - to_y[1], to_y[2]
            lines.append(("y", to_y[0]))
        slot = row + column if row and column else None
        for r_ in "tmb" if column else "":  # beside those that already stand there, it joins them
            there = [o for p, o in others.items() if slot_of(self.look, p) == r_ + column and not free_at(self.look, p)]
            if there and min(o[1] for o in there) - h - gap * 1.6 < y < max(o[3] for o in there) + gap * 1.6:
                slot = r_ + column
        return x - l, y - t, slot, lines

    def dropped(self, look, piece, x, y) -> dict:
        """What to change in config.json after it was let go of there."""
        x, y, slot, _ = self.snap(piece, x, y)
        if slot:
            return {"slots": move(look, piece, slot, above_which(self, look, piece, slot, y + self.pictures[piece][0].height / 2)),
                    "own": with_own(look, piece, at=None)}
        return {"own": with_own(look, piece, at=self.at(piece, x, y))}

    def at(self, piece, x, y) -> list:
        """The same place for config.json: as parts of the screen, so that it fits another screen too."""
        l, t, r, b = self.boxes[piece]
        wide, tall = self.area[2] - self.area[0], self.area[3] - self.area[1]
        middle = (x + (l + r) / 2 - self.area[0]) / wide
        side = "l" if middle < .36 else "r" if middle > .64 else "c"
        edge = {"l": x + l, "c": x + (l + r) / 2, "r": x + r}[side]
        return [round((edge - self.area[0]) / wide, 5), round((y + (t + b) / 2 - self.area[1]) / tall, 5), side]

    def side(self, x, w):
        """Letters lean to the edge that they stand on."""
        left, right = room(self.text_box, self.area)
        at = {"l": left + MARGIN * self.k, "r": right - MARGIN * self.k - w}
        return next((s for s, edge in at.items() if abs(edge - x) <= 1), "c")


# ── process ──────────────────────────────────────────────────────────
def start(cfg=None):
    """Start it if it is on and not running yet. It stops by itself when it is turned off."""
    if not desktop.HAS_WIDGET or not (cfg or engine.load_config())["widget"]["on"]:
        return
    engine.DATA_DIR.mkdir(parents=True, exist_ok=True)
    lock = desktop.lock(LOCK_PATH)
    if not lock:
        return
    lock.close()
    subprocess.Popen(engine._command("-widget"), env=dict(os.environ, PYINSTALLER_RESET_ENVIRONMENT="1"),
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def stop(timeout: float = 10) -> bool:
    if not desktop.HAS_WIDGET or not LOCK_PATH.exists():
        return True
    end = time.time() + timeout
    while time.time() < end:
        desktop.ask_to_stop(STOP_NAME, LOCK_PATH)
        lock = desktop.lock(LOCK_PATH)
        if lock:
            lock.close()
            return True
        time.sleep(0.2)
    return False


class Weather:
    """Keeps the weather fresh in the background: about once an hour, sooner after a failure."""

    def __init__(self):
        self.next, self.city, self.busy, self.failed = 0.0, None, False, False

    def check(self, look):
        if not shows_weather(look):
            self.city = None
            return
        if look["city"] != self.city:
            import weather
            self.city, self.next, self.failed = look["city"], 0.0, False
            if now := weather.latest(self.city):
                self.next = now["at"] + 3600
        if self.busy or time.time() < self.next:
            return
        self.busy = True
        threading.Thread(target=self._work, args=(self.city,), daemon=True).start()

    def _work(self, city):
        import weather
        try:
            weather.refresh(city)
            self.next, self.failed = time.time() + 3600, False
        except Exception as e:  # offline, most likely: the last weather stays until it is too old
            engine.log.info("no weather: %s", e)
            self.next, self.failed = time.time() + 600, True
        self.busy = False


def run():
    engine.setup_logging()
    engine.DATA_DIR.mkdir(parents=True, exist_ok=True)
    lock = desktop.lock(LOCK_PATH)
    if lock is None:
        return
    import weather
    desktop.prepare()
    stopper = desktop.Stopper(STOP_NAME)
    host = desktop.widget_host()
    windows: dict = {}  # by piece
    fetch = Weather()
    seen = {"config": None, "cfg": None, "shown": None, "trimmed": False, "image": None, "behind": None, "box": None, "scene": None}
    engine.log.info("widget started (pid %s)", os.getpid())

    def open_piece(name):
        w = desktop.Overlay(host)
        w.picture = (1, 1)

        def moved(x, y):
            """Let go of it: it lines up with what is near, or stays where it is."""
            scene, look = seen["scene"], engine.load_config()["widget"]
            engine.change_config(widget=scene.dropped(look, name, x, y))
            seen["shown"] = None
            tick(again=False)

        def count():
            count_dhikr(dhikr_state(), style(seen["cfg"]["widget"], "dhikr")["count"] == "free")
            show()
        w.on_moved = moved
        if name == "dhikr":
            w.on_click = count
        else:
            w.on_open = lambda: subprocess.Popen(engine.window_command(), env=dict(os.environ, PYINSTALLER_RESET_ENVIRONMENT="1"))
        return w

    def show():
        cfg = seen["cfg"]
        look = cfg["widget"]
        now, screen, area = dt.datetime.now(), desktop.screen_size(), desktop.work_area()
        sky = weather.latest(look["city"]) if shows_weather(look) else None
        st = dhikr_state(now.date()) if look["dhikr"] else None
        image = engine.current_image()
        made = image and image.stat().st_mtime_ns
        key = (now.strftime("%Y-%m-%d %H:%M"), seen["config"], screen, area, sky and sky["at"], fetch.failed, made, str(st))
        if key == seen["shown"] or any(w.dragging for w in windows.values()):
            return
        if made != seen["image"]:
            try:
                with Image.open(image) as im:
                    seen["behind"] = im.convert("RGB").resize((192, 108), Image.BOX)
            except (OSError, AttributeError):
                seen["behind"] = None
            seen["box"], seen["image"] = engine._read_json(engine.STATE_PATH, {}).get("text_box"), made
        scene = seen["scene"] = Scene(look, now, int(cfg["hijri_offset"]), screen, area, screen[1] / 1080, sky, not fetch.failed, st,
                                      seen["box"], seen["behind"])
        for name in [n for n in windows if n not in scene.pictures]:
            windows.pop(name).close()
        for name, (pic, at) in scene.pictures.items():
            w = windows.get(name) or windows.setdefault(name, open_piece(name))
            w.picture = pic.size
            w.show(pic, at)
        seen["shown"] = key

    def tick(again=True):
        try:
            if stopper.wait(0):
                return host.destroy()
            stamp = engine.CONFIG_PATH.stat().st_mtime_ns if engine.CONFIG_PATH.exists() else 0
            if stamp != seen["config"] or seen["cfg"] is None:
                seen["cfg"], seen["config"] = engine.load_config(), stamp
            if not seen["cfg"]["widget"]["on"]:
                return host.destroy()
            fetch.check(seen["cfg"]["widget"])
            show()
            if not seen["trimmed"]:
                seen["trimmed"] = True
                desktop.trim_memory()
        except Exception:
            engine.log.exception("widget")
        if again:
            host.after(1000, tick)

    host.after(1, tick)
    host.mainloop()
    engine.log.info("widget stopped")
