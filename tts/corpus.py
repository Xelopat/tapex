"""Private recording sheets, audio QC and reproducible train/dev/test inventories."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import wave
from collections import Counter, defaultdict

import numpy as np
import torch

from articulation import parse, VOWELS, SOFT
from paragraph import unmarked
from model import HOP, SAMPLE_RATE, MAX_FRAMES

HERE = Path(__file__).resolve().parent
DATA = HERE / "data"
ACCENT = "\u0301"
FLAGS = ("text", "performance", "recording", "tts", "public_weights",
         "commercial_reuse", "similarity_review")


def draft(text):
    """First-pass orthographic labels. Human review is required before admission."""
    phones = []
    vowels = dict(zip("аэиыоуяеёю", "аэиыоуаэоу"))
    for token in re.findall(r"[а-яё\u0301]+|[,.!?]", text.lower()):
        if token in ",.!?":
            phones.append(token)
            continue
        if phones and phones[-1] not in ",.!?":
            phones.append("|")
        for i, c in enumerate(token):
            prev = token[i-1] if i else ""
            nxt = token[i+1:i+2]
            if c in vowels:
                if c in "яеёю" and (not prev or prev in "ьъ" or prev in vowels or prev == ACCENT):
                    phones.append("й")
                v = vowels[c]
                if c == "и" and prev and prev in "жшц":
                    v = "ы"
                phones.append(v + (ACCENT if nxt == ACCENT or c == "ё" else ""))
            elif c not in "ьъ" + ACCENT:
                phones.append(c + ("'" if c in SOFT and nxt and nxt in "ьеёияю" else ""))
    return " ".join(phones)


def table(file):
    with file.open(encoding="utf-8-sig", newline="") as src:
        return list(csv.DictReader(src, delimiter="\t"))


def identifier(value):
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", value):
        raise ValueError(f"Bad ID: {value!r}")
    return value


def connect_paragraphs(records):
    """Keep splits, chapter groups and performers isolated, even for interleaved rows."""
    grouped = defaultdict(dict)
    for row in records:
        name = row.get("paragraph") or ""
        part, count = row.get("part") or "", row.get("parts") or ""
        if not (name or part or count):
            continue  # Older sheets contain independent clips only.
        if not (name and part.isdecimal() and count.isdecimal()
                and 1 <= int(part) <= int(count)):
            raise ValueError(f"Bad paragraph position for {row['id']}")
        key = (row["speaker"], row["group"], identifier(name))
        index = int(part) - 1
        if index in grouped[key]:
            raise ValueError(f"Duplicate paragraph position: {key}")
        grouped[key][index] = row
    for key, block in grouped.items():
        if (len({r["split"] for r in block.values()}) != 1
                or any(int(r["parts"]) != len(block) for r in block.values())):
            raise ValueError(f"Mixed split or incomplete paragraph: {key}")
        parts = tuple(unmarked(block[i]["text"]) for i in range(len(block)))
        for index, row in block.items():
            row["context"] = parts
            row["focus"] = index


def new_speaker(root, speaker, prompts=None):
    folder = root / identifier(speaker)
    rows = (table(prompts) if prompts else
            table(HERE / "prompts.tsv") + table(HERE / "paragraphs.tsv"))
    folder.mkdir(parents=True, exist_ok=False)
    rights = dict(source="", terms="", evidence="", **dict.fromkeys(FLAGS, False))
    (folder / "rights.json").write_text(json.dumps(rights, indent=2), encoding="utf-8")
    keys = ["id", "split", "group", "task", "text", "paragraph", "part", "parts", "phones", "durations", "reviewed"]
    with (folder / "sheet.tsv").open("x", encoding="utf-8-sig", newline="") as f:
        out = csv.DictWriter(f, fieldnames=keys, delimiter="\t")
        out.writeheader()
        for row in rows:
            out.writerow(dict(row, phones=draft(row["text"]), durations="", reviewed="no"))


def audio(file):
    with wave.open(str(file), "rb") as wav:
        rate, size = wav.getframerate(), wav.getnframes()
        if rate not in (24000, 48000) or wav.getnchannels() != 1 or wav.getsampwidth() != 2:
            raise ValueError("Expected mono PCM16 WAV at 24 or 48 kHz")
        if not .6 * rate <= size <= 12 * rate:
            raise ValueError("Clip outside 0.6..12 seconds")
        pcm = wav.readframes(size)
    if len(pcm) != 2 * size:
        raise ValueError("Truncated WAV")
    y = np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768
    if np.max(np.abs(y)) >= .999:
        raise ValueError("Possible clipping")
    if abs(float(y.mean())) > .025 or np.mean(y**2) < 1e-5:
        raise ValueError("Excessive DC offset or too quiet")
    if rate == 48000:
        n = np.arange(-64, 65)
        kernel = np.sinc(.46 * n) * np.kaiser(129, 8)
        y = np.convolve(y, kernel / kernel.sum(), mode="same")[::2].astype(np.float32)
    y = np.pad(y, (0, -len(y) % HOP))
    return torch.from_numpy(y), hashlib.sha256(y.tobytes()).hexdigest()


def read_rights(folder):
    rights = json.loads((folder / "rights.json").read_text(encoding="utf-8-sig"))
    missing = [k for k in FLAGS if rights.get(k) is not True]
    missing += [k for k in ("source", "terms", "evidence") if not str(rights.get(k) or "").strip()]
    if missing:
        raise ValueError(f"{folder.name}: unconfirmed rights: {', '.join(missing)}")
    return rights


def inspect(root):
    records, rights, splits, hashes = [], {}, {}, set()
    totals = defaultdict(Counter)
    for sheet in sorted(root.glob("*/sheet.tsv")):
        speaker = identifier(sheet.parent.name)
        rows = [r for r in table(sheet) if r["reviewed"] == "yes"]
        if not rows:
            continue
        rights[speaker] = read_rights(sheet.parent)
        ids = set()
        for row in rows:
            key = identifier(row["id"])
            split = row["split"]
            if split not in ("train", "dev", "test") or key in ids:
                raise ValueError(f"{speaker}/{key}: repeated ID or bad split")
            ids.add(key)
            text = re.sub("[^а-я]", "", row["text"].lower().replace("ё", "е"))
            group = identifier(row["group"])
            if not text:
                raise ValueError("Missing Russian transcript")
            for tag in (("text", text), ("group", group)):
                if splits.setdefault(tag, split) != split:
                    raise ValueError(f"Split leakage: {tag}")
            name = f"{speaker}/{key}.wav"
            file = root / name
            if not file.resolve().is_relative_to(root.resolve()):
                raise ValueError("External recording link")
            try:
                phrase = parse(row["phones"])
                if not (phrase.ids < len(VOWELS)).any():
                    raise ValueError("No vowel")
                y, digest = audio(file)
                if digest in hashes:
                    raise ValueError("Duplicate PCM")
                hashes.add(digest)
                frames = len(y) // HOP
                durations = [int(x) for x in row["durations"].split()]
                if len(phrase.ids) > frames or frames > MAX_FRAMES:
                    raise ValueError("Impossible phone count")
                if durations and (len(durations) != len(phrase.ids) or min(durations) < 1
                                  or sum(durations) != frames):
                    raise ValueError("Invalid manual alignment")
            except (ValueError, wave.Error, EOFError, OSError) as exc:
                raise ValueError(f"{name}: {exc}") from exc
            records.append(dict(row, speaker=speaker, file=name, sha256=digest, frames=frames,
                                durations=durations))
            totals[speaker][split] += frames
    if len(totals) < 4:
        raise ValueError("Use at least four reviewed participants for the composite voice")
    for speaker, t in totals.items():
        if not (t["train"] and t["dev"] and t["test"]):
            raise ValueError(f"{speaker} needs train/dev/test clips")
    counts = [t["train"] for t in totals.values()]
    if max(counts) > 2 * min(counts):
        raise ValueError("Unbalanced speakers: training durations differ by more than 2x")
    payload = json.dumps([records, rights], ensure_ascii=False, sort_keys=True).encode()
    connect_paragraphs(records)
    return records, totals, hashlib.sha256(payload).hexdigest()


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--root", type=Path, default=DATA)
    cli.add_argument("--init", metavar="SPEAKER")
    cli.add_argument("--prompts", type=Path)
    args = cli.parse_args()
    if args.init:
        new_speaker(args.root, args.init, args.prompts)
    else:
        items, stats, fingerprint = inspect(args.root)
        for person, counts in stats.items():
            print(person, {s: round(n * HOP / SAMPLE_RATE, 2) for s, n in counts.items()}, "seconds")
        inventory = args.root / "inventory.json"
        # Rebuild derived context from paragraph IDs on read, avoid quadratic output.
        clips = [{k: v for k, v in row.items() if k not in ("context", "focus")} for row in items]
        print(sum("context" in row for row in items), "clips with paragraph context")
        inventory.write_text(json.dumps(dict(fingerprint=fingerprint, clips=clips),
                                         ensure_ascii=False, indent=2), encoding="utf-8")
        print(len(items), "clips,", fingerprint, inventory)
