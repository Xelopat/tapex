"""Text-only paragraph memory shared by all acoustic chunks of a paragraph."""
from dataclasses import dataclass
import re
import unicodedata

import torch
from torch import nn, Tensor

# Reserve 0 for padding and 1 for unknown punctuation. No speaker or audio features.
ALPHABET = "абвгдеёжзийклмнопрстуфхцчшщъыьэюяabcdefghijklmnopqrstuvwxyz0123456789.,!?…:;—–-«»()'\""
LETTERS = {c: i + 2 for i, c in enumerate(ALPHABET)}
TOKEN = re.compile(r"\w{1,32}|[^\w\s]", re.UNICODE)


def unmarked(text):
    return " ".join(unicodedata.normalize("NFC", text.replace("\u0301", "")).lower().split())


@dataclass(frozen=True)
class Memory:
    words: Tensor
    owners: Tensor
    size: int


class Paragraph(nn.Module):
    """Character CNN, ordered bidirectional word encoder, then phone-to-word attention."""

    def __init__(self, width):
        super().__init__()
        self.characters = nn.Embedding(len(LETTERS) + 2, 48, padding_idx=0)
        self.spelling = nn.Conv1d(48, 96, 3, padding=1)
        self.boundaries = nn.Embedding(4, 96)
        self.sequence = nn.GRU(96, width // 2, bidirectional=True)
        self.distance = nn.Embedding(11, width)
        self.location = nn.Linear(3, width)
        self.attend = nn.MultiheadAttention(width, 4, batch_first=True)
        self.norm = nn.LayerNorm(width)
        self.gate = nn.Linear(2 * width, width)

    def encode(self, parts):
        """One ordered sequence of text fragments. No per-paragraph truncation."""
        if isinstance(parts, str) or not parts:
            raise ValueError("Provide the ordered fragments of one paragraph")
        codes, owners, flags = [], [], []
        for i, text in enumerate(parts):
            tokens = TOKEN.findall(unmarked(text))
            if not tokens:
                raise ValueError("Empty paragraph fragment")
            for j, token in enumerate(tokens):
                codes.append([LETTERS.get(c, 1) for c in token])
                owners.append(i)
                flags.append(int(j == 0) + 2 * int(j == len(tokens) - 1))
        device = self.characters.weight.device
        longest = max(map(len, codes))
        letters = torch.tensor([w + [0] * (longest - len(w)) for w in codes], device=device)
        x = self.spelling(self.characters(letters).transpose(1, 2))
        words = x.masked_fill(letters[:, None] == 0, -torch.inf).amax(-1)
        words = words + self.boundaries(torch.tensor(flags, device=device))
        memory, _ = self.sequence(words)
        return Memory(memory, torch.tensor(owners, device=device), len(parts))

    def forward(self, phones, memory, focus):
        if not 0 <= focus < memory.size:
            raise ValueError("Invalid paragraph position")
        distance = (memory.owners - focus).clamp(-5, 5) + 5
        keys = memory.words + self.distance(distance)
        position = phones.new_tensor([focus == 0, focus == memory.size - 1,
                                      focus / max(memory.size - 1, 1)])
        attended, _ = self.attend(phones, keys, keys, need_weights=False)
        signal = self.norm(attended + self.location(position))
        amount = self.gate(torch.cat((phones, signal), dim=-1)).sigmoid()
        return phones + amount * signal
