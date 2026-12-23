"""Pinned checkpoints. Download at image build time only."""

import hashlib
import json
import os
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(os.getenv("COMIC_MODELS", "models"))
MANIFEST = json.loads(Path(__file__).with_name("models.json").read_text("utf8"))


def verified(name):
    path = ROOT / name
    with path.open("rb") as src:
        if hashlib.file_digest(src, "sha256").hexdigest() != MANIFEST[name][0]:
            raise ValueError("Checkpoint digest mismatch: " + name)
    return path


def fetch(name):
    digest, *sources = MANIFEST[name]
    if (ROOT / name).is_file():
        return verified(name)
    dest = ROOT / name
    dest.parent.mkdir(parents=True, exist_ok=True)
    temp = dest.with_suffix(dest.suffix + ".partial")
    for i in range(3):
        for url in sources:
            try:
                req = urllib.request.Request(url, headers={"User-Agent": "GalleryImport/2.1"})
                with urllib.request.urlopen(req, timeout=100) as src, temp.open("wb") as target:
                    while chunk := src.read(1 << 20):
                        target.write(chunk)
                        if target.tell() > 800 * 1024 * 1024:
                            raise ValueError("Oversized checkpoint")
                with temp.open("rb") as src:
                    if hashlib.file_digest(src, "sha256").hexdigest() != digest:
                        raise ValueError("Invalid digest")
                temp.replace(dest)
                print("Verified", name, flush=True)
                return dest
            except (OSError, ValueError) as error:
                print(name, type(error).__name__, getattr(error, "code", None), flush=True)
        time.sleep(2**i)
    raise RuntimeError("Could not install " + name)


if __name__ == "__main__":
    import sys

    group = sys.argv[1]
    names = [name for name in MANIFEST if group == "all" or group == ("gpu" if "/" in name else "cpu")]
    if not names:
        raise ValueError("Expected cpu, gpu or all")
    with ThreadPoolExecutor(max_workers=4) as pool:
        list(pool.map(fetch, names))
