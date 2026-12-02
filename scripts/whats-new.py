#!/usr/bin/env python3
"""Prints what's new in this version, as a short "- " list for the release notes and the app.

It's the points added to CHANGELOG.md since the previous released version (the newest v0.1.* tag
before HEAD), in plain words for players. If none were added, a generic line.
"""
import subprocess
import sys


def git(*args):
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout


def previous_tag():
    try:
        return git("describe", "--tags", "--abbrev=0", "--match", "v0.1.*", "HEAD^").strip()
    except subprocess.CalledProcessError:
        return None


def added_points(tag):
    if tag:
        diff = git("diff", "-U0", tag, "HEAD", "--", "CHANGELOG.md")
        lines = [l[1:] for l in diff.splitlines() if l.startswith("+") and not l.startswith("+++")]
    else:  # no earlier version: the newest day in the changelog
        lines, seen_day = [], False
        for l in open("CHANGELOG.md", encoding="utf-8").read().splitlines():
            if l.startswith("## "):
                if seen_day:
                    break
                seen_day = True
            elif seen_day:
                lines.append(l)
    out = []
    for l in lines:
        s = l.rstrip()
        if s.startswith("- "):
            out.append(s)
        elif out and s.startswith("  ") and s.strip():  # a point wrapped onto the next line
            out[-1] += " " + s.strip()
    return out


def main():
    points = added_points(previous_tag())
    sys.stdout.write("\n".join(points or ["- Small fixes and improvements"]) + "\n")


if __name__ == "__main__":
    main()
