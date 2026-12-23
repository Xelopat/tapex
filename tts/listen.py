"""Local blind comparison on shared dev/test prompts, for consenting participants only."""
import argparse
import csv
from collections import defaultdict
import hashlib
import random
import wave

import torch

from articulation import parse
from corpus import HERE, DATA, identifier, inspect, audio
from model import Acoustic, Vocoder, SAMPLE_RATE


def matched(rows, speakers, split):
    groups = defaultdict(dict)
    for row in rows:
        if row["split"] == split:
            groups[(row["text"], row["phones"])][row["speaker"]] = row
    return [(text, score, group) for (text, score), group in groups.items()
            if set(group) == set(speakers)]


def save(path, signal):
    if not torch.isfinite(signal).all() or signal.abs().max() < 1e-6:
        raise ValueError("Invalid or silent sample")
    # Match nominal RMS for the private listening copies, limit peaks.
    gain = min(.08 / signal.square().mean().sqrt().item(), .9 / signal.abs().max().item())
    with wave.open(str(path), "wb") as target:
        target.setparams((1, 2, SAMPLE_RATE, 0, "NONE", ""))
        target.writeframes((signal * gain * 32767).numpy().astype("<i2").tobytes())


@torch.inference_mode()
def prepare(root, run, split, session):
    torch.set_num_threads(2)
    rows, counts, identity = inspect(root)
    tasks = matched(rows, counts, split)
    if not tasks:
        raise ValueError("No matching held-out lines across speakers")
    models = dict(acoustic=Acoustic(1), vocoder=Vocoder())
    versions = []
    for stage, net in models.items():
        pack = torch.load(run / stage / "candidate.pt", weights_only=True, map_location="cpu")
        if pack["corpus"] != identity or pack["stage"] != stage:
            raise ValueError("Use checkpoints from this exact corpus and stage")
        net.load_state_dict(pack["state"])
        net.eval()
        versions.append(str(pack["step"]))
    directory = run / f"listen-{split}-{session}"
    directory.mkdir(exist_ok=False)
    rng = random.Random(hashlib.sha256(session.encode()).digest())
    with (directory / "key.tsv").open("x", encoding="utf-8-sig", newline="") as keys, \
         (directory / "ratings.tsv").open("x", encoding="utf-8-sig", newline="") as form:
        key = csv.writer(keys, delimiter="\t")
        ratings = csv.writer(form, delimiter="\t")
        key.writerow(["pair", "participant", "text", "acoustic_step", "vocoder_step"])
        ratings.writerow(["pair", "same_voice_1_to_5", "comment"])
        for i, (text, score, group) in enumerate(tasks):
            # Stress markers are labels. Hide them from the candidate during evaluation.
            phrase = parse(score.replace("\u0301", ""))
            out = models["acoustic"](phrase)
            voice = models["vocoder"](out.mel)
            save(directory / f"{i:03d}-X.wav", voice)
            order = sorted(group)
            rng.shuffle(order)
            for j, person in enumerate(order):
                row = group[person]
                ref, digest = audio(root / row["file"])
                if digest != row["sha256"]:
                    raise ValueError("Changed reference")
                pair = f"{i:03d}-{j:02d}"
                save(directory / f"{pair}.wav", ref)
                key.writerow([pair, person, text, *versions])
                ratings.writerow([pair, "", ""])
    print("Private local comparison only:", directory)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--run", required=True, type=identifier)
    cli.add_argument("--session", required=True, type=identifier)
    cli.add_argument("--split", choices=("dev", "test"), default="dev")
    args = cli.parse_args()
    prepare(DATA, HERE / "runs" / args.run, args.split, args.session)
