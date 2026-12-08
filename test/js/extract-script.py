#!/usr/bin/env python3
"""Pulls the auto-login JavaScript out of MainActivity.java so it can be tested without a phone.

The script is built in Java as a run of string literals, ending with the call arguments, so this
reads the literals up to the "})(" that starts the argument list and closes the function with "})".
Prints the script on stdout.
"""
import pathlib
import re
import sys

src = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "src/com/ahmed/modemlogin/MainActivity.java")
text = src.read_text(encoding="utf-8")
start = text.index("String script = ")
end = text.index("final boolean wasAuto = auto;", start)
buf = ""
for line in text[start:end].split("\n"):
    hit = False
    for lit in re.findall(r'"((?:[^"\\]|\\.)*)"', line):
        if lit == "})(":
            hit = True
            break
        buf += lit
    if hit:
        break
out = (buf.replace("\\\\", "\x00").replace('\\"', '"')
          .replace("\\n", "\n").replace("\\t", "\t").replace("\x00", "\\"))
sys.stdout.write(out + "})")
