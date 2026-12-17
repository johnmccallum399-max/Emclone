from __future__ import annotations

import argparse
import logging

from .config import load_settings, new_token


def main() -> None:
    parser = argparse.ArgumentParser(prog="echo-voice-server")
    parser.add_argument("--new-token", action="store_true", help="print a fresh random token and exit")
    args = parser.parse_args()
    if args.new_token:
        print(new_token())
        return

    import uvicorn

    from .app import create_app
    from .engine import PocketTTSEngine

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    settings = load_settings()
    app = create_app(PocketTTSEngine(quantize=settings.quantize), settings)
    uvicorn.run(app, host=settings.host, port=settings.port, log_level="info")


if __name__ == "__main__":
    main()
