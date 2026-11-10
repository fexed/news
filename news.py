#!/usr/bin/env python3
"""Terminal headlines (AI, Tech, Space; opt-in APOD, Gaming, World, Finance, Local), newest first, with clickable links.

Renders the JSON produced by newscore.py, which does all fetching and parsing.

Usage: news.py [-n LIMIT] [-u] [-t TOPIC] [-a] [-s SINCE] [-g TEXT] [-r] [--no-cache] [--json-in FILE]
"""
import argparse
import json
import os
import select
import shutil
import sys
import termios
import tty
from datetime import datetime, timezone

BOLD, DIM, RESET = "\033[1m", "\033[2m", "\033[0m"
LIGHT = "\033[38;5;252m"  # light gray headlines
GRAY = "\033[38;5;240m"
# URL style: italic, underline, dark gray
STYLE = "\033[3;4;38;5;240m"


def link(url, text):
    # OSC 8 hyperlink: clickable in iTerm2, VS Code and compatible terminals
    return f"\033]8;;{url}\033\\{text}\033]8;;\033\\"


def human(n):
    for unit in ("B", "KB", "MB"):
        if n < 1024 or unit == "MB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024


def ago(published):
    d = datetime.strptime(published, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    m = max(int((datetime.now(timezone.utc) - d).total_seconds() // 60), 0)
    if m < 60:
        return f"{m}m"
    if m < 1440:
        return f"{m // 60}h"
    return f"{m // 1440}d"


def render(data, limit, raw, width):
    topics = {t["id"]: t for t in data["topics"]}
    stats = data["stats"]
    # Tab bar: selected topics in bold white, the rest dark gray
    tabs = "  ".join(
        f"{BOLD}\033[38;5;255m{t['id']}{RESET}" if t["selected"] else f"{GRAY}{t['id']}{RESET}" for t in data["topics"]
    )
    lines = [f"{tabs}  {GRAY}· {stats['fetch_seconds']:.1f}s · {human(stats['bytes'])}{RESET}"]
    room = max(width - 6 - 15 - 13 - 1 - 4, 20)
    for n, it in enumerate(data["items"][:limit], 1):
        title = it["title"]
        shown = title if len(title) <= room else title[: room - 1] + "…"
        code = it["source_color"]
        name = it["source"][:14]
        src = f"\033[38;5;{code}m{name:<14}{RESET}" if code else f"{name:<14}"
        tag = it["tag"][:12]
        pad = 12 - len(tag)
        if tag == "APOD":
            tag, pad = "📷 " + tag, pad - 2  # emoji is two columns wide
        tagc = f"\033[38;5;{topics[it['topic']]['color']}m{tag}{' ' * pad}{RESET}"
        head = f"{LIGHT}{shown}{RESET}"
        lines.append(f"{DIM}{n:>3} {ago(it['published']):>4}{RESET} {src} {tagc} {head if raw else link(it['url'], head)}")
        if raw:
            lines.append(STYLE + it["url"] + RESET)
    return lines


def read_key(fd):
    ch = os.read(fd, 1)
    if ch == b"\x1b":
        # Arrow/page keys arrive as ESC [ ... sequences
        seq = b""
        while select.select([fd], [], [], 0.05)[0]:
            c = os.read(fd, 1)
            seq += c
            if c.isalpha() or c == b"~":
                break
        return "\x1b" + seq.decode(errors="ignore")
    return ch.decode(errors="ignore")


def page(lines, height):
    if not (sys.stdin.isatty() and sys.stdout.isatty()):
        print("\n".join(lines))
        return
    pos = 0
    step = max(height - 1, 1)

    def show(count):
        nonlocal pos
        chunk = lines[pos : pos + count]
        if chunk:
            sys.stdout.write("\n".join(chunk) + "\n")
            pos += len(chunk)
        sys.stdout.flush()

    show(step)
    fd = sys.stdin.fileno()
    old = termios.tcgetattr(fd)
    prompt = f"{DIM}-- space/PgDn: page, other key: line, q: quit --{RESET}"
    try:
        tty.setcbreak(fd)
        while pos < len(lines):
            sys.stdout.write(prompt)
            sys.stdout.flush()
            key = read_key(fd)
            sys.stdout.write("\r\033[K")
            if key in ("q", "Q", "\x03"):
                break
            show(step if key in (" ", "\x1b[6~") else 1)
    finally:
        termios.tcsetattr(fd, termios.TCSADRAIN, old)
        sys.stdout.write("\r\033[K")
        sys.stdout.flush()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("-n", "--limit", type=int, default=None, help="max headlines (default: all)")
    ap.add_argument("-u", "--urls", action="store_true", help="print raw URLs under headlines")
    ap.add_argument("-t", "--topic", choices=["ai", "tech", "space", "apod", "gaming", "world", "finance", "local"], help="only this topic (apod, gaming, world, finance, local are opt-in)")
    ap.add_argument("-a", "--all", action="store_true", help="include opt-in topics (apod, gaming, world, finance, local)")
    ap.add_argument("-s", "--since", default="7d", help="only headlines newer than this, e.g. 90m, 6h, 2d (default: 7d)")
    ap.add_argument("-g", "--grep", help="only headlines containing this text (case-insensitive)")
    ap.add_argument("-r", "--refresh", action="store_true", help="skip the cache TTL and revalidate every feed")
    ap.add_argument("--no-cache", action="store_true", help="ignore and don't write the response cache")
    ap.add_argument("--json-in", metavar="FILE", help="render this newscore JSON ('-' for stdin) instead of fetching")
    args = ap.parse_args()

    if args.json_in:
        data = json.load(sys.stdin if args.json_in == "-" else open(args.json_in))
    else:
        import newscore

        if newscore.age_minutes(args.since) is None:
            ap.error("--since must look like 90m, 6h or 2d")
        cache = None if args.no_cache else os.path.expanduser("~/.cache/news.py")
        data = json.loads(newscore.collect_json(args.topic, args.all, args.since, args.grep, cache, args.refresh))

    size = shutil.get_terminal_size()
    page(render(data, args.limit, args.urls, size.columns), size.lines)


if __name__ == "__main__":
    main()
