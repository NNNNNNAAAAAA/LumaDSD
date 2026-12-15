"""Make synthetic, seekable stress fixtures. No library files are read.

Run under Python 3 with ffmpeg/ffprobe on PATH. The DSF/DFF and FLAC contain
low-level test signals, so use a test sink or an emulator with audio disabled.
"""
from pathlib import Path
import argparse
import math
import struct
import subprocess
import json
import wave

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'local' / 'fixtures'
SECONDS = 96
LONG_SECONDS = 7320


def bits(*fields):
    value = count = 0
    for v, width in fields:
        assert 0 <= v < (1 << width)
        value |= v << count
        count += width
    return value.to_bytes((count + 7) // 8, 'little')


def with_crc(block):
    # TAK stores the CRC-24/OPENPGP register in little-endian byte order.
    crc = 0xb704ce
    for x in block:
        crc ^= x << 16
        for _ in range(8):
            crc = (crc << 1) ^ (0x1864cfb if crc & 0x800000 else 0)
    return block + crc.to_bytes(3, 'little')


def tak(path):
    """Fixed size stereo TAK frames. Choose a large residual width to exercise I/O."""
    samples = SECONDS * 48000
    assert samples % 4096 == 0
    info = bits((2,6), (0,4), (4,4), (samples,35), (0,3),
                (48000-6000,18), (8,5), (1,4), (0,1))
    # No predictors, one subframe per channel, 16 zero bits per residual.
    channel = ((0,1), (0,16), (0,2), (0,3), (0,1), (0,1), (29,6), (0,4095*16))
    payload = with_crc(bits(*channel, *channel, (0,4)))
    with path.open('xb') as f:
        f.write(b'tBaK\x01' + (len(info)+3).to_bytes(3,'little') + with_crc(info) + bytes(4))
        for i in range(samples // 4096):
            last = i == samples // 4096 - 1
            header = bits((0xa0ff,16), (3 if last else 2,3), (i,21))
            if last:
                header += bits((4095,14), (0,2))
            f.write(with_crc(header + info + b'\0'))
            f.write(payload)


def pdm(index):
    """One 10 ms period with a distinct marker frequency for each channel."""
    output = bytearray(3528)
    phase = 0
    for i in range(28224):
        phase += 32768 + round(128 * math.sin(2 * math.pi * (index+1) * i / 28224))
        if phase >= 65536:
            phase -= 65536
            output[i//8] |= 1 << (i % 8)
    return bytes(output)


def dsd(dsf, dff, seconds=SECONDS):
    channels = [pdm(i) for i in range(6)]
    per = 352800 * seconds
    block = 4096
    padded = (per + block-1) // block * block
    with dsf.open('xb') as f:
        f.write(struct.pack('<4sQQQ', b'DSD ', 28, 92 + padded*6, 0))
        f.write(struct.pack('<4sQIIIIIIQII', b'fmt ', 52, 1, 0, 7, 6, 2822400,
                            1, per*8, block, 0))
        f.write(struct.pack('<4sQ', b'data', 12+padded*6))
        for at in range(0, padded, block):
            for lane in channels:
                p = at % len(lane)
                f.write((lane*3)[p:p+min(block,per-at)].ljust(block,b'\0'))
    if dff is None:
        return
    # Interleave the same six lanes and change bit order to MSB first.
    rev = bytes(int(f'{b:08b}'[::-1], 2) for b in range(256))
    period = b''.join(map(bytes,zip(*channels))).translate(rev)
    def chunk(tag, data):
        return struct.pack('>4sQ', tag, len(data)) + data + bytes(len(data)%2)
    names = b'MLFTMRGTC   LFE LS  RS  '
    props = (b'SND ' + chunk(b'FS  ',struct.pack('>I',2822400))
             + chunk(b'CHNL',b'\0\x06'+names) + chunk(b'CMPR',b'DSD \x03DSD'))
    header = b'DSD ' + chunk(b'FVER',b'\x01\x05\0\0') + chunk(b'PROP',props)
    with dff.open('xb') as f:
        f.write(struct.pack('>4sQ', b'FRM8', len(header)+12+6*per))
        f.write(header + struct.pack('>4sQ',b'DSD ',6*per))
        for _ in range(seconds):
            f.write(period*100)


def positions():
    """Stereo frame markers used by the SMB seek and switch test."""
    for source in range(2):
        path=OUT/f'Position{source}.wav'
        with path.open('xb') as raw, wave.open(raw,'wb') as audio:
            audio.setparams((2,2,48000,0,'NONE','NONE'))
            for sec in range(20):
                block=bytearray(48000*4)
                for i in range(48000):
                    frame=sec*48000+i
                    value=((frame*73+(frame >> 12)*137+source*331)&32767)-16384
                    struct.pack_into('<hh',block,i*4,value,-value)
                audio.writeframesraw(block)


def endurance(path):
    """Write a single silent RIFF file with no large in-memory buffers."""
    path.parent.mkdir(parents=True,exist_ok=True)
    size=44100*4*LONG_SECONDS
    with path.open('xb') as f:
        f.write(struct.pack('<4sI4s4sIHHIIHH4sI', b'RIFF',size+36,b'WAVE',b'fmt ',16,
                            1,2,44100,44100*4,4,16,b'data',size))
        f.truncate(size+44)


def create():
    OUT.mkdir(exist_ok=True, parents=True)
    if any(OUT.iterdir()):
        raise SystemExit('Use an empty local/fixtures directory to avoid overwriting files.')
    tak(OUT/'Stereo.tak')
    positions()
    dsd(OUT/'Surround.dsf',OUT/'Surround.dff')
    with wave.open(str(OUT/'Silence.wav'),'wb') as f:
        f.setparams((2,2,44100,0,'NONE','NONE'))
        for _ in range(SECONDS):
            f.writeframesraw(bytes(44100*4))
    subprocess.run(['ffmpeg','-hide_banner','-v','error','-nostdin','-n','-f','lavfi',
                    '-i',f'anoisesrc=seed=49:amplitude=0.005:r=96000:d={SECONDS}',
                    '-ac','2','-sample_fmt','s32','-c:a','flac',OUT/'Chapters.flac'],check=True)
    (OUT/'Chapters.cue').write_bytes(('PERFORMER "测试"\nTITLE "分轨"\n'
         'FILE "Chapters.flac" WAVE\n'
         '  TRACK 01 AUDIO\n    TITLE "Start"\n    INDEX 01 00:00:00\n'
         '  TRACK 02 AUDIO\n    TITLE "Middle"\n    INDEX 01 00:12:25\n'
         '  TRACK 03 AUDIO\n    TITLE "End"\n    INDEX 01 01:24:50\n').encode('gb18030'))


def verify():
    for source in range(2):
        with wave.open(str(OUT/f'Position{source}.wav'),'rb') as audio:
            assert audio.getparams()[:4]==(2,2,48000,20*48000)
    for name, codec, channels in [('Stereo.tak','tak',2), ('Silence.wav','pcm_s16le',2),
                  ('Chapters.flac','flac',2), ('Surround.dsf','dsd_lsbf_planar',6),
                  ('Surround.dff','dsd_msbf',6)]:
        path = OUT/name
        info = subprocess.check_output(['ffprobe','-v','error','-show_streams','-of','json',path])
        stream = json.loads(info)['streams'][0]
        assert stream['codec_name']==codec and stream['channels']==channels, stream
        assert abs(float(stream['duration'])-SECONDS)<0.02, stream
        subprocess.run(['ffmpeg','-v','error','-xerror','-nostdin','-err_detect','crccheck+explode',
                        '-i',path,'-f','null','-'],check=True)
        print(name, codec, stream['sample_rate'], channels, stream['duration'], path.stat().st_size)


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check',action='store_true',help='Only verify existing test files')
    parser.add_argument('--endurance',action='store_true',help='Include a 122-minute silent WAV (1.29 GB)')
    args=parser.parse_args()
    if not args.check:
        create()
    if args.endurance:
        path=OUT/'Long'/'Endurance.wav'
        if not args.check:
            endurance(path)
        with wave.open(str(path),'rb') as audio:
            assert audio.getparams()[:4]==(2,2,44100,LONG_SECONDS*44100)
        assert path.stat().st_size==LONG_SECONDS*44100*4+44
        print(path.name, LONG_SECONDS, path.stat().st_size)
    verify()
