"""Frame-aligned features and monotonic alignment from random initialization."""
import math

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

from articulation import PHONES
from model import SAMPLE_RATE, HOP, MELS


def mel_filter():
    freqs = torch.linspace(0, SAMPLE_RATE / 2, 513)
    hz = 700 * (torch.exp(torch.linspace(0, math.log1p(SAMPLE_RATE / 1400), MELS + 2)) - 1)
    left, center, right = (v[:, None] for v in (hz[:-2], hz[1:-1], hz[2:]))
    return torch.minimum((freqs - left) / (center - left),
                         (right - freqs) / (right - center)).clamp_min(0)


FILTER = mel_filter()


def features(y):
    # Input on CPU. One centered window per 10 ms, including the final frame.
    frames = F.pad(y, (360, 360)).unfold(0, 960, HOP)
    window = frames * torch.hann_window(960)
    spectrum = torch.fft.rfft(window, n=1024).abs()
    mel = (spectrum @ FILTER.T).clamp_min(1e-5).log()
    rms = frames.square().mean(1).sqrt()
    energy = (rms.clamp_min(1e-5).log() + 3) / 2
    # Normalized autocorrelation. Prefer an early strong local maximum.
    centered = frames - frames.mean(1, keepdim=True)
    ac = torch.fft.irfft(torch.fft.rfft(centered, n=2048).abs().square())[:, :402]
    sums = F.pad(centered.square().cumsum(1), (1, 0))
    lags = torch.arange(402)
    denom = sums[:, 960 - lags] * (sums[:, -1:] - sums[:, lags])
    corr = ac / denom.clamp_min(1e-9).sqrt()
    band = corr[:, 48:401]
    peaks = (band > corr[:, 47:400]) & (band >= corr[:, 49:402])
    strongest = band.masked_fill(~peaks, -1).amax(1)
    valid = peaks & (band >= strongest[:, None] * .92)
    lag = valid.long().argmax(1) + 48
    voiced = (strongest > .55) & (rms > .005)
    pitch = torch.where(voiced, torch.log2((SAMPLE_RATE / 160) / lag), 0.)
    return mel, torch.stack((pitch, energy, voiced.float()), dim=1)


class Aligner(nn.Module):
    """Frame-to-position scores. Every phone must occupy at least one frame."""

    def __init__(self):
        super().__init__()
        self.phone = nn.Embedding(len(PHONES), 96)
        self.context = nn.Conv1d(96, 96, 3, padding=1)
        self.sound = nn.Sequential(nn.Linear(MELS, 128), nn.SiLU(), nn.Linear(128, 96))

    def forward(self, ids, mel):
        h = self.phone(ids)
        h = h + self.context(h.T).T
        logits = self.sound(mel) @ h.T / math.sqrt(h.size(1))
        t, n = logits.shape
        # A soft diagonal prior stabilizes alignment initially.
        d = ((torch.arange(t, device=ids.device)[:, None] + .5) / t
             - (torch.arange(n, device=ids.device)[None, :] + .5) / n)
        return F.log_softmax(logits - 30 * d.square(), dim=-1)


def alignment_loss(scores):
    # Unique position labels, even for repeated phones. Suppress the blank.
    t, n = scores.shape
    log_probs = F.pad(scores, (1, 0), value=-1e4)
    labels = torch.arange(1, n + 1, device=scores.device)
    return F.ctc_loss(log_probs[:, None], labels, [t], [n], reduction="sum") / t


def best_path(scores):
    """Viterbi with stay/advance transitions and fixed endpoints, O(T*N)."""
    matrix = scores.detach().float().cpu().numpy()
    t, n = matrix.shape
    if not 0 < n <= t or not np.isfinite(matrix).all():
        raise ValueError("Invalid alignment matrix")
    paths = np.zeros((t, n), dtype=bool)
    prev = np.full(n, -np.inf)
    prev[0] = matrix[0, 0]
    for i in range(1, t):
        paths[i, 1:] = prev[:-1] > prev[1:]
        prev[1:] = np.maximum(prev[:-1], prev[1:])
        prev += matrix[i]
    counts = [0] * n
    j = n - 1
    for i in range(t - 1, -1, -1):
        counts[j] += 1
        if paths[i, j]:
            j -= 1
    return torch.tensor(counts, device=scores.device)


def spectral_loss(wave, reference):
    losses = []
    for fft in (512, 1024, 2048):
        win = torch.hann_window(fft, device=wave.device)
        mags = torch.stft(torch.stack((wave, reference)).float(), fft, fft // 4,
                          window=win, return_complex=True).abs().clamp_min(1e-5)
        a, b = mags.unbind()
        losses.append(F.l1_loss(a.log(), b.log()) + (a-b).norm() / b.norm().clamp_min(1e-4))
    return torch.stack(losses).mean()
