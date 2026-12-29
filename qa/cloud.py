"""Build unsigned APKs in a clean Codex Cloud checkout. Run only disposable AVDs."""
import os
from pathlib import Path
import shutil
import subprocess as sp
import sys
import tempfile
import time
import zipfile

ROOT = Path(__file__).resolve().parents[1]
IMAGE = 'system-images;android-35;google_apis;x86_64'


def run(*cmd, **kwargs):
    print('+', *cmd, flush=True)
    sp.run(cmd, check=True, **kwargs)


def emulator(sdk):
    binary = sdk / 'emulator/emulator'
    if not os.access('/dev/kvm', os.R_OK | os.W_OK):
        return 'no usable /dev/kvm'
    if not binary.is_file() or not (sdk / IMAGE.replace(';', '/') / 'system.img').is_file():
        return 'missing emulator or ' + IMAGE
    for tool in ('avdmanager', 'adb', 'ffmpeg'):
        if not shutil.which(tool):
            return 'missing ' + tool
    if 'emulator-5554' in sp.check_output(['adb', 'devices'], text=True):
        return 'emulator port already in use'
    run('pwsh', '-NoProfile', '-Command', './build.ps1 -Emulator -Variants tv64,mobile64')
    for variant in ('focus', 'touch-emu'):
        run(sys.executable, 'qa/build_check.py', variant)
    with tempfile.TemporaryDirectory(dir=ROOT/'local') as avds:
        env = dict(os.environ, ANDROID_AVD_HOME=avds, ANDROID_SERIAL='emulator-5554',
                   LUMA_TEST_AVD='luma-cloud')
        run('avdmanager', 'create', 'avd', '-n', 'luma-cloud', '-k', IMAGE, '-d', 'pixel_5',
            env=env, input='no\n', text=True)
        proc = sp.Popen([binary, '-avd', 'luma-cloud', '-port', '5554', '-accel', 'on',
                         '-no-window', '-no-audio', '-no-boot-anim', '-no-snapshot',
                         '-gpu', 'swiftshader_indirect', '-no-metrics'], env=env)
        try:
            deadline = time.monotonic() + 240
            while time.monotonic() < deadline:
                if proc.poll() is not None:
                    raise SystemExit('Emulator exited before boot')
                result = sp.run(['adb', 'shell', 'getprop', 'sys.boot_completed'],
                                env=env, capture_output=True, timeout=15)
                if result.stdout.strip() == b'1':
                    break
                time.sleep(2)
            else:
                raise SystemExit('Emulator boot timed out')
            run(sys.executable, 'qa/emulator.py', env=env, timeout=900)
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=15)
                except sp.TimeoutExpired:
                    proc.kill()
                    proc.wait()


def package(commit):
    dist = ROOT/'dist'
    sums = dist/'UNSIGNED-SHA256SUMS.txt'
    names = [line.split('  ', 1)[1] for line in sums.read_text().splitlines()]
    if len(names) != 3 or any(Path(n).name != n or '-unsigned-' not in n or
                              not n.endswith('.apk') for n in names):
        raise SystemExit('Unexpected unsigned package list')
    output = dist/f'LumaDSD-unsigned-{commit[:12]}.zip'
    with zipfile.ZipFile(output, 'w') as archive:
        archive.writestr('COMMIT.txt', commit + '\n')
        archive.write(sums, sums.name)
        for name in names:
            archive.write(dist/name, name)
    print('Unsigned build:', output, flush=True)


def main():
    os.chdir(ROOT)
    if any(os.getenv(key) for key in ('LUMA_KEYSTORE', 'LUMA_STORE_PASS')):
        raise SystemExit('Remove signing credentials before building')
    if sp.check_output(['git', 'status', '--porcelain', '--untracked-files=normal']):
        raise SystemExit('Use a clean checkout')
    commit = sp.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
    print('Building', commit, flush=True)
    if not os.getenv('JAVA_HOME') and shutil.which('javac'):
        os.environ['JAVA_HOME'] = str(Path(shutil.which('javac')).resolve().parents[1])
    if os.getenv('JAVA_HOME'):
        os.environ['PATH'] = str(Path(os.environ['JAVA_HOME'])/'bin') + os.pathsep + os.environ['PATH']
    run(sys.executable, 'qa/test_stream.py')
    if not shutil.which('pwsh') or not os.getenv('ANDROID_HOME') or not os.getenv('JAVA_HOME'):
        raise SystemExit('APK build needs pwsh, ANDROID_HOME and JAVA_HOME')
    sdk = Path(os.environ['ANDROID_HOME'])
    os.environ['PATH'] = os.pathsep.join([str(sdk/'platform-tools'),
                                         str(sdk/'cmdline-tools/latest/bin'), os.environ['PATH']])
    run('pwsh', '-NoProfile', '-File', './build.ps1', '-Dependencies', '-Unsigned')
    for test in ('test_core', 'test_online'):
        run(sys.executable, f'qa/{test}.py')
    run(sys.executable, 'qa/check_release.py', '--unsigned')
    package(commit)
    reason = emulator(sdk)
    if reason:
        print('SKIPPED emulator:', reason, flush=True)
    else:
        print('PASS emulator')


if __name__ == '__main__':
    main()
