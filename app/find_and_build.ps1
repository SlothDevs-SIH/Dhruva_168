Write-Host "=== Configuring Java & Android Environment ===" -ForegroundColor Cyan

# 1. Locate Java JDK (Android Studio bundled JBR or system JDK)
$jdkCandidates = @(
    "C:\Program Files\Android\Android Studio\jbr",
    "C:\Program Files\Java\jdk*",
    "C:\Program Files\Eclipse Adoptium\jdk*",
    "C:\Program Files\Microsoft\jdk*",
    "C:\Program Files\Zulu\*",
    "C:\Program Files\BellSoft\*",
    "D:\Android\Android Studio\jbr",
    "D:\Android\jbr"
)

$foundJavaHome = $null
foreach ($pattern in $jdkCandidates) {
    $matches = Get-Item -Path $pattern -ErrorAction SilentlyContinue
    foreach ($item in $matches) {
        if (Test-Path "$($item.FullName)\bin\java.exe") {
            $foundJavaHome = $item.FullName
            break
        }
    }
    if ($foundJavaHome) { break }
}

if (-not $foundJavaHome) {
    $javaExe = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($javaExe) {
        $binDir = Split-Path -Parent $javaExe.Source
        $potentialHome = Split-Path -Parent $binDir
        if (Test-Path "$potentialHome\bin\javac.exe") {
            $foundJavaHome = $potentialHome
        }
    }
}

if ($foundJavaHome) {
    $env:JAVA_HOME = $foundJavaHome
    Write-Host "[+] JAVA_HOME auto-set to: $foundJavaHome" -ForegroundColor Green
} else {
    Write-Host "[-] Could not find a JDK automatically." -ForegroundColor Red
    exit 1
}

# 2. Locate ADB from local.properties (D:\Android\Sdk)
$sdkAdb = "D:\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $sdkAdb)) {
    $sdkAdb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
}
if (-not (Test-Path $sdkAdb)) {
    $adbCmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($adbCmd) { $sdkAdb = $adbCmd.Source }
}

if (Test-Path $sdkAdb) {
    Write-Host "[+] ADB found at: $sdkAdb" -ForegroundColor Green
    $adbDir = Split-Path -Parent $sdkAdb
    $env:PATH = "$adbDir;$env:PATH"
} else {
    Write-Host "[!] Warning: adb.exe not found at standard paths." -ForegroundColor Yellow
}

# 3. Route Gradle cache to D:\Android\.gradle (Bypasses C:\Users\Ayush permission lock completely!)
$gradleHome = "D:\Android\.gradle"
$env:GRADLE_USER_HOME = $gradleHome
Write-Host "[+] GRADLE_USER_HOME routed to: $gradleHome" -ForegroundColor Green

$distDir = "$gradleHome\wrapper\dists\gradle-9.4.1-bin\arn2x92ynaizyzdaamcbpbhtj"
if (-not (Test-Path $distDir)) {
    New-Item -ItemType Directory -Path $distDir -Force | Out-Null
}

$zipPath = "$distDir\gradle-9.4.1-bin.zip"
$zipNeedsDownload = $true
if (Test-Path $zipPath) {
    $size = (Get-Item $zipPath).Length
    if ($size -gt 100000000) {
        $zipNeedsDownload = $false
        Write-Host "[+] Gradle 9.4.1 zip already present ($([math]::round($size / 1MB, 1)) MB)" -ForegroundColor Green
    } else {
        Remove-Item $zipPath -Force -ErrorAction SilentlyContinue
    }
}

if ($zipNeedsDownload) {
    Write-Host "`n=== Downloading Gradle 9.4.1 to D:\ drive (with progress) ===" -ForegroundColor Cyan
    curl.exe -L --progress-bar -o "$zipPath" "https://services.gradle.org/distributions/gradle-9.4.1-bin.zip"
    Write-Host "[+] Download complete!" -ForegroundColor Green
}

# 4. Assemble Debug APK
Write-Host "`n=== Building Standalone APK with Gradle ===" -ForegroundColor Cyan
Set-Location "d:\Dhruva_168-main\app\android"
.\gradlew assembleDebug

if ($LASTEXITCODE -eq 0) {
    Write-Host "`n=== Build Succeeded! Installing to Phone... ===" -ForegroundColor Green
    if (Test-Path $sdkAdb) {
        & $sdkAdb install -r app\build\outputs\apk\debug\app-debug.apk
        Write-Host "`n[SUCCESS] Installed fresh APK on phone! You can now unplug and test outside." -ForegroundColor Green
    } else {
        Write-Host "`nAPK is ready at: d:\Dhruva_168-main\app\android\app\build\outputs\apk\debug\app-debug.apk" -ForegroundColor Green
    }
} else {
    Write-Host "`n[!] Gradle build encountered an error. See output above." -ForegroundColor Red
}
