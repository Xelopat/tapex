"""Tapex TTS research model. No pretrained components. One acoustic chunk at a time, optionally sharing paragraph memory."""
import math
from dataclasses import dataclass

import torch
from torch import Tensor, nn
from torch.nn import functional as F

from paragraph import Memory, Paragraph
from articulation import AXES, PHONES, VOWELS, Motion, Phrase, parse

SAMPLE_RATE = 24000
HOP = 240
MELS = 80
MAX_FRAMES = 1500


def encoder(width, depth):
    # Construct every block independently to avoid identical initial weights.
    return nn.Sequential(*(nn.TransformerEncoderLayer(
        width, 8, 3 * width, dropout=.1, activation="gelu",
        batch_first=True, norm_first=True) for _ in range(depth)), nn.LayerNorm(width))


def accents(phrase, logits):
    """Compare vowel candidates only within their own word. Keep raw logits for loss."""
    vowels = phrase.ids < len(VOWELS)
    same = phrase.words[:, None] == phrase.words[None, :]
    candidates = same & vowels[None, :]
    scores = logits.float().expand_as(same).masked_fill(~candidates, -1e9)
    # The diagonal gives each vowel's probability in its own word.
    predicted = scores.softmax(-1).diagonal() * vowels
    forced = (same & phrase.explicit[None, :]).any(-1)
    return torch.where(forced, phrase.explicit.float(), predicted)


class TemporalBlock(nn.Module):
    def __init__(self, width, dilation):
        super().__init__()
        self.norm = nn.LayerNorm(width)
        self.gate = nn.Conv1d(width, 2 * width, 3, padding=dilation, dilation=dilation)
        self.project = nn.Conv1d(width, width, 1)

    def forward(self, x):
        y = self.norm(x).transpose(0, 1)
        return x + self.project(F.glu(self.gate(y), dim=0)).transpose(0, 1)


@dataclass
class AcousticOutput:
    mel: Tensor
    log_duration: Tensor
    durations: Tensor
    stress_logits: Tensor
    stress: Tensor
    trajectory: Tensor
    prosody: Tensor


class Acoustic(nn.Module):
    def __init__(self, speakers=1, context=256, width=384, depth=6):
        super().__init__()
        self.motion = Motion()
        self.symbol = nn.Embedding(len(PHONES), context)
        self.boundary = nn.Embedding(2, context)
        self.position = nn.Embedding(256, context)
        self.language = encoder(context, depth)
        self.paragraph = Paragraph(context)
        self.stress = nn.Linear(context, 1)
        self.speaker = nn.Embedding(speakers, 64)
        self.phone_in = nn.Linear(context + 64 + 2, width)
        self.phones = encoder(width, depth)
        self.timing = nn.Linear(width, 1)
        self.adjust = nn.Linear(width, 2 * AXES)
        self.contour = nn.Sequential(nn.Linear(width + 2, width), nn.SiLU(),
                                     nn.Linear(width, 3))
        self.frames = nn.Linear(width + AXES * 2 + 3 + 2, width)
        self.decoder = nn.Sequential(*(TemporalBlock(width, 2 ** (i % 5))
                                       for i in range(2 * depth)),
                                     nn.LayerNorm(width), nn.Linear(width, MELS))

    def read_paragraph(self, texts, phrases, **controls):
        """Yield one AcousticOutput per aligned text/phone fragment in reading order."""
        if len(texts) != len(phrases):
            raise ValueError("Expected one phonetic phrase per text fragment")
        memory = self.paragraph.encode(texts)
        for index, phrase in enumerate(phrases):
            yield self(phrase, memory=memory, focus=index, **controls)

    def forward(self, phrase: Phrase, speaker=0, durations=None, rate=1.,
                semitones=0., expression=1., *, memory: Memory | None = None, focus=0) -> AcousticOutput:
        ids = phrase.ids
        if not (.5 <= rate <= 2 and -12 <= semitones <= 12 and 0 <= expression <= 2):
            raise ValueError("Controls outside supported range")
        n = ids.numel()
        pos = torch.arange(n, device=ids.device)
        starts = F.pad(phrase.words[1:] != phrase.words[:-1], (1, 0), value=True)
        h = self.language(self.symbol(ids) + self.position(pos) + self.boundary(starts.long()))
        if memory is not None:
            h = self.paragraph(h, memory, focus)
        elif focus:
            raise ValueError("Missing paragraph memory")
        logits = self.stress(h).squeeze(-1)
        stress = accents(phrase, logits)
        voice = self.speaker(torch.full_like(ids, speaker))
        x = self.phones(self.phone_in(torch.cat(
            (h, voice, stress[:, None], starts[:, None].float()), dim=-1)))
        # Predict log frames around a 70 ms prior. Training uses aligned lengths.
        log_duration = self.timing(x).squeeze(-1).float() + math.log(7)
        if durations is None:
            durations = (log_duration.clamp(-2, 5).exp() / rate).round().clamp(1, 100).long()
        if (durations.shape != ids.shape or durations.dtype != torch.long
                or durations.device != ids.device or (durations < 1).any()
                or (durations > MAX_FRAMES).any() or durations.sum() > MAX_FRAMES):
            raise ValueError("Use positive frame counts and split phrases longer than 15 s")
        frame = torch.repeat_interleave(pos, durations)
        motion = self.motion(ids, frame, self.adjust(x))
        velocity = F.pad(motion.diff(dim=0), (0, 0, 1, 0))
        starts_at = durations.cumsum(0) - durations
        phase = (torch.arange(len(frame), device=ids.device) - starts_at[frame] + .5) / durations[frame]
        local = torch.stack((phase, (phase * math.pi).sin()), dim=-1)
        pitch, energy, voiced = self.contour(torch.cat((x[frame], local), -1)).unbind(-1)
        # Pitch is log2 Hz relative to 160 Hz. Energy is normalized.
        prosody = torch.stack((pitch * expression + semitones / 12,
                               energy * expression, voiced.sigmoid()), dim=-1)
        features = torch.cat((x[frame], motion, velocity, prosody, local), -1)
        mel = self.decoder(self.frames(features))
        return AcousticOutput(mel, log_duration, durations, logits, stress, motion, prosody)


class WaveStage(nn.Module):
    def __init__(self, channels, stride):
        super().__init__()
        out = channels // 2
        # Exact integer expansion for both odd and even strides.
        self.up = nn.ConvTranspose1d(channels, out, 2 * stride + stride % 2,
                                     stride, padding=(stride + 1) // 2)
        self.refine = nn.ModuleList(nn.Sequential(
            nn.SiLU(), nn.Conv1d(out, out, 5, padding=2 * d, dilation=d),
            nn.SiLU(), nn.Conv1d(out, out, 1)) for d in (1, 3, 7))

    def forward(self, x):
        x = self.up(F.silu(x))
        for layer in self.refine:
            x = x + layer(x)
        return x


class Vocoder(nn.Module):
    def __init__(self, channels=512):
        super().__init__()
        self.network = nn.Sequential(
            nn.Conv1d(MELS, channels, 7, padding=3),
            *(WaveStage(channels // (2 ** i), s) for i, s in enumerate((5, 4, 4, 3))),
            nn.SiLU(), nn.Conv1d(channels // 16, 1, 7, padding=3), nn.Tanh())

    def forward(self, mel):
        return self.network(mel.transpose(0, 1)).squeeze(0)


if __name__ == "__main__":
    torch.manual_seed(7)
    torch.set_num_threads(2)
    acoustic, vocoder = Acoustic().eval(), Vocoder().eval()
    total = 0
    for name, net in (("acoustic", acoustic), ("vocoder", vocoder)):
        count = sum(p.numel() for p in net.parameters())
        total += count
        print(f"{name}: {count:,}")
    print(f"total: {total:,}, FP32: {total * 4 / 1e6:.2f} MB, FP16: {total * 2 / 1e6:.2f} MB")
    with torch.inference_mode():
        out = acoustic(parse("м у́ ."), durations=torch.tensor([8, 12, 4]))
        wave = vocoder(out.mel)
        assert torch.isfinite(wave).all() and wave.shape == (24 * HOP,)
        print("Random weights, tensor check only:", out.mel.shape, wave.shape)
