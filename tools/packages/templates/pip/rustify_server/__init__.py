"""Rustify's server and its web player: this package only carries the program and starts it."""

import os
import pathlib
import sys


def main():
    here = pathlib.Path(__file__).resolve().parent
    program = str(here / "rustify-server")
    os.environ.setdefault("RUSTIFY_WEB_ROOT", str(here / "web"))
    # The same process: a service manager's signals reach it, and nothing of Python stays in memory.
    os.execv(program, [program, *sys.argv[1:]])
