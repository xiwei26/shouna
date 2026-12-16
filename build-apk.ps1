param([switch]$WithDeviceTests)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if ($PSScriptRoot -match '[^\x00-\x7F]') {
    $drive = 90..75 | ForEach-Object { ([char]$_).ToString() + ':' } | Where-Object { -not (Test-Path ($_ + '\')) } | Select-Object -First 1
    if (-not $drive) { throw 'No free drive letter for Android build tools.' }
    & subst.exe $drive $PSScriptRoot
    if ($LASTEXITCODE) { throw 'Unable to map project to an ASCII path.' }
    try { & ($drive + '\build-apk.ps1') -WithDeviceTests:$WithDeviceTests }
    finally { Set-Location $PSScriptRoot; & subst.exe $drive /D }
    return
}
if (Test-Path '.toolchain/jdk17.0.21_1/bin/javac.exe') {
    $env:JAVA_HOME = (Resolve-Path .toolchain/jdk17.0.21_1).Path
}
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin/javac.exe'))) {
    $localJdk = Get-ChildItem .toolchain -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($localJdk) { $env:JAVA_HOME = $localJdk.FullName }
}
if (-not $env:JAVA_HOME) { throw 'Set JAVA_HOME to JDK 17 first.' }
if (Test-Path '.toolchain/sdk/platforms/android-35') { $env:ANDROID_HOME = (Resolve-Path .toolchain/sdk).Path }
if (Test-Path .toolchain/gradle-home) { $env:GRADLE_USER_HOME = (Resolve-Path .toolchain/gradle-home).Path }
if (Test-Path .toolchain/android-user) { $env:ANDROID_USER_HOME = (Resolve-Path .toolchain/android-user).Path }
$signDir = Join-Path $PSScriptRoot '.signing'
New-Item -ItemType Directory -Force $signDir | Out-Null
$keyPath = Join-Path $signDir 'personal.jks'
$passPath = Join-Path $signDir 'password.dpapi'
if (-not (Test-Path $passPath)) {
    if (Test-Path $keyPath) { throw 'Existing keystore found. Restore its password before building.' }
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    $secure = ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
    ConvertFrom-SecureString $secure | Set-Content -Encoding ASCII $passPath
}
$secure = ConvertTo-SecureString (Get-Content $passPath -Raw).Trim()
$env:SHOUNA_SIGN_PASSWORD = [Net.NetworkCredential]::new('', $secure).Password
$env:SHOUNA_KEYSTORE = $keyPath
try {
    if (-not (Test-Path $keyPath)) {
        & "$env:JAVA_HOME/bin/keytool.exe" -genkeypair -keystore $keyPath -storetype PKCS12 -alias shouna -keyalg RSA -keysize 3072 -validity 10000 -storepass:env SHOUNA_SIGN_PASSWORD -dname 'CN=Shouna Personal'
        if ($LASTEXITCODE) { throw 'Key generation failed.' }
    }
    $gradle = if (Test-Path .toolchain/gradle-8.9/bin/gradle.bat) { '.toolchain/gradle-8.9/bin/gradle.bat' } else { '.\gradlew.bat' }
    $tasks = @(':app:assembleRelease')
    if ($WithDeviceTests) { $tasks += ':app:assembleReleaseAndroidTest' }
    & $gradle @tasks '--console=plain' '--max-workers=2' '--no-daemon'
    if ($LASTEXITCODE) { throw 'APK build failed.' }
    New-Item -ItemType Directory -Force dist | Out-Null
    Copy-Item app/build/outputs/apk/release/app-release.apk dist/Shouna.apk -Force
    Write-Host 'dist/Shouna.apk'
} finally {
    Remove-Item Env:SHOUNA_SIGN_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:SHOUNA_KEYSTORE -ErrorAction SilentlyContinue
}
