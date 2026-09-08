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
    Write-Host "[-] Looking in C:\Program Files\Java..." -ForegroundColor Yellow
    Get-ChildItem "C:\Program Files\Java" -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "    Found folder: $($_.FullName)" }
    Write-Host "Please check what folder is inside C:\Program Files\Java and set JAVA_HOME." -ForegroundColor Red
    exit 1
}

# 2. Locate ADB from local.properties (D:\Android\Sdk) or standard SDK paths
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

# 3. Resolve Gradle lock directory permissions
$targetDistDir = "$env:USERPROFILE\.gradle\wrapper\dists\gradle-9.4.1-bin\arn2x92ynaizyzdaamcbpbhtj"
try {
    if (-not (Test-Path $targetDistDir)) {
        New-Item -ItemType Directory -Path $targetDistDir -Force -ErrorAction SilentlyContinue | Out-Null
    }
    Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists" -Filter "*.lck" -Recurse -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
    Write-Host "[+] Gradle wrapper directory initialized successfully" -ForegroundColor Green
} catch {
    Write-Host "[!] Using fallback Gradle directory on D: drive" -ForegroundColor Yellow
    $env:GRADLE_USER_HOME = "D:\Android\.gradle"
}

# 4. Assemble Debug APK
Write-Host "`n=== Building Standalone APK with Gradle ===" -ForegroundColor Cyan
Set-Location "d:\Dhruva_168-main\app\android"

# Try building, fall back to D:\Android\.gradle if C:\ is permission-locked
.\gradlew assembleDebug

if ($LASTEXITCODE -ne 0) {
    Write-Host "`n[!] Retrying with D:\Android\.gradle cache directory..." -ForegroundColor Yellow
    $env:GRADLE_USER_HOME = "D:\Android\.gradle"
    .\gradlew assembleDebug
}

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
