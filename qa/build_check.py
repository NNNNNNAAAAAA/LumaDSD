"""Build a separate, non-launchable test APK from the same decoder and SMB code.
First run build.ps1 -Variants tv32,tv64,mobile64 for the native libraries.
The audio APK has a separate package, debug signing and a silent PCM sink.
The TV navigation APK includes the isolated script engine and needs no network.
"""
import argparse
import fixtures
import os
from pathlib import Path
import subprocess as sp
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
exe = '.exe' if os.name == 'nt' else ''
sdk = Path(os.environ['ANDROID_HOME'])
bt = sdk/'build-tools'/'36.0.0'
jar = sdk/'platforms'/'android-36'/'android.jar'
manifest = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
 package="net.lumadsd.check" android:versionCode="1">
 <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>
 <uses-permission android:name="android.permission.INTERNET"/>
 <application android:allowBackup="false" android:label="Luma audio check"/>
 <instrumentation android:name="net.lumadsd.tv.DeviceCheck" android:targetPackage="net.lumadsd.check"/>
</manifest>'''
keys_manifest = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
 package="net.lumadsd.keys" android:versionCode="1" android:versionName="1.0.0-rc.1">
 <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
 <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED"/>
 <application android:allowBackup="false" android:label="Luma navigation check"
    android:theme="@android:style/Theme.Material.NoActionBar.Fullscreen" android:icon="@drawable/icon">
  <activity android:name="net.lumadsd.tv.Main" android:screenOrientation="landscape" android:exported="false"/>
  <service android:name="net.lumadsd.tv.PluginService" android:isolatedProcess="true" android:process=":source" android:exported="false"/>
  <service android:name="net.lumadsd.tv.FeedJob" android:permission="android.permission.BIND_JOB_SERVICE" android:exported="true"/>
 </application>
 <instrumentation android:name="net.lumadsd.tv.TvKeys" android:targetPackage="net.lumadsd.keys"/>
</manifest>'''


def run(*cmd):
    sp.run(cmd, check=True)


def package(tmp, name, xml, sources, resources=(), assets=()):
    (tmp/'AndroidManifest.xml').write_text(xml,encoding='utf-8')
    classes = tmp/'classes'
    classes.mkdir()
    run('javac','-encoding','UTF-8','--release','11','-classpath',
        os.pathsep.join([str(jar),'local/combined.jar']),'-d',classes,*sources)
    run('jar','cf',tmp/'qa.jar','-C',classes,'.')
    run('java','-Xmx320m','-cp',bt/'lib'/'d8.jar','com.android.tools.r8.D8','--min-api','26',
        '--thread-count','3','--lib',jar,'--classpath','local/combined.jar','--output',tmp,tmp/'qa.jar')
    base = tmp/'check.apk'
    run(bt/('aapt2'+exe),'link','-I',jar,'--manifest',tmp/'AndroidManifest.xml','-o',base,*resources)
    with ZipFile(base,'a',ZIP_DEFLATED) as z:
        z.write(tmp/'classes.dex','classes.dex')
        z.write('local/dex/classes.dex','classes2.dex')
        for src, dst in assets:
            z.write(src,dst)
    run(bt/('zipalign'+exe),'-f','-P','16','4',base,tmp/'aligned.apk')
    dest = Path('local')/('check-'+name+'.apk')
    run('java','-jar',bt/'lib'/'apksigner.jar','sign','--ks','local/debug.jks',
        '--ks-pass','pass:android','--out',dest,tmp/'aligned.apk')
    print(dest)


def build(abi):
    if abi in ('keys','touch','focus','touch-emu'):
        with TemporaryDirectory(dir='local') as tmp:
            tv = Path({'touch':'out/mobile64','keys':'out/tv64-debug','focus':'out/tv64-emu',
                       'touch-emu':'out/mobile64-emu'}[abi])
            arch = 'x86_64' if abi in ('focus','touch-emu') else 'arm64-v8a'
            xml=keys_manifest if not abi.startswith('touch') else keys_manifest.replace('net.lumadsd.keys','net.lumadsd.touch').replace('landscape','portrait')
            libs = Path('out/tv64-emu') if abi=='touch-emu' else tv
            extra=[]
            if abi in ('touch','focus','touch-emu'):
                import wave
                silence=Path(tmp)/'retry.wav'
                with wave.open(str(silence),'wb') as wav:
                    wav.setparams((2,2,44100,0,'NONE',''))
                    wav.writeframes(bytes(44100*4*12))
                extra.append((silence,'assets/retry.wav'))
                backing=Path(tmp)/'backing.flac'
                sp.run(['ffmpeg','-nostdin','-v','error','-i',str(silence),str(backing)],check=True)
                extra.append((backing,'assets/backing.flac'))
                surround=Path(tmp)/'surround.flac'
                sp.run(['ffmpeg','-nostdin','-v','error','-i',str(silence),'-t','0.2','-ar','96000','-ac','6',
                        '-sample_fmt','s32',str(surround)],check=True)
                extra.append((surround,'assets/surround.flac'))
                sample=Path(tmp)/'listen.flac'
                sp.run(['ffmpeg','-nostdin','-v','error','-stream_loop','2','-i',str(silence),'-t','31',str(sample)],check=True)
                extra.append((sample,'assets/listen.flac'))
                for lib in ('libffmpeg.so','libluma.so'):
                    extra.append((libs/'pack/lib'/arch/lib,'lib/'+arch+'/'+lib))
            package(Path(tmp),abi,xml,
                    [tv/'Variant.java','qa/TvKeys.java',*sorted(Path('src').glob('*.java'))],[tv/'res.zip'],
                    [('assets/bridge.js','assets/bridge.js'),('assets/discovery.webp','assets/discovery.webp'),
                     (libs/'pack/lib'/arch/'libsource.so','lib/'+arch+'/libsource.so'),*extra])
        return
    arch = {'tv32':'armeabi-v7a','tv64':'arm64-v8a','mobile64':'arm64-v8a'}[abi]
    with TemporaryDirectory(dir='local') as tmp:
        tmp = Path(tmp)
        # Restrict the replacement to the test APK. Never include a path to the physical PCM sink.
        engine = Path('src/Engine.java').read_text(encoding='utf-8')
        old = 'track.write(data,data.remaining(),mode)'
        if engine.count(old)!=1 or engine.count('track.play();')!=2:
            raise RuntimeError('Review the audio sink before building tests')
        engine = engine.replace(old, 'ui.silentWrite(track,data,mode)').replace('track.play();','ui.mutedStart(track);')
        engine = engine.replace('private volatile ReadAhead ahead;', 'volatile ReadAhead ahead;')
        engine = engine.replace('private volatile long written;', 'volatile long written;')
        for method in ('pause', 'flush'):
            call = f'track.{method}();'
            engine = engine.replace(call, f'ui.sampleSink(track,"before{method.title()}");'+call+
                                     f'ui.sampleSink(track,"{method}");')
        engine = engine.replace('new ReadAhead(src,', 'new ReadAhead(ui.source(src),')
        if 'track.write(' in engine or 'track.play(' in engine:
            raise RuntimeError('Unexpected AudioTrack call')
        (tmp/'Engine.java').write_text(engine,encoding='utf-8')
        sources = [tmp/'Engine.java','qa/DeviceCheck.java','qa/DeviceStress.java']
        sources.extend('src/'+n+'.java' for n in
            ('Song','Recording','TagText','Library','WebAudio','ReadAhead','SmbClient','SmbIssue','CueText','Dop','Route','Index','Initials','Han'))
        fixtures.dsd(tmp/'Probe.dsf',None,24)
        assets = [(tmp/'Probe.dsf','assets/Probe.dsf')]
        for lib in ('libffmpeg.so','libluma.so'):
            path = Path('lib')/arch/lib
            native = max((x for x in (Path('out')/(abi+'-debug')/'pack'/path,
                                      Path('out')/abi/'pack'/path) if x.exists()),
                         key=lambda p:p.stat().st_mtime)
            if native.stat().st_mtime < Path('native.c').stat().st_mtime and lib=='libluma.so':
                raise RuntimeError('Rebuild native libraries before testing')
            assets.append((native,path.as_posix()))
        package(tmp,abi,manifest,sources,assets=assets)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('variant',choices=['tv32','tv64','mobile64','keys','touch','focus','touch-emu'])
    build(parser.parse_args().variant)
