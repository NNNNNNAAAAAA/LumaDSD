param([Parameter(Mandatory)][string]$Folder, [switch]$VerifyOnly)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$Folder=(Resolve-Path -LiteralPath $Folder).Path
Set-Location $PSScriptRoot
if($env:CI -or $env:GITHUB_ACTIONS){throw 'Use a local checkout for signing.'}
if(!$env:ANDROID_HOME -or !$env:JAVA_HOME){throw 'Set JAVA_HOME and ANDROID_HOME.'}
if(git status --porcelain --untracked-files=no){throw 'Tracked files differ from HEAD.'}
$commit=git rev-parse HEAD
if((Get-Content -LiteralPath "$Folder/COMMIT.txt" -Raw).Trim() -cne $commit){throw 'Wrong build commit.'}
$sums=@(Get-Content -LiteralPath "$Folder/UNSIGNED-SHA256SUMS.txt")
if($sums.Count -ne 3){throw 'Expected three checksums.'}
$env:PATH="$env:JAVA_HOME/bin$([IO.Path]::PathSeparator)$env:PATH"
$bt="$env:ANDROID_HOME/build-tools/36.0.0"
$exe=if($IsLinux){''}else{'.exe'}
$manifest=([xml](Get-Content AndroidManifest.xml -Raw)).manifest
$version=$manifest.versionName
$targets='tv32','tv64','mobile64'
New-Item -ItemType Directory -Force dist | Out-Null
foreach($target in $targets){
    $name="LumaDSD-$target-unsigned-$version.apk"
    $file=Join-Path $Folder $name
    $digest=(Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
    if("$digest  $name" -notin $sums){throw "Checksum mismatch for $name"}
    $pkg=if($target -eq 'mobile64'){'net.lumadsd.mobile'}else{'net.lumadsd.tv'}
    $info=& "$bt/aapt2$exe" dump badging $file
    if(!$info[0].StartsWith("package: name='$pkg' versionCode='$($manifest.versionCode)' versionName='$version'") -or
        ($info -match '^application-debuggable')){throw "Wrong package metadata for $name"}
    & "$bt/zipalign$exe" -c -P 16 4 $file
    if(!$VerifyOnly -and (Test-Path "dist/LumaDSD-$target-$version.apk")){throw 'Refusing to overwrite an existing signed build.'}
    Copy-Item -LiteralPath $file -Destination "dist/$name"
}
python qa/check_release.py --unsigned
if(Compare-Object $sums (Get-Content dist/UNSIGNED-SHA256SUMS.txt)){throw 'Build checksums changed.'}
if($VerifyOnly){return}
if(!$env:LUMA_KEYSTORE -or !$env:LUMA_STORE_PASS){throw 'Local release signing configuration required.'}
foreach($target in $targets){
    $apk="dist/LumaDSD-$target-$version.apk"
    java -jar "$bt/lib/apksigner.jar" sign --ks "$env:LUMA_KEYSTORE" --ks-pass env:LUMA_STORE_PASS --out $apk "dist/LumaDSD-$target-unsigned-$version.apk"
    java -jar "$bt/lib/apksigner.jar" verify $apk
}
python qa/check_release.py
