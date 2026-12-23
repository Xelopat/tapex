from copy import deepcopy
import random
import re
from unittest.mock import patch
from pathlib import Path
import tempfile
import unittest

import torch

from articulation import parse
from corpus import HERE, connect_paragraphs, new_speaker, table
from features import Aligner
from listen import matched, paragraph_pairs
from model import Acoustic, Vocoder
from train import clip_loss


def setUpModule():
    torch.set_num_threads(2)
    torch.manual_seed(7)


class ParagraphTests(unittest.TestCase):
    def setUp(self):
        self.net = Acoustic(context=32, width=32, depth=1).eval()
        self.target = parse("з а м о к .")
        self.lengths = torch.tensor([4, 5, 6, 4, 5, 3])
        self.parts = ["С холма видны башни.", "Замок.", "Мы подошли ближе."]

    def render(self, parts, focus=1):
        memory = self.net.paragraph.encode(parts)
        return self.net(self.target, durations=self.lengths, memory=memory, focus=focus)

    def test_left_and_right_change_same_phrase(self):
        a = self.render(self.parts)
        for pos, alternative in [(0, "Дверь не открывается."), (2, "Ключ потерян.")]:
            parts = self.parts.copy()
            parts[pos] = alternative
            b = self.render(parts)
            for x, y in ((a.stress, b.stress), (a.prosody, b.prosody),
                         (a.log_duration, b.log_duration), (a.mel, b.mel)):
                self.assertFalse(torch.allclose(x, y))
            torch.testing.assert_close(b.durations, self.lengths)

    def test_marks_are_not_inputs_but_explicit_reading_still_wins(self):
        a = self.render(["За́мок.", "За́мок.", "Конец."])
        b = self.render(["Замо́к.", "Замо́к.", "Конец."])
        torch.testing.assert_close(a.stress, b.stress)
        memory = self.net.paragraph.encode(self.parts)
        forced = self.net(parse("з а м о́ к ."), memory=memory, focus=1)
        self.assertEqual(forced.stress[3], 1)
        self.assertEqual(forced.stress[1], 0)

    def test_whole_paragraph_and_order(self):
        parts = ["Вдали виднелось море."] + ["Шёл дождь."] * 38 + ["Замок."]
        a = self.render(parts, 39)
        parts[0] = "Вдалеке открыли дверь ключом."
        b = self.render(parts, 39)
        self.assertGreater((a.stress_logits - b.stress_logits).abs().max().item(), 1e-7)
        self.assertFalse(torch.allclose(self.render(self.parts).mel, self.render(self.parts[::-1]).mel))

    def test_encoded_once_and_isolated(self):
        module = self.net.paragraph
        standalone = self.net(self.target).mel
        with patch.object(module, "encode", wraps=module.encode) as encode:
            outputs = list(self.net.read_paragraph(self.parts, [self.target] * 3))
            self.assertEqual(encode.call_count, 1)
        self.assertEqual(len(outputs), 3)
        self.assertFalse(torch.allclose(outputs[0].log_duration, outputs[-1].log_duration))
        torch.testing.assert_close(standalone, self.net(self.target).mel)
        with self.assertRaises(ValueError):
            list(self.net.read_paragraph(self.parts, [self.target]))
        with self.assertRaises(ValueError):
            self.render(["word", "  "])
        with self.assertRaises(ValueError):
            self.render(self.parts, 3)

    def test_training_path_updates_context_gradients(self):
        nets = {"acoustic": self.net, "align": Aligner()}
        row = dict(phones="з а́ м о к .", context=self.parts, focus=1, durations=[])
        item = None, torch.randn(27, 80), torch.zeros(27, 3)
        clip_loss(nets, item, row, 0, False, None).backward()
        for parameter in self.net.paragraph.parameters():
            self.assertIsNotNone(parameter.grad)
            self.assertTrue(parameter.grad.isfinite().all())
            self.assertGreater(parameter.grad.abs().sum().item(), 0)


class ParagraphDataTests(unittest.TestCase):
    @staticmethod
    def rows():
        return [dict(row, speaker="a", phones="а .") for row in table(HERE / "paragraphs.tsv")]

    def test_sheets_and_holdouts(self):
        with tempfile.TemporaryDirectory() as tmp:
            new_speaker(Path(tmp), "a")
            rows = table(Path(tmp) / "a/sheet.tsv")
        for r in rows:
            r["speaker"] = "a"
            parse(r["phones"])
        splits = {}
        for r in rows:
            text = re.sub("[^а-я]", "", r["text"].lower().replace("ё", "е"))
            self.assertEqual(splits.setdefault(text, r["split"]), r["split"])
        rows.reverse()
        connect_paragraphs(rows)
        snippets = [r for r in rows if "context" in r]
        self.assertEqual(len(snippets), 38)
        self.assertEqual(len({r["paragraph"] for r in snippets}), 12)
        self.assertTrue(all("\u0301" not in p for r in snippets for p in r["context"]))
        by_id = {r["id"]: r for r in snippets}
        self.assertEqual(by_id["p022"]["context"][1], by_id["p025"]["context"][1])
        self.assertNotEqual(by_id["p022"]["context"], by_id["p025"]["context"])
        self.assertEqual(by_id["p022"]["focus"], 1)
        self.assertNotIn("context", next(r for r in rows if r["id"] == "001"))

    def test_no_invented_neighbors(self):
        rows = self.rows()[:3]
        for field, value in (("split", "dev"), ("part", "2"), ("part", "0"),
                             ("parts", "9"), ("speaker", "b"), ("group", "other")):
            invalid = deepcopy(rows)
            invalid[0][field] = value
            with self.assertRaises(ValueError):
                connect_paragraphs(invalid)
        with self.assertRaises(ValueError):
            connect_paragraphs(rows[:-1])

    @torch.inference_mode()
    def test_whole_paragraph_blind_comparison(self):
        rows = self.rows()
        connect_paragraphs(rows)
        tasks = matched(rows, ["a"], "dev")
        models = dict(acoustic=Acoustic(context=32, width=32, depth=1).eval(),
                      vocoder=Vocoder(32).eval())
        with tempfile.TemporaryDirectory() as tmp, patch("listen.save") as save:
            directory = Path(tmp)
            paragraph_pairs(tasks, models, directory, random.Random(1))
            self.assertEqual(save.call_count, 4)
            self.assertEqual(len(table(directory / "key.tsv")), 2)
            self.assertNotIn("with_context", table(directory / "ratings.tsv")[0])

    def test_listener_requires_shared_context(self):
        rows = self.rows()[:3]
        other = [dict(row, speaker="b") for row in rows]
        other[0]["text"] = "Другой текст."
        connect_paragraphs(rows + other)
        self.assertEqual(matched(rows + other, ["a", "b"], "train"), [])
