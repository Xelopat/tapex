from argparse import Namespace
from unittest.mock import patch
import json
from pathlib import Path
import tempfile
import unittest
import wave

import numpy as np
import torch

from articulation import parse, PHONES
from corpus import draft, table, inspect, new_speaker, HERE, FLAGS, audio
from features import features, best_path, alignment_loss
from train import composite, clip_loss, train
from listen import matched
from features import Aligner
from model import Acoustic, Vocoder


def setUpModule():
    torch.set_num_threads(2)
    torch.manual_seed(9)


def fixture(path, seed, rate=24000):
    with wave.open(str(path), "wb") as w:
        w.setparams((1, 2, rate, 0, "NONE", ""))
        numbers = np.random.default_rng(seed).integers(-3000, 3000, int(.8 * rate), dtype="<i2")
        w.writeframes(numbers.tobytes())


class CorpusTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        prompts = self.root / "fixture.tsv"
        prompts.write_text("id\tsplit\tgroup\ttask\ttext\n"
                           "a\ttrain\tx\tqa\tМа́ма.\n"
                           "b\tdev\ty\tqa\tМа́ло.\n"
                           "c\ttest\tz\tqa\tМи́ла.\n", encoding="utf-8")
        for i in range(4):
            person = str(i)
            new_speaker(self.root, person, prompts)
            folder = self.root / person
            sheet = folder / "sheet.tsv"
            sheet.write_text(sheet.read_text(encoding="utf-8-sig").replace("\tno", "\tyes"),
                             encoding="utf-8")
            rights = dict.fromkeys(FLAGS, True)
            rights.update(source="fixture", terms="fixture", evidence="fixture")
            (folder / "rights.json").write_text(json.dumps(rights))
            for j, key in enumerate("abc"):
                fixture(folder / f"{key}.wav", i*10+j, 48000 if i == 1 else 24000)

    def test_inventory(self):
        clips, counts, sha = inspect(self.root)
        self.assertEqual(len(clips), 12)
        self.assertEqual(counts["1"]["train"], 80)
        self.assertEqual(sha, inspect(self.root)[2])

    def test_checkpoint_roundtrip_with_optimizer_disabled(self):
        rows, speakers, _ = inspect(self.root)
        self.assertEqual(len(matched(rows, speakers, "dev")), 1)
        args = Namespace(stage="acoustic", run="probe", seed=1, root=self.root, device="cpu",
                         every=1, accum=1, steps=1, resume=False)
        def tiny(stage, n):
            return torch.nn.ModuleDict(dict(acoustic=Acoustic(n, 32, 32, 1), align=Aligner()))
        with patch("train.HERE", self.root), patch("train.build", tiny), \
                patch.object(torch.optim.AdamW, "step", return_value=None):
            train(args)
            args.steps, args.resume = 2, True
            train(args)
            candidate = torch.load(self.root / "runs/probe/acoustic/candidate.pt",
                                   map_location="cpu", weights_only=True)
            self.assertEqual(len(candidate["state"]["speaker.weight"]), 1)
            fixture(self.root / "1/a.wav", 77)
            with self.assertRaisesRegex(ValueError, "changed"):
                train(args)

    def test_rights_and_duplicates(self):
        fixture(self.root / "0/b.wav", 0)
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            inspect(self.root)
        (self.root / "0/rights.json").write_text("{}")
        with self.assertRaisesRegex(ValueError, "public_weights"):
            inspect(self.root)

    def test_split_and_alignment(self):
        sheet = self.root / "0/sheet.tsv"
        orig = sheet.read_text(encoding="utf-8")
        sheet.write_text(orig.replace("Ма́ло.", "Ма́ма?"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "leakage"):
            inspect(self.root)
        sheet.write_text(orig.replace("\t\tyes", "\t1 2\tyes"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "alignment"):
            inspect(self.root)

    def test_reject_silence(self):
        wav = self.root / "empty.wav"
        with wave.open(str(wav), "wb") as w:
            w.setparams((1, 2, 24000, 0, "NONE", ""))
            w.writeframes(bytes(48000))
        with self.assertRaisesRegex(ValueError, "quiet"):
            audio(wav)


class PilotTests(unittest.TestCase):
    def test_prompts(self):
        rows = table(HERE / "prompts.tsv")
        self.assertEqual(len({r["id"] for r in rows}), 60)
        ids = set()
        self.assertEqual({s: sum(r['split'] == s for r in rows) for s in ('train','dev','test')},
                         {'train': 48, 'dev': 6, 'test': 6})
        for row in rows:
            p = parse(draft(row["text"]))
            if row["split"] == "train":
                ids.update(p.ids.tolist())
        self.assertEqual(set(range(len(PHONES))), ids)

    def test_align(self):
        logits = torch.tensor([[5., 0.], [4., 1.], [0., 4.]], requires_grad=True)
        scores = logits.log_softmax(1)
        self.assertEqual(best_path(scores).tolist(), [2, 1])
        loss = alignment_loss(scores)
        mass = (scores[0, 0] + scores[-1, 1]).exp()
        torch.testing.assert_close(loss, -mass.log() / 3)
        loss.backward()
        self.assertTrue(logits.grad.isfinite().all())

    def test_training_losses_without_updates(self):
        wave_data = torch.randn(14400) * .03
        mel, prosody = features(wave_data)
        self.assertEqual(mel.shape, (60, 80))
        net = dict(acoustic=Acoustic(4, 32, 32, 1), align=Aligner())
        for stage, lengths in ((net, []), (net, [10, 10, 10, 20, 10]),
                               ({"wave": Vocoder(32)}, [])):
            rec = dict(phones="м а́ м а .", durations=lengths)
            loss = clip_loss(stage, (wave_data, mel, prosody), rec, 0, False, None)
            self.assertTrue(loss.isfinite())
            loss.backward()
        self.assertTrue(net["align"].phone.weight.grad.isfinite().all())
        candidate = composite(net["acoustic"].state_dict())
        self.assertEqual(candidate["speaker.weight"].shape, (1, 64))
        self.assertEqual(len(net["acoustic"].speaker.weight), 4)
        Acoustic(1, 32, 32, 1).load_state_dict(candidate)
