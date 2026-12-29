"""Run instrumentation only on a disposable emulator started by cloud.py."""
import os
import re
import subprocess


def adb(*args):
    return subprocess.check_output(
        ['adb', '-s', 'emulator-5554', *args], timeout=150,
        encoding='utf-8', errors='replace', stderr=subprocess.STDOUT).strip()


def passed(output):
    # TvKeys sends its result via the status stream, even on a failed assertion.
    lines = output.splitlines()
    return ('INSTRUMENTATION_STATUS: stream=PASS' in lines and
            'INSTRUMENTATION_CODE: -1' in lines and
            not re.search(r'FAIL|INSTRUMENTATION_ABORTED|Process crashed', output))


def check(variant, package, cases):
    print('Installing', variant, flush=True)
    print(adb('install', '-r', f'local/check-{variant}.apk'))
    for case in cases:
        print('Checking', variant, case or 'navigation', flush=True)
        params = ['-e', case, '1'] if case else []
        output = adb('shell', 'am', 'instrument', '-w', '-r', *params,
                     f'net.lumadsd.{package}/net.lumadsd.tv.TvKeys')
        print(output, flush=True)
        if not passed(output):
            raise SystemExit(f'Failed: {variant} {case}')


if __name__ == '__main__':
    if (os.getenv('LUMA_TEST_AVD') != 'luma-cloud' or
            adb('shell', 'getprop', 'ro.kernel.qemu') != '1' or
            adb('emu', 'avd', 'name').splitlines()[0] != 'luma-cloud'):
        raise SystemExit('Requires a disposable Luma emulator')
    adb('shell', 'input', 'keyevent', '82')
    for key in ('animator_duration_scale', 'transition_animation_scale', 'window_animation_scale'):
        adb('shell', 'settings', 'put', 'global', key, '0')
    check('focus', 'keys', ['', 'focus', 'discover', 'quality', 'detail', 'sing'])
    check('touch-emu', 'touch', [''])
