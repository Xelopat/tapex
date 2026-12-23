import hashlib
from pathlib import Path
import tempfile
import unittest

import torch

from articulation import AXES, FRONT, ROUND, SEAL, Motion, parse
from manifest import FILES, manifest
from model import Acoustic, Vocoder, HOP, MELS, accents


def setUpModule():
    torch.set_num_threads(2)
    torch.manual_seed(101)


def trajectory(score, length=8):
    ids = parse(score).ids
    frames = torch.arange(len(ids)).repeat_interleave(length)
    return Motion()(ids, frames, torch.zeros(len(ids), 2 * AXES))


class GestureTests(unittest.TestCase):
    def test_rounding_before_release(self):
        mu, ma = trajectory("м у"), trajectory("м а")
        self.assertGreater(mu[7, SEAL], .98)
        self.assertGreater(mu[5, ROUND] - ma[5, ROUND], .4)
        torch.testing.assert_close(mu, trajectory("м | у"))

    def test_carryover_decays(self):
        um, am = trajectory("у м"), trajectory("а м")
        self.assertGreater(um[8, ROUND] - am[8, ROUND], .4)
        self.assertLess(abs(um[-1, ROUND] - am[-1, ROUND]), .02)

    def test_same_phone_can_reverse_lip_motion(self):
        # Same /m/ and timing. Swap only the surrounding vowels.
        amu = trajectory("а м у")[8:16]
        uma = trajectory("у м а")[8:16]
        for middle in (amu, uma):
            self.assertGreater(middle[3, SEAL], .98)
        self.assertGreater(amu[-1, ROUND] - amu[0, ROUND], .5)
        self.assertGreater(uma[0, ROUND] - uma[-1, ROUND], .5)
        self.assertGreater(amu[0, FRONT] - uma[0, FRONT], .1)
        self.assertGreater(uma[-1, FRONT] - amu[-1, FRONT], .1)

    def test_pause_blocks_both_directions(self):
        torch.testing.assert_close(trajectory("м . а", 2)[:2], trajectory("м . у", 2)[:2])
        torch.testing.assert_close(trajectory("а . м", 2)[-2:], trajectory("у . м", 2)[-2:])

    def test_softness(self):
        self.assertGreater(trajectory("м'")[4, FRONT], trajectory("м")[4, FRONT])

    def test_context_and_explicit_stress(self):
        phrase = parse("з а́ м о к | з а м о к | в .")
        values = torch.zeros(12)
        values[3] = values[8] = 9
        stress = accents(phrase, values)
        self.assertEqual(stress[1], 1)
        self.assertGreater(stress[8], .99)
        self.assertAlmostEqual(stress.sum().item(), 2., places=5)
        for bad in ("", "а́ а́", "м́", "unknown", "а " * 257):
            with self.assertRaises(ValueError):
                parse(bad)


class NetworkTests(unittest.TestCase):
    def setUp(self):
        self.net = Acoustic(speakers=2, context=32, width=32, depth=1).eval()
        self.phrase = parse("з а м о к .")
        self.lengths = torch.tensor([2, 4, 3, 5, 2, 2])

    def test_full_path_gradients_without_any_optimizer(self):
        out = self.net(self.phrase, durations=self.lengths)
        self.assertEqual(out.mel.shape, (18, MELS))
        self.assertTrue(((out.trajectory >= -1e-6) & (out.trajectory <= 1.000001)).all())
        vocoder = Vocoder(32)
        wave = vocoder(out.mel)
        self.assertEqual(wave.shape, (18 * HOP,))
        (wave.square().mean() + out.log_duration.square().mean()).backward()
        for module in (self.net.language, self.net.stress, self.net.adjust,
                       self.net.timing, self.net.contour, vocoder):
            grads = [p.grad for p in module.parameters()]
            self.assertTrue(all(g is not None and g.isfinite().all() for g in grads))
            self.assertGreater(sum(g.abs().sum().item() for g in grads), 0)

    def test_rate_pitch_and_speaker(self):
        a = self.net(self.phrase, rate=.75)
        b = self.net(self.phrase, rate=1.5)
        self.assertGreater(a.durations.sum(), b.durations.sum())
        shifted = self.net(self.phrase, durations=a.durations, semitones=3)
        torch.testing.assert_close(shifted.prosody[:, 0], a.prosody[:, 0] + .25)
        other = self.net(self.phrase, speaker=1, durations=a.durations)
        self.assertFalse(torch.allclose(other.mel, a.mel))
        torch.testing.assert_close(other.stress, a.stress)

    def test_invalid_alignment(self):
        for d in (self.lengths.float(), self.lengths[:2], self.lengths * 0, self.lengths * 100):
            with self.assertRaises(ValueError):
                self.net(self.phrase, durations=d)


class PackageTests(unittest.TestCase):
    def test_release_metadata(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            args = root, "0.1.0", "test/tts", "1" * 40
            for name in FILES:
                (root / name).write_bytes(b"fixture")
            (root / "config.json").write_text('{"sample_rate":24000,"hop":240,"mels":80}')
            (root / "private.wav").write_bytes(b"not published")
            result = manifest(*args)
            self.assertEqual([x["name"] for x in result["files"]], list(FILES))
            self.assertEqual(result["files"][0]["sha256"], hashlib.sha256(b"fixture").hexdigest())
            with self.assertRaises(ValueError):
                manifest(*args[:3], "main")
            (root / FILES[0]).write_bytes(b"version https://git-lfs.github.com/spec/v1")
            with self.assertRaises(ValueError):
                manifest(*args)


if __name__ == "__main__":
    unittest.main()
