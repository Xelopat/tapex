"""Russian phone gestures, in dimensionless task coordinates. One row per 10 ms."""
from dataclasses import dataclass

import torch
from torch import Tensor, nn

VOWELS = "аэиыоу"
SOFT = "бвгдзклмнпрстфх"
PAUSES = ",.?!"
PHONES = tuple(VOWELS + "бвгджзйклмнпрстфхцчшщ") + tuple(c + "'" for c in SOFT) + tuple(PAUSES)
INDEX = {p: i for i, p in enumerate(PHONES)}
JAW, SEAL, ROUND, TIP, FRONT, HEIGHT, NASAL = range(7)
AXES = 7


@dataclass
class Phrase:
    ids: Tensor
    words: Tensor
    explicit: Tensor


def parse(score: str, device="cpu") -> Phrase:
    """Manually phonemized input, e.g. м а́ | м у .  A pause starts a new word."""
    ids, words, explicit = [], [], []
    word, last_stress = 0, -1
    for symbol in score.split():
        if symbol == "|":
            word += 1
            continue
        marked = symbol.endswith("\u0301")
        phone = symbol.removesuffix("\u0301")
        if phone not in INDEX:
            raise ValueError(f"Unknown phone {symbol!r}")
        if marked:
            if phone not in VOWELS or word == last_stress:
                raise ValueError("Expected one stress mark on a vowel per word")
            last_stress = word
        ids.append(INDEX[phone])
        words.append(word)
        explicit.append(marked)
        if phone in PAUSES:
            word += 1
    if not ids or len(ids) > 256:
        raise ValueError("Use 1..256 phones per phrase")
    return Phrase(*(torch.tensor(x, device=device) for x in (ids, words, explicit)))


def gesture(phone):
    # Opening, lip seal, rounding, tongue tip constriction, tongue body
    # frontness and height, velum opening. Priors are hypotheses to test.
    vowel = {"а": (.95, .04, .45, .16), "э": (.61, .04, .84, .51),
             "и": (.26, .02, .97, .94), "ы": (.30, .05, .43, .87),
             "о": (.60, .76, .23, .49), "у": (.22, .97, .10, .93)}
    if phone in PAUSES:
        return [.18, 0, 0, 0, .5, .45, 0], [1.] * AXES
    if phone in vowel:
        jaw, rounding, front, height = vowel[phone]
        return [jaw, 0, rounding, 0, front, height, 0], [1, .7, 1, .4, 1, 1, .6]

    c = phone[0]
    target = [.28, 0, .08, .1, .52, .48, 0]
    strength = [.25, .6, .12, .25, .18, .18, .6]
    if c in "мбп":
        target[SEAL], strength[SEAL] = 1, 5
    if c in "вф":
        target[SEAL], strength[SEAL] = .63, 2
    if c in "мн":
        target[NASAL], strength[NASAL] = 1, 3
    if c in "тднлрсзцчжшщ":
        target[TIP], strength[TIP] = (1 if c in "тднцч" else .76), 3
    if c in "кгх":
        target[FRONT:HEIGHT+1] = [.13, .86 if c == "х" else 1]
        strength[FRONT:HEIGHT+1] = [2, 3]
    if c in "шжчщ":
        target[ROUND], strength[ROUND] = .43, .6
    if phone.endswith("'") or c in "йчщ":
        target[FRONT:HEIGHT+1] = [.88, .91]
        strength[FRONT:HEIGHT+1] = [1.5, 2]
    return target, strength


class Motion(nn.Module):
    """Dominance-weighted overlap followed by a critically damped response."""

    def __init__(self):
        super().__init__()
        targets, strengths = zip(*(gesture(p) for p in PHONES))
        self.register_buffer("targets", torch.tensor(targets))
        self.register_buffer("strengths", torch.tensor(strengths))
        self.register_buffer("pause", torch.tensor([p in PAUSES for p in PHONES]))
        # Signed offsets of source frames relative to the output frame.
        offsets = torch.arange(-10, 9)
        self.register_buffer("offsets", offsets)
        lead = torch.tensor([2., .45, 3., .7, 1.8, 1.6, 1.8])
        lag = torch.tensor([1., .4, 1., .5, 1., 1., 1.])
        dt = offsets[:, None]
        width = torch.where(dt > 0, lead, lag)
        self.register_buffer("overlap", torch.exp(-.5 * (dt / width).square()))
        # Integrate the impulse response of x'' + 2 w x' + w² x = w² target
        # over each preceding frame. w is in inverse seconds.
        w = torch.tensor([75., 210., 105., 190., 99., 110., 90.])
        t = -dt * .01
        step = lambda s: 1 - (1 + w * s) * torch.exp(-w * s)
        kernel = step((t + .01).clamp_min(0)) - step(t.clamp_min(0))
        self.register_buffer("response", kernel)

    def forward(self, ids: Tensor, frames: Tensor, correction: Tensor) -> Tensor:
        """frames maps time to phone index. correction has shape [phones, 2*axes]."""
        delta, gain = correction.float().tanh().chunk(2, dim=-1)
        pause = self.pause[ids]
        # The network can refine targets but cannot remove a required lip seal.
        base = self.targets[ids]
        lock = pause[:, None] | ((base[:, SEAL:SEAL+1] == 1) &
                                 (torch.arange(AXES, device=ids.device) == SEAL))
        targets = torch.where(lock, base, (base + .12 * delta).clamp(0, 1))
        strength = self.strengths[ids] * (1 + .4 * gain)

        silent = pause[frames]
        segment = silent.long().cumsum(0) * 2 - silent.long()
        idx = torch.arange(frames.numel(), device=ids.device)[:, None] + self.offsets
        pos = idx.clamp(0, frames.numel() - 1)
        valid = (idx == pos) & (segment[pos] == segment[:, None])

        def blend(values, weights):
            w = weights * valid.unsqueeze(-1)
            return (w * values[pos]).sum(1) / w.sum(1).clamp_min(1e-8)

        goal = blend(targets[frames], self.overlap * strength[frames[pos]])
        return blend(goal, self.response)
