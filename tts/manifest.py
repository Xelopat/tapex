"""Describe the exact public inference files. No upload or network access."""
import argparse
import hashlib
import json
from pathlib import Path
import re

FILES = ("acoustic.onnx", "vocoder.onnx", "phones.json", "config.json", "LICENSE")


def manifest(directory: Path, version: str, repository: str, revision: str) -> dict:
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version):
        raise ValueError("Expected a numeric major.minor.patch model version")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*/[A-Za-z0-9][A-Za-z0-9_-]*", repository):
        raise ValueError("Expected owner/model")
    if not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Use the full Hugging Face commit hash")
    config = json.loads((directory / "config.json").read_text(encoding="utf-8"))
    if (config["sample_rate"], config["hop"], config["mels"]) != (24000, 240, 80):
        raise ValueError("Incompatible audio format")
    files = []
    for name in FILES:
        path = directory / name
        if path.is_symlink() or not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Missing, linked or empty release artifact: {name}")
        with path.open("rb") as stream:
            if stream.read(42).startswith(b"version https://git-lfs.github.com/spec/"):
                raise ValueError(f"Found an LFS pointer instead of {name}")
            stream.seek(0)
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        files.append(dict(name=name, bytes=path.stat().st_size, sha256=digest))
    return dict(schema=1, model="tapex-ru", version=version, files=files,
                sources=[f"https://tapex-reader.ru/voices/tapex-ru/{version}/",
                         f"https://huggingface.co/{repository}/resolve/{revision}/"])


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("directory", type=Path)
    cli.add_argument("version")
    cli.add_argument("repository")
    cli.add_argument("revision")
    args = cli.parse_args()
    print(json.dumps(manifest(**vars(args)), indent=2))
