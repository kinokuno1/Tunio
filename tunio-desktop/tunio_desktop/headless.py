"""Tunio's engine without a window, for the native Windows app (TunioEngine.exe next to Tunio.exe).

Prints one line `TUNIO_READY <base url> <token>` once the local API is up, then runs until its standard input is
closed (Tunio.exe closes it when it quits, or Windows does if Tunio.exe crashes), so the engine never outlives
the app."""
from __future__ import annotations

import sys

from . import server


def main():
    httpd, url = server.start()
    base, _, token = url.partition("/?t=")
    print("TUNIO_READY", base, token, flush=True)
    try:
        sys.stdin.read()  # blocks until the app closes our input
    except Exception:  # noqa: BLE001
        pass
    httpd.shutdown()


if __name__ == "__main__":
    main()
