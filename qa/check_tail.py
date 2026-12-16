"""Compare test writes with Android 15 emulator AudioFlinger counters at natural EOF.

This checks the app-to-mixer boundary, not the physical sink. Use the private
DeviceCheck package, a read-only Fixture share and the ADB reverse in QA.md.
"""
import argparse
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import time

CASES = (
    ('wav', 92000, False), ('wav', 95501, False), ('wav', 95650, False),
    ('wav', 95750, False), ('wav', 95800, False), ('wav', 95950, False),
    ('flac', 92000, False), ('flac', 94767, False), ('flac', 95950, False),
    ('flac', 92000, True), ('tak', 92700, False),
    ('localdsf', 18500, False), ('localdsf', 18500, True),
    ('dsf', 90600, False), ('dff', 90500, True), ('dff', 90500, False),
)
PACKAGE = 'net.lumadsd.check'
RUNNER = PACKAGE+'/net.lumadsd.tv.DeviceCheck'


def removed(dump, pid):
    # The Android 15 emulator logs Track ID, Active, Client PID, ... Server (hex),
    # Buffer, Ready, F, Underruns and Flushed. Ignore the earlier AT::remove row.
    for line in reversed(dump.splitlines()):
        f = line.split()
        if 'removeTrack_l' not in f or 'no' not in f:
            continue
        i = f.index('no') + 1
        if len(f) > i+20 and f[i] == pid:
            return (int(f[i+15], 16), int(f[i+17]), int(f[i+19]), int(f[i+20]))
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--device', required=True)
    args = parser.parse_args()
    adb = Path(os.environ['ANDROID_HOME'])/'platform-tools'/'adb.exe'

    def shell(*cmd):
        return sp.check_output([adb, '-s', args.device, 'shell', *cmd], timeout=70,
                               encoding='utf-8', errors='replace').strip()

    if shell('getprop ro.kernel.qemu') != '1' or shell('getprop ro.build.version.sdk') != '35':
        sys.exit('This counter layout is specific to the Android 15 emulator')
    if shell('pidof '+PACKAGE+' || true'):
        sys.exit('Another test is active')
    failed = 0
    for mode, ms, fixed in CASES:
        status = shell('am', 'instrument', '-w', '-r', '-e', 'mode', mode, '-e', 'resume', str(ms),
                       '-e', 'pcm48', str(int(fixed)), RUNNER)
        pid = re.search(r'stream=mode=.*? pid=(\d+)', status)
        end = re.search(r'stream=end=.*? wallMs=(\d+).*? frames=(\d+) crc=', status)
        if not (pid and end and 'stream=PASS' in status) or 'stream=FAIL' in status:
            sys.exit(f'{mode} {ms}: instrumentation failed, check the installed test APK and share')
        elapsed, frames = map(int, end.groups())
        for _ in range(6):
            row = removed(shell('dumpsys media.audio_flinger'), pid[1])
            if row:
                break
            time.sleep(.15)
        ok = frames > 0 and row == (frames, 0, 0, 0)
        failed += int(not ok)
        print('PASS' if ok else 'FAIL', mode, ms, '48k' if fixed else 'auto',
              'wallMs', elapsed, 'submitted', frames, 'server/ready/underrun/flushed', row, flush=True)
    if failed:
        sys.exit(f'Incomplete or unverified tracks: {failed}')


if __name__ == '__main__':
    main()
