"""Verify the exact public artifact set before publishing."""
from pathlib import Path
from zipfile import ZipFile
from xml.etree import ElementTree
import hashlib,sys,re,subprocess
root=Path(__file__).resolve().parents[1]
manifest=ElementTree.parse(root/'AndroidManifest.xml').getroot()
version=manifest.attrib['{http://schemas.android.com/apk/res/android}versionName']
dist=root/'dist'
checks=[]
signatures=[]
bad=re.compile(rb'(?i)(?:\b192\.168\.\d{1,3}\.\d{1,3}\b|\b10\.\d{1,3}\.\d{1,3}\.\d{1,3}\b|\b172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}\b|[A-Z]:[\\/]+(?:users|documents and settings)[\\/]|(?:gh[pousr]_|github_pat_)[a-zA-Z0-9_]{24,}|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----)')
def scan(name,data):
    if bad.search(data) or bad.search(data.replace(b'\x00',b'')):
        sys.exit('Check for private data: '+name)
for f in subprocess.check_output(['git','ls-files','-z'],cwd=root).decode().split('\x00'):
    if not f:continue
    if not re.fullmatch(r'(?:[.a-zA-Z0-9_-]+|src/\w+\.java|res/drawable/\w+\.xml|qa/\w+\.py|licenses/[\w.-]+\.txt)',f):
        sys.exit('Unexpected tracked path: '+f)
    if f.lower().endswith(('.jks','.apk','.csv','.env','.log','.p12','.key','.jsonl','.keystore')):
        sys.exit('Refusing to release: '+f)
    scan(f,(root/f).read_bytes())
for name,abi in [('tv32','armeabi-v7a'),('tv64','arm64-v8a'),('mobile64','arm64-v8a')]:
    p=dist/f'LumaDSD-{name}-{version}.apk'
    with ZipFile(p) as z:
        native={f for f in z.namelist() if f.endswith('.so')}
        if native!={f'lib/{abi}/libluma.so',f'lib/{abi}/libffmpeg.so'}:sys.exit('Wrong ABI: '+name)
        for f in z.namelist():
            if not re.fullmatch(r'(?:AndroidManifest\.xml|META-INF/[^/]+|resources\.arsc|classes2?\.dex|lib/[^/]+/lib\w+\.so|res/drawable/\w+\.xml|licenses/[\w.-]+\.txt|LICENSE|THIRD_PARTY\.md|.*?/)',f):
                sys.exit('Unexpected APK entry: '+f)
            if f.endswith('libffmpeg.so'):
                with ZipFile(root/'local/ff8.aar') as aar:
                    if z.read(f)!=aar.read('prefab/modules/ffmpeg/libs/android.'+abi+'/libffmpeg.so'):sys.exit('Unexpected FFmpeg binary')
            else:scan(f,z.read(f))
    digest=hashlib.sha256(p.read_bytes()).hexdigest()
    checks.append(digest+'  '+p.name)
    print(p.name,abi,digest)
(dist/'SHA256SUMS.txt').write_text('\n'.join(checks)+'\n',encoding='utf-8')
