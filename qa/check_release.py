"""Verify the exact public artifact set before publishing."""
from pathlib import Path
from zipfile import ZipFile
from xml.etree import ElementTree
import argparse,hashlib,os,sys,re,subprocess
args=argparse.ArgumentParser(description=__doc__)
args.add_argument('--previous',help='Check the package, version and signing certificate against a previous release in dist')
args.add_argument('--unsigned',action='store_true',help='Check the unsigned ARM artifacts before local signing')
options=args.parse_args()
previous=options.previous
if previous and options.unsigned:args.error('Upgrade checks require signed APKs')
def version_key(value):
    numbers,sep,rc=value.partition('-rc.')
    return (*map(int,numbers.split('.')),not sep,int(rc or 0))
if previous and not re.fullmatch(r'\d+\.\d+\.\d+(?:-rc\.\d+)?',previous):
    sys.exit('Expected version in the form x.y.z')
root=Path(__file__).resolve().parents[1]
manifest=ElementTree.parse(root/'AndroidManifest.xml').getroot()
version=manifest.attrib['{http://schemas.android.com/apk/res/android}versionName']
code=int(manifest.attrib['{http://schemas.android.com/apk/res/android}versionCode'])
dist=root/'dist'
checks=[]
def signed_info(apk,expected_name,expected_version):
    bt=Path(os.environ['ANDROID_HOME'])/'build-tools'/'36.0.0'
    details=subprocess.check_output([bt/'aapt2.exe','dump','badging',apk],encoding='utf-8',errors='replace')
    meta=re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",details,re.M)
    if not meta or meta[1]!=expected_name or meta[3]!=expected_version or 'application-debuggable' in details:
        sys.exit('Check package metadata: '+apk.name)
    result=subprocess.check_output(['java','-jar',bt/'lib'/'apksigner.jar','verify','--print-certs',apk],
                                   encoding='utf-8',errors='replace')
    certs=re.findall(r'Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})',result,re.I)
    if len(certs)!=1 or 'CN=Luma Debug' in result or 'CN=Android Debug' in result:
        sys.exit('Check release certificate: '+apk.name)
    return int(meta[2]),certs[0]
bad=re.compile(rb'(?i)(?:\b192\.168\.\d{1,3}\.\d{1,3}\b|\b10\.\d{1,3}\.\d{1,3}\.\d{1,3}\b|\b172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}\b|[A-Z]:[\\/]+(?:users|documents and settings)[\\/]|(?:gh[pousr]_|github_pat_)[a-zA-Z0-9_]{24,}|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----)')
def scan(name,data):
    if bad.search(data) or bad.search(data.replace(b'\x00',b'')):
        sys.exit('Check for private data: '+name)
for f in subprocess.check_output(['git','ls-files','-z'],cwd=root).decode().split('\x00'):
    if not f:continue
    if not re.fullmatch(r'(?:[.a-zA-Z0-9_-]+|assets/bridge\.js|assets/discovery\.webp|src/\w+\.java|res/drawable/\w+\.xml|qa/\w+\.py|qa/(?:DeviceCheck|DeviceStress|TvKeys|UpdateCheck)\.java|licenses/[\w.-]+\.txt)',f):
        sys.exit('Unexpected tracked path: '+f)
    if f.lower().endswith(('.jks','.apk','.csv','.env','.log','.p12','.key','.jsonl','.keystore')):
        sys.exit('Refusing to release: '+f)
    scan(f,(root/f).read_bytes())
for name,abi in [('tv32','armeabi-v7a'),('tv64','arm64-v8a'),('mobile64','arm64-v8a')]:
    suffix='-unsigned' if options.unsigned else ''
    p=dist/f'LumaDSD-{name}{suffix}-{version}.apk'
    with ZipFile(p) as z:
        native={f for f in z.namelist() if f.endswith('.so')}
        if native!={f'lib/{abi}/libluma.so',f'lib/{abi}/libffmpeg.so',f'lib/{abi}/libsource.so'}:sys.exit('Wrong ABI: '+name)
        if z.read('assets/bridge.js')!=(root/'assets/bridge.js').read_bytes():sys.exit('Unexpected plugin adapter')
        if z.read('assets/discovery.webp')!=(root/'assets/discovery.webp').read_bytes():sys.exit('Unexpected discovery artwork')
        for f in z.namelist():
            if not re.fullmatch(r'(?:AndroidManifest\.xml|assets/bridge\.js|assets/discovery\.webp|META-INF/[^/]+|resources\.arsc|classes2?\.dex|lib/[^/]+/lib\w+\.so|res/drawable/\w+\.xml|licenses/[\w.-]+\.txt|LICENSE|THIRD_PARTY\.md|.*?/)',f):
                sys.exit('Unexpected APK entry: '+f)
            if f.endswith('libffmpeg.so'):
                with ZipFile(root/'local/ff8.aar') as aar:
                    if z.read(f)!=aar.read('prefab/modules/ffmpeg/libs/android.'+abi+'/libffmpeg.so'):sys.exit('Unexpected FFmpeg binary')
            else:
                data=z.read(f)
                scan(f,data)
                if f.endswith('.dex') and any(c in data for c in (b'Lnet/lumadsd/tv/DeviceCheck;',b'Lnet/lumadsd/tv/DeviceStress;',b'Lnet/lumadsd/tv/TvKeys;',b'Lnet/lumadsd/tv/UpdateCheck;')):
                    sys.exit('Unexpected test code in '+name)
    if previous:
        package='net.lumadsd.mobile' if name=='mobile64' else 'net.lumadsd.tv'
        old_code,old_key=signed_info(dist/f'LumaDSD-{name}-{previous}.apk',package,previous)
        new_code,new_key=signed_info(p,package,version)
        if old_key!=new_key or new_code!=code or new_code<=old_code or version_key(version)<=version_key(previous):
            sys.exit('Cannot upgrade '+name+' from '+previous)
        print('Upgrade verified:',name,previous,'->',version)
    digest=hashlib.sha256(p.read_bytes()).hexdigest()
    checks.append(digest+'  '+p.name)
    print(p.name,abi,digest)
(dist/('UNSIGNED-SHA256SUMS.txt' if options.unsigned else 'SHA256SUMS.txt')).write_text('\n'.join(checks)+'\n',encoding='utf-8')
