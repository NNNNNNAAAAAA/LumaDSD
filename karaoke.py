"""Luma SMB karaoke worker. See KARAOKE.md. Only use a trusted shared music folder."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import time
import uuid

os.environ["OPENBLAS_NUM_THREADS"] = "1"
os.environ["OMP_NUM_THREADS"] = "2"
import numpy as np
from scipy.fft import rfft, irfft
import psutil

MODEL = {"xml": "1557f96f11cf1667beca60679926bf43b393d3ff71eb4b9a625c6a07bc23f4a4",
         "bin": "74c4e1ebd68b648ea5a2aabefb65d5c3ba805658037fc97a37b84ce9c72f4eb1"}
FORMATS = dict(flac="flac", wav="wav", mp3="mp3", ape="ape", tak="tak", wv="wv",
               dsf="dsf", dff="iff", ogg="ogg", opus="ogg", aiff="aiff", aif="aiff",
               m4a="mov", aac="aac", wma="asf", tta="tta")
JOB = re.compile(r"([0-9a-f]{64})-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\.job")
RATE = 44100
N = 343980
STEP = N * 3 // 4
WINDOW = np.hanning(4097)[:-1].astype("f")
WEIGHT = np.minimum(np.arange(1, N+1), np.arange(N, 0, -1)).astype("f")


def checked(path):
    info = path.lstat()
    if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 1024:
        raise ValueError("Links and reparse points are not allowed")
    return path


def resolve_song(root, relative):
    path = root
    for part in relative.split("/"):
        if (not part or part.startswith(".") or part.endswith((" ", ".")) or
                re.search(r'[\\:\x00-\x1f?#%]', part) or Path(part).is_reserved()):
            raise ValueError("Invalid path")
        path = checked(path / part)
    if (path.suffix.lower()[1:] not in FORMATS or not path.is_file() or
            not path.resolve(strict=True).is_relative_to(root)):
        raise ValueError("Expected audio within music root")
    return path


def fingerprint(path, relative):
    size = path.stat().st_size
    digest = hashlib.sha256(f"{relative}\n{size}\n".encode())
    with path.open("rb") as f:
        for pos in (0, max(0, size-16384)):
            f.seek(pos)
            digest.update(f.read(16384))
    return digest.hexdigest()


def normalize(x):
    avg, std = x.mean(), x.std(ddof=1)
    return (x-avg)/(std+1.e-5), avg, std


def separate(req, audio):
    # Intel HTDemucs v4 uses a time branch and a normalized complex STFT.
    pad = np.pad(audio, ((0, 0), (1536, 1620)), mode="reflect")
    frames = np.lib.stride_tricks.sliding_window_view(pad, 4096, axis=-1)[:, ::1024]
    bins = rfft(frames*WINDOW, norm="ortho")[:, :, :2048].transpose(0, 2, 1)
    spec = np.stack([bins.real, bins.imag], axis=1).reshape(1, 4, 2048, 336)
    sx, av, sd = normalize(spec)
    tx, am, st = normalize(audio[None])
    result = req.infer({"x": np.ascontiguousarray(sx), "xt": np.ascontiguousarray(tx)},
                       share_inputs=True, share_outputs=True)
    pair = result["x_out"][0, 12:].reshape(2, 2, 2048, 336)*sd+av
    z = (pair[:, 0]+1j*pair[:, 1]).transpose(0, 2, 1)
    frames = irfft(z, n=4096, norm="ortho")*WINDOW
    signal = np.zeros((2, 339*1024), "f")
    for j in range(4):
        signal[:, j*1024:(j+336)*1024] += frames[:, :, 1024*j:1024*(j+1)].reshape(2, -1)
    voice = signal[:, 1536:1536+N]/1.5 + result["xt_out"][0, 6:]*st + am
    if not np.isfinite(voice).all():
        raise ValueError("Invalid model result")
    return voice


def render(req, raw, backing):
    length = raw.stat().st_size//8
    if not RATE <= length <= RATE*900:
        raise ValueError("Invalid duration")

    def read(pos, count):
        return np.fromfile(raw, dtype="<f4", count=count*2, offset=pos*8).reshape(-1, 2).T

    total = squares = 0.
    for pos in range(0, length, N):
        mono = read(pos, min(N, length-pos)).mean(axis=0).astype("d")
        total += mono.sum()
        squares += mono@mono
    avg = np.float32(total/length)
    std = np.float32(max(1.e-6, np.sqrt(max(0, squares-total*total/length)/(length-1))))
    peak = 0.
    prev = np.zeros((2, N-STEP), "f")
    weights = np.zeros(N-STEP, "f")
    with backing.open("wb") as dst:
        for pos in range(0, length, STEP):
            if psutil.virtual_memory().available < 430*1024**2:
                raise MemoryError("Not enough available RAM")
            count = min(N, length-pos)
            pad = (N-count)//2
            left = max(0, pad-pos)
            x = read(max(0, pos-pad), N-left)
            x = np.pad(x, ((0, 0), (left, N-left-x.shape[1])))
            y = separate(req, (x-avg)/std)[:, pad:pad+count]*WEIGHT[:count]
            w = WEIGHT[:count].copy()
            overlap = min(count, N-STEP)
            y[:, :overlap] += prev[:, :overlap]
            w[:overlap] += weights[:overlap]
            prev, weights = y[:, STEP:].copy(), w[STEP:].copy()
            music = x[:, pad:pad+min(count, STEP)]-((y[:, :STEP]/w[:STEP])*std+avg)
            peak = max(peak, float(abs(music).max()))
            dst.write(music.T.tobytes())
    return min(1., .98/max(peak, 1.e-6))


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-xerror", *args],
                   check=True, timeout=360, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                   stderr=subprocess.DEVNULL, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))


class Worker:
    def __init__(self, root, model, device):
        self.root = root.resolve(strict=True)
        self.model = model.resolve(strict=True)
        self.device = device
        self.req = None
        self.last = 0.
        self.home = self.root/".luma-karaoke"
        self.inbox = self.home/"requests"
        self.cache = self.home/"audio"
        for folder in (self.home, self.inbox, self.cache):
            folder.mkdir(exist_ok=True)
            checked(folder)
        marker = self.home/"v1"
        if not marker.exists():
            with marker.open("xb") as f:
                f.write(b"Luma karaoke 1\n")

    def load(self):
        if self.req is not None:
            return self.req
        import openvino as ov
        for ext, digest in MODEL.items():
            with (self.model/("htdemucs_fwd."+ext)).open("rb") as f:
                if hashlib.file_digest(f, "sha256").hexdigest() != digest:
                    raise ValueError("Wrong model checksum")
        core = ov.Core()
        device = self.device
        if device == "auto":
            device = "GPU" if "GPU" in core.available_devices else "CPU"
        props = {"PERFORMANCE_HINT": "LATENCY"}
        if device == "CPU":
            props["INFERENCE_NUM_THREADS"] = 4
        try:
            compiled = core.compile_model(str(self.model/"htdemucs_fwd.xml"), device, props)
        except RuntimeError:
            if device != "GPU" or self.device != "auto":
                raise
            compiled = core.compile_model(str(self.model/"htdemucs_fwd.xml"), "CPU",
                                          {"INFERENCE_NUM_THREADS": 4, "PERFORMANCE_HINT": "LATENCY"})
        self.req = compiled.create_infer_request()
        return self.req

    def generate(self, source, relative, key, output):
        if shutil.disk_usage(self.cache).free < 2*1024**3:
            raise OSError("Low disk space")
        with tempfile.TemporaryDirectory(prefix="luma-") as work:
            raw, music = Path(work)/"input.raw", Path(work)/"music.raw"
            if shutil.disk_usage(work).free < 2*1024**3:
                raise OSError("Low temporary space")
            fmt = FORMATS[source.suffix.lower()[1:]]
            ffmpeg("-protocol_whitelist", "file", "-f", fmt, "-i", str(source), "-map", "0:a:0",
                   "-t", "901", "-ac", "2", "-ar", str(RATE), "-f", "f32le", str(raw))
            gain = render(self.load(), raw, music)
            final = Path(work)/"music.flac"
            ffmpeg("-f", "f32le", "-ar", str(RATE), "-ac", "2", "-i", str(music),
                   "-af", f"volume={gain:.10f}", "-c:a", "flac", "-sample_fmt", "s32",
                   "-bits_per_raw_sample", "24", str(final))
            if fingerprint(resolve_song(self.root, relative), relative) != key:
                raise ValueError("Source changed")
            checked(self.home)
            checked(self.cache)
            if self.cache.resolve() != self.cache:
                raise ValueError("Invalid cache")
            part = self.cache/(uuid.uuid4().hex+".part")
            try:
                with part.open("xb") as dst, final.open("rb") as src:
                    shutil.copyfileobj(src, dst)
                os.replace(part, output)
            finally:
                part.unlink(missing_ok=True)

    def process(self, job):
        match = JOB.fullmatch(job.name)
        if not match:
            return
        try:
            if not checked(job).is_file() or job.stat().st_size > 4096:
                raise ValueError("Invalid job")
            with job.open("rb") as f:
                relative = f.read(4097).decode()
            source = resolve_song(self.root, relative)
            key = fingerprint(source, relative)
            if key != match[1]:
                raise ValueError("Invalid key")
            output = self.cache/(key+".flac")
            if not output.exists():
                self.generate(source, relative, key, output)
            job.unlink()
        except Exception as exc:
            self.req = None
            if job.is_file():
                # Drop the request path even on failure.
                job.with_suffix(".failed").touch(exist_ok=False)
                job.unlink()
            print("Job failed", type(exc).__name__)
        finally:
            self.last = time.monotonic()

    def poll(self):
        for folder in (self.home, self.inbox, self.cache):
            checked(folder)
        if self.req is not None and time.monotonic()-self.last > 180:
            self.req = None
        for job in self.inbox.glob("*.job"):
            if JOB.fullmatch(job.name):
                self.process(job)
                return True
        return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--device", choices=["auto", "GPU", "CPU"], default="auto")
    parser.add_argument("--once", action="store_true")
    args = parser.parse_args()
    if not shutil.which("ffmpeg"):
        raise SystemExit("Install FFmpeg first")
    if os.name == "nt":
        psutil.Process().nice(psutil.BELOW_NORMAL_PRIORITY_CLASS)
    else:
        os.nice(10)
    while not args.root.is_dir() and not args.once:
        time.sleep(10)
    worker = Worker(args.root, args.model, args.device)
    while True:
        try:
            active = worker.poll()
        except OSError:
            if args.once:
                raise
            active = False
        if args.once:
            return
        time.sleep(.2 if active else 2)


if __name__ == "__main__":
    main()
