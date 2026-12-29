param(
    [ValidateSet('tv32','tv64','mobile64')][string[]]$Variants=@('tv32','tv64','mobile64'),
    [switch]$Emulator,[switch]$Dependencies,[switch]$Release,[switch]$Unsigned
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
Set-Location $PSScriptRoot
if(!$env:JAVA_HOME -or !$env:ANDROID_HOME){throw 'Set JAVA_HOME (JDK 21) and ANDROID_HOME.'}
if($Unsigned -and ($Release -or $Emulator)){throw 'Unsigned artifacts require an ARM build without -Release.'}
if($Release -and ($Emulator -or !$env:LUMA_KEYSTORE -or !$env:LUMA_STORE_PASS)){throw 'Release signing requires LUMA_KEYSTORE and LUMA_STORE_PASS and an ARM device build.'}
$sep=[IO.Path]::PathSeparator
$env:PATH="$env:JAVA_HOME/bin$sep$env:PATH"
$platform=if($IsLinux){'linux'}else{'windows'}
$exe=if($IsLinux){''}else{'.exe'}
$sdk=$env:ANDROID_HOME
$bt="$sdk/build-tools/36.0.0"
$jar="$sdk/platforms/android-36/android.jar"
$bin="$sdk/ndk/30.0.16248370/toolchains/llvm/prebuilt/$platform-x86_64/bin"
$manifest=Get-Content AndroidManifest.xml -Raw -Encoding utf8
$version=([xml]$manifest).manifest.versionName
New-Item -ItemType Directory -Force local/libs,local/dex,dist | Out-Null
foreach($line in Get-Content deps.txt) {
    $hash,$path=$line.Split(' ')
    $dest=if($path.EndsWith('.aar')){'local/ff8.aar'}else{"local/libs/"+$path.Split('/')[-1]}
    if($Dependencies -and !(Test-Path $dest)){Invoke-WebRequest "https://repo.maven.apache.org/maven2/$path" -OutFile $dest}
    if((Get-FileHash $dest).Hash -ne $hash){ throw "Hash mismatch $path" }
}
$js='quickjs-2026-06-04'
if($Dependencies -and !(Test-Path "local/$js.tar.xz")){Invoke-WebRequest "https://bellard.org/quickjs/$js.tar.xz" -OutFile "local/$js.tar.xz"}
if((Get-FileHash "local/$js.tar.xz").Hash -ne 'B376E839B322978313D929FD20663B11BA58B75DF5A46C126DD19EA2FA70AD2A'){throw 'QuickJS hash mismatch'}
tar -xf "local/$js.tar.xz" -C local
if($Dependencies -or !(Test-Path local/prefab)){
    if($IsLinux){unzip -qo local/ff8.aar 'prefab/*' -d local}
    else{tar -xf local/ff8.aar -C local prefab}
}
if($Dependencies -or !(Test-Path local/dex/classes.dex) -or !(Test-Path local/deps.sha256) -or ((Get-Content local/deps.sha256 -Raw).Trim() -ne (Get-FileHash deps.txt).Hash)) {
    python qa/strip.py
    java -Xmx2g -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $jar --output local/dex local/combined.jar
    (Get-FileHash deps.txt).Hash | Set-Content local/deps.sha256
}
if(!$Release -and !$Unsigned -and !(Test-Path local/debug.jks)){
    keytool -genkeypair -keystore local/debug.jks -storepass android -alias debug -keypass android -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=Luma Debug"
}
foreach($target in $Variants){
    $phone=$target -eq 'mobile64'
    $flavor=if($Emulator){"$target-emu"}elseif($Unsigned){"$target-unsigned"}elseif($Release){$target}else{"$target-debug"}
    $out="$PWD/out/$flavor"
    New-Item -ItemType Directory -Force "$out/classes","$out/dex","$out/pack/lib" | Out-Null
    $abi=if($Emulator){'x86_64'}elseif($target -eq 'tv32'){'armeabi-v7a'}else{'arm64-v8a'}
    $triple=@{'arm64-v8a'='aarch64-linux-android26'; 'armeabi-v7a'='armv7a-linux-androideabi26'; 'x86_64'='x86_64-linux-android26'}[$abi]
    $ff="local/prefab/modules/ffmpeg/libs/android.$abi"
    $to="$out/pack/lib/$abi"
    New-Item -ItemType Directory -Force $to | Out-Null
    Copy-Item "$ff/libffmpeg.so" $to
    $q="local/$js"
    & "$bin/clang$exe" "--target=$triple" -shared -fPIC -O2 -fvisibility=hidden "-Wl,-z,max-page-size=16384" "-Wl,--no-undefined" "-I$q" -D_GNU_SOURCE '-DCONFIG_VERSION="2026-06-04"' plugin.c "$q/quickjs.c" "$q/libregexp.c" "$q/libunicode.c" "$q/cutils.c" "$q/dtoa.c" -lm -latomic -o "$to/libsource.so"
    & "$bin/clang$exe" "--target=$triple" -shared -fPIC -O2 -Wall -Werror "-Wl,-z,max-page-size=16384" "-Wl,--no-undefined" "-I$ff/include" native.c "-L$ff" -lffmpeg -lm -o "$to/libluma.so"
    $xml=$manifest
    if($phone){
        $xml=$xml.Replace('package="net.lumadsd.tv"','package="net.lumadsd.mobile"').Replace('net.lumadsd.tv.updates','net.lumadsd.mobile.updates')
        $xml=$xml.Replace('android:screenOrientation="landscape"','android:screenOrientation="portrait"').Replace('.NoActionBar.Fullscreen','.NoActionBar').Replace('<category android:name="android.intent.category.LEANBACK_LAUNCHER"/>','')
        $xml=$xml.Replace('<application','<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/><uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/><uses-permission android:name="android.permission.WAKE_LOCK"/><application')
        $xml=$xml.Replace('</application>','<receiver android:name="net.lumadsd.tv.MusicService$Controls" android:exported="false"/><service android:name="net.lumadsd.tv.MusicService" android:foregroundServiceType="mediaPlayback" android:exported="false"/></application>')
    }
    $xml | Set-Content "$out/AndroidManifest.xml" -Encoding utf8NoBOM
    ('package net.lumadsd.tv; final class Variant { static final boolean PHONE='+$phone.ToString().ToLowerInvariant()+'; static final String NAME="'+$target+'"; }') | Set-Content "$out/Variant.java" -Encoding utf8NoBOM
    $src=Get-ChildItem src/*.java -Name | ForEach-Object {"src/$_"}
    javac -encoding UTF-8 --release 11 -classpath "$jar${sep}local/combined.jar" -d "$out/classes" $src "$out/Variant.java"
    jar cf "$out/main.jar" -C "$out/classes" .
    java -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $jar --classpath local/combined.jar --output "$out/dex" "$out/main.jar"
    Copy-Item "$out/dex/classes.dex" "$out/pack/classes.dex"
    Copy-Item local/dex/classes.dex "$out/pack/classes2.dex"
    & "$bt/aapt2$exe" compile --dir res -o "$out/res.zip"
    & "$bt/aapt2$exe" link -I $jar --manifest "$out/AndroidManifest.xml" -o "$out/base.apk" "$out/res.zip"
    jar uf "$out/base.apk" -C "$out/pack" . -C . licenses -C . LICENSE -C . THIRD_PARTY.md -C . assets/bridge.js -C . assets/discovery.webp
    & "$bt/zipalign$exe" -f -P 16 4 "$out/base.apk" "$out/aligned.apk"
    $apk="dist/LumaDSD-$flavor-$version.apk"
    if($Unsigned){
        & "$bt/zipalign$exe" -c -P 16 4 "$out/aligned.apk"
        Copy-Item "$out/aligned.apk" $apk
        Get-Item $apk | Select-Object Name,Length
        continue
    }
    if($Release){
        java -jar "$bt/lib/apksigner.jar" sign --ks "$env:LUMA_KEYSTORE" --ks-pass env:LUMA_STORE_PASS --out $apk "$out/aligned.apk"
    }else{
        java -jar "$bt/lib/apksigner.jar" sign --ks local/debug.jks --ks-pass pass:android --out $apk "$out/aligned.apk"
    }
    java -jar "$bt/lib/apksigner.jar" verify $apk
    Get-Item $apk | Select-Object Name,Length
}
