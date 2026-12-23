"""Exercise both networks on GPU with dummy inputs, no optimizer or recording."""
import torch
from articulation import parse
from features import features
from train import build, clip_loss


def check(device):
    torch.manual_seed(1)
    phrase = "м а́ | м у́ ."
    parse(phrase)
    record = dict(phones=phrase, durations=[], context=("Раз.", "Ма му.", "Три."), focus=1)
    wave = torch.randn(24000) * .04
    mel, prosody = features(wave)
    item = wave, mel.to(device), prosody.to(device)
    for stage in ("acoustic", "vocoder"):
        net = build(stage, 4).to(device)
        loss = clip_loss(net, item, record, 0, False, None)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(net.parameters(), 1., error_if_nonfinite=True)
        print(stage, "forward/backward OK", float(loss.detach()))
        del net, loss


if __name__ == "__main__":
    if not torch.cuda.is_available():
        raise SystemExit("CUDA is unavailable")
    print(torch.__version__, torch.version.cuda, torch.cuda.get_device_name())
    check("cuda")
    print("Probe peak MiB", torch.cuda.max_memory_allocated() // 2**20)
