"""Private, from-scratch pilot training. No network access and no external checkpoints."""
import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import random
import time

import torch
from torch.nn import functional as F

from articulation import parse, Phrase, PHONES
from corpus import DATA, HERE, inspect, audio, identifier
from features import features, spectral_loss, Aligner, best_path, alignment_loss
from model import Acoustic, Vocoder, HOP


def sample(root, record, device):
    wave, digest = audio(root / record["file"])
    if digest != record["sha256"]:
        raise ValueError(f"Changed audio: {record['file']}")
    mel, prosody = features(wave)
    return wave, mel.to(device), prosody.to(device)


def acoustic_loss(net, align, phrase, speaker, mel, prosody, manual, context=None, focus=0):
    scores = align(phrase.ids, mel)
    if manual:
        lengths = torch.tensor(manual, device=mel.device)
        target = torch.repeat_interleave(torch.arange(len(lengths), device=mel.device), lengths)
        path_loss = F.nll_loss(scores, target)
    else:
        lengths = best_path(scores)
        path_loss = alignment_loss(scores)
    # Never reveal reference stresses to the predictor, including at validation.
    raw = Phrase(phrase.ids, phrase.words, torch.zeros_like(phrase.explicit))
    memory = net.paragraph.encode(context) if context else None
    out = net(raw, speaker=speaker, durations=lengths, memory=memory, focus=focus)
    s = out.stress[phrase.explicit]
    stress_loss = -s.clamp_min(1e-8).log().sum() / max(1, s.numel())
    pitch, energy, voiced = out.prosody.float().unbind(1)
    f0, loudness, mask = prosody.unbind(1)
    return (F.l1_loss(out.mel.float(), mel) + .25 * path_loss + .25 * stress_loss
            + F.smooth_l1_loss(out.log_duration, lengths.float().log())
            + .3 * ((pitch - f0).abs() * mask).sum() / mask.sum().clamp_min(1)
            + .2 * F.l1_loss(energy, loudness)
            + .15 * F.binary_cross_entropy(voiced.clamp(1e-6, 1-1e-6), mask))


def clip_loss(models, item, record, speaker, training, rng):
    wave, mel, prosody = item
    if "wave" in models:
        length = min(len(mel), 48)
        pos = rng.randint(0, len(mel) - length) if training else (len(mel) - length) // 2
        y = wave[pos * HOP:(pos + length) * HOP].to(mel.device)
        return spectral_loss(models["wave"](mel[pos:pos + length]), y)
    phrase = parse(record["phones"], mel.device)
    return acoustic_loss(models["acoustic"], models["align"], phrase, speaker,
                         mel, prosody, record["durations"], record.get("context"),
                         record.get("focus", 0))


def composite(state):
    """Collapse a private table to one equal-weight candidate for listening tests."""
    table = state["speaker.weight"]
    if len(table) < 4:
        raise ValueError("Not enough speakers for an aggregate")
    return dict(state, **{"speaker.weight": table.float().mean(0, keepdim=True)})


def build(stage, speakers):
    if stage == "acoustic":
        return torch.nn.ModuleDict(dict(acoustic=Acoustic(speakers), align=Aligner()))
    return torch.nn.ModuleDict(dict(wave=Vocoder()))


def train(args):
    device = torch.device(args.device)
    if device.type == "cuda" and not torch.cuda.is_available():
        raise RuntimeError("CUDA unavailable. Check GPU driver and PyTorch installation.")
    torch.set_num_threads(2)
    torch.manual_seed(args.seed)
    rng = random.Random(args.seed)
    rows, counts, identity = inspect(args.root)
    speakers = sorted(counts)
    by_voice = defaultdict(list)
    dev = defaultdict(list)
    for record in rows:
        if record["split"] == "train":
            by_voice[record["speaker"]].append(record)
        elif record["split"] == "dev":
            dev[record["speaker"]].append(record)
    code = hashlib.sha256()
    for name in ("model.py", "paragraph.py", "articulation.py", "features.py", "corpus.py", "train.py"):
        code.update((Path(__file__).with_name(name)).read_bytes().replace(b"\r\n", b"\n"))
    spec = dict(stage=args.stage, corpus=identity, code=code.hexdigest(), seed=args.seed,
                accumulation=args.accum, phones=PHONES, speakers=speakers)
    folder = HERE / "runs" / identifier(args.run) / args.stage
    checkpoint = folder / "last.pt"
    if args.resume != checkpoint.exists():
        raise ValueError("Use a new run ID or --resume with an existing local checkpoint")
    folder.mkdir(parents=True, exist_ok=True)
    models = build(args.stage, len(speakers)).to(device)
    optimizer = torch.optim.AdamW(models.parameters(), lr=2e-4)
    start, best = 0, float("inf")
    if args.resume:
        saved = torch.load(checkpoint, map_location="cpu", weights_only=True)
        if saved["spec"] != spec:
            raise ValueError("Corpus, code or settings changed. Choose a new run ID.")
        models.load_state_dict(saved["model"])
        optimizer.load_state_dict(saved["optimizer"])
        start, best = saved["step"], saved["best"]
        rng.setstate(saved["rng"])
        torch.set_rng_state(saved["torch_rng"])
        if device.type == "cuda" and saved["cuda_rng"] is not None:
            torch.cuda.set_rng_state(saved["cuda_rng"])
        del saved
    if start >= args.steps:
        raise ValueError("--steps must exceed the completed step count")
    clock = time.monotonic()
    report_start = start
    for step in range(start + 1, args.steps + 1):
        models.train()
        optimizer.zero_grad(set_to_none=True)
        total = 0.
        for i in range(args.accum):
            # Each speaker contributes equally across a full cycle.
            sid = ((step - 1) * args.accum + i) % len(speakers)
            row = rng.choice(by_voice[speakers[sid]])
            item = sample(args.root, row, device)
            loss = clip_loss(models, item, row, sid, True, rng)
            (loss / args.accum).backward()
            total += loss.detach().item() / args.accum
        torch.nn.utils.clip_grad_norm_(models.parameters(), 1., error_if_nonfinite=True)
        optimizer.step()
        if step % args.every and step != args.steps:
            continue
        models.eval()
        with torch.no_grad():
            validation = []
            for sid, speaker in enumerate(speakers):
                scores = [clip_loss(models, sample(args.root, row, device), row, sid,
                                    False, rng).item() for row in dev[speaker]]
                validation.append(sum(scores) / len(scores))
            score = sum(validation) / len(validation)
        if not torch.isfinite(torch.tensor(score)):
            raise ValueError("Nonfinite dev loss")
        metrics = dict(step=step, last_train=total, dev=score,
                       sec_per_step=(time.monotonic()-clock)/(step-report_start))
        if device.type == "cuda":
            metrics["peak_mib"] = torch.cuda.max_memory_allocated() // 2**20
        print(json.dumps(metrics), flush=True)
        with (folder / "metrics.jsonl").open("a", encoding="utf-8") as log:
            log.write(json.dumps(metrics) + "\n")
        if score < best:
            best = score
            state = (composite(models["acoustic"].state_dict()) if "acoustic" in models
                     else models["wave"].state_dict())
            torch.save(dict(state=state, corpus=identity, stage=args.stage, step=step),
                       folder / "candidate.tmp")
            (folder / "candidate.tmp").replace(folder / "candidate.pt")
        torch.save(dict(spec=spec, step=step, best=best, model=models.state_dict(),
                        optimizer=optimizer.state_dict(), rng=rng.getstate(),
                        torch_rng=torch.get_rng_state(),
                        cuda_rng=torch.cuda.get_rng_state() if device.type == "cuda" else None),
                   folder / "last.tmp")
        (folder / "last.tmp").replace(checkpoint)
        clock, report_start = time.monotonic(), step


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("stage", choices=("acoustic", "vocoder"))
    cli.add_argument("--root", type=Path, default=DATA)
    cli.add_argument("--run", required=True)
    cli.add_argument("--device", choices=("cuda", "cpu"), default="cuda")
    cli.add_argument("--steps", type=int, required=True)
    cli.add_argument("--every", type=int, default=100)
    cli.add_argument("--accum", type=int, default=4)
    cli.add_argument("--seed", type=int, default=41)
    cli.add_argument("--resume", action="store_true")
    args = cli.parse_args()
    if min(args.accum, args.steps, args.every) < 1:
        cli.error("Use positive counts")
    train(args)
