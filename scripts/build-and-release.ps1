$ErrorActionPreference = "Stop"

$projectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    $jbr = "C:\Program Files\Android\Android Studio\jbr"
    if (Test-Path $jbr) {
        $env:JAVA_HOME = $jbr
    }

    Write-Host "[1/3] Running Gradle :app:assembleDebug..."
    & "$projectRoot\gradlew.bat" :app:assembleDebug
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build failed with exit code $LASTEXITCODE"
    }

    $srcApk = Join-Path $projectRoot "app\build\outputs\apk\debug\app-debug.apk"
    if (-not (Test-Path $srcApk)) {
        throw "Built APK not found at $srcApk"
    }

    $ts = Get-Date -Format "yyMMddHHmmss"
    $apkName = "sms$ts.apk"

    Write-Host "[2/3] Copying $apkName to OneDrive..."
    $oneDriveDir = "C:\Users\kfyan\OneDrive\other"
    New-Item -ItemType Directory -Force -Path $oneDriveDir | Out-Null
    $oneDriveDest = Join-Path $oneDriveDir $apkName
    Copy-Item -Path $srcApk -Destination $oneDriveDest -Force

    Write-Host "[3/3] Uploading $apkName to Google Drive backup folder..."
    $gdriveFolderId = "107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit"
    if (Get-Command gdrive -ErrorAction SilentlyContinue) {
        gdrive mutate upload $oneDriveDest --mime-type "application/vnd.android.package-archive" --parent $gdriveFolderId
        if ($LASTEXITCODE -ne 0) {
            throw "Google Drive upload failed with exit code $LASTEXITCODE"
        }
    } else {
        Write-Warning "gdrive CLI not found in current shell PATH; skipped Google Drive upload."
    }

    Get-Item $oneDriveDest | Select-Object FullName, Length, LastWriteTime
} finally {
    Pop-Location
}
