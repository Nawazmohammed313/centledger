#!/usr/bin/env python3
"""Regenerate the committed FastAPI OpenAPI spec for the invoice parser.

Reads the live FastAPI app (app.main:app) and writes openapi.json next
to this service's README, so the committed file is always the spec the
running service serves at /openapi.json. CI regenerates and fails on
any diff, so a stale spec cannot slip through.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.main import app  # noqa: E402

OUT = Path(__file__).resolve().parent.parent / "openapi.json"


def main() -> None:
    spec = app.openapi()
    OUT.write_text(json.dumps(spec, indent=2, sort_keys=True) + "\n")
    print(f"wrote {OUT} ({len(spec['paths'])} paths)")


if __name__ == "__main__":
    main()
