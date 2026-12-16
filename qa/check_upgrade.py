"""Replay old and new release DEX files in an Android 15 emulator, in a disposable package.

This covers persistent state and update selection, not native playback or system installation UI.
Use the same signed APKs as check_release.py. No network permissions, app data or real shares.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import tempfile
from xml.etree import ElementTree
from zipfile import ZipFile, ZIP_DEFLATED

from build_check import bt, jar, run, sdk

PACKAGE = 'net.lumadsd.upcheck'
RUNNER = PACKAGE+'/net.lumadsd.tv.UpdateCheck'
VARIANTS = ('mobile64','tv32','tv64')
BASE = 'https://github.com/NNNNNNAAAAAA/LumaDSD/releases/download/'
MANIFEST = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
 package="net.lumadsd.upcheck" android:versionCode="{}">
 <uses-sdk android:minSdkVersion="35" android:targetSdkVersion="35"/>
 <application android:allowBackup="false" android:label="Luma upgrade check"/>
 <instrumentation android:name="net.lumadsd.tv.UpdateCheck" android:targetPackage="net.lumadsd.upcheck"/>
</manifest>'''


def apk(variant,version):
    return Path('dist')/f'LumaDSD-{variant}-{version}.apk'


def asset(variant,version,stable):
    p=apk(variant,version)
    name=apk(variant,stable).name
    return dict(name=name,size=p.stat().st_size,digest='sha256:'+hashlib.sha256(p.read_bytes()).hexdigest(),
                browser_download_url=BASE+'v'+stable+'/'+name)


def compile_check(tmp):
    classes=tmp/'classes'
    classes.mkdir()
    cp=['out/tv64/main.jar','local/combined.jar']
    run('javac','--release','11','-encoding','UTF-8','-classpath',os.pathsep.join([str(jar),*cp]),
        '-d',classes,'qa/UpdateCheck.java')
    run('jar','cf',tmp/'qa.jar','-C',classes,'.')
    run('java','-Xmx250m','-cp',bt/'lib/d8.jar','com.android.tools.r8.D8','--min-api','26','--lib',jar,
        '--classpath',cp[0],'--classpath',cp[1],'--output',tmp,tmp/'qa.jar')


def wrap(tmp,release,original,number):
    mf,base=tmp/'AndroidManifest.xml',tmp/'main.apk'
    mf.write_text(MANIFEST.format(number),encoding='utf-8')
    run(bt/'aapt2.exe','link','-I',jar,'--manifest',mf,'-o',base)
    with ZipFile(original) as src, ZipFile(base,'a',ZIP_DEFLATED) as out:
        for part in ('classes.dex','classes2.dex'):
            out.writestr(part,src.read(part))
        out.write(tmp/'classes.dex','classes3.dex')
        out.writestr('assets/release.json',json.dumps(release))
    run(bt/'zipalign.exe','-f','4',base,tmp/'aligned.apk')
    run('java','-jar',bt/'lib/apksigner.jar','sign','--ks','local/debug.jks','--ks-pass','pass:android',
        '--out',tmp/'signed.apk',tmp/'aligned.apk')
    return tmp/'signed.apk'


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--device',required=True,help='Serial of the isolated Android emulator')
    parser.add_argument('--previous',required=True,nargs='+',help='Earlier release numbers in ascending order')
    args=parser.parse_args()
    latest=ElementTree.parse('AndroidManifest.xml').getroot().get('{http://schemas.android.com/apk/res/android}versionName')
    versions=[*args.previous,latest]
    if not all(re.fullmatch(r'\d+\.\d+\.\d+(?:-rc\.\d+)?',v) for v in versions):
        parser.error('Expected version numbers such as 0.9.1')
    def version_key(v):
        numbers,sep,rc=v.partition('-rc.')
        return (*map(int,numbers.split('.')),not sep,int(rc or 0))
    if versions!=sorted(set(versions),key=version_key):
        parser.error('Expected distinct earlier releases, oldest first')
    adb=[sdk/'platform-tools/adb.exe','-s',args.device]

    def device(*command):
        return sp.check_output([*adb,*command],encoding='utf8',errors='replace',timeout=120).strip()

    if device('shell','getprop','ro.kernel.qemu')!='1' or int(device('shell','getprop','ro.build.version.sdk'))<35:
        parser.error('Use an Android 15 or newer emulator')
    if device('shell','pm','list','packages',PACKAGE):
        parser.error('Test package already present, leaving it untouched')
    for old in args.previous:
        run(sys.executable,'qa/check_release.py','--previous',old)
    # Older builds only understand stable metadata. Also test both channels on the new build.
    stable=latest.partition('-rc.')[0]
    if stable!=latest:print('Simulated stable update metadata:',stable)
    assets={v:asset(v,latest,stable) for v in VARIANTS}
    release=dict(tag_name='v'+stable,draft=False,prerelease=False,assets=[{'name':'SHA256SUMS.txt'},*assets.values()])
    with tempfile.TemporaryDirectory(dir='local') as tmp:
        tmp=Path(tmp)
        compile_check(tmp)
        for variant,info in assets.items():
            installed=False
            try:
                for i,version in enumerate(versions):
                    package=wrap(tmp,release,apk(variant,version),i+1)
                    flags=['-r'] if installed else []
                    if 'Success' not in device('install','--no-incremental',*flags,package):
                        raise RuntimeError('Test install failed')
                    installed=True
                    result=device('shell','am','instrument','-w','-r','-e','variant',variant,
                                  '-e','current',version,'-e','latest',stable,'-e','build',latest,'-e','seed','1' if i==0 else '0',
                                  '-e','digest',info['digest'][7:],'-e','bytes',str(info['size']),RUNNER)
                    print(result,flush=True)
                    if 'stream=PASS ' not in result or 'FAIL' in result:
                        raise RuntimeError('Upgrade check failed')
            finally:
                if installed and 'Success' not in device('uninstall',PACKAGE):
                    raise RuntimeError('Test package cleanup failed')


if __name__=='__main__':
    main()
