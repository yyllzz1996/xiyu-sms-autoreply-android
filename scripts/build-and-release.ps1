$ErrorActionPreference = "Stop"

$projectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    $jbr = "C:\Program Files\Android\Android Studio\jbr"
    if (Test-Path $jbr) {
        $env:JAVA_HOME = $jbr
    }

    Write-Host "[1/2] Running Gradle :app:assembleDebug..."
    & "$projectRoot\gradlew.bat" :app:assembleDebug
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build failed with exit code $LASTEXITCODE"
    }

    $apkDir = Join-Path $projectRoot "app\build\outputs\apk\debug"
    $srcApk = Join-Path $apkDir "app-debug.apk"
    if (-not (Test-Path $srcApk)) {
        throw "Built APK not found at $srcApk"
    }

    $ts = Get-Date -Format "yyMMddHHmmss"
    $apkName = "sms$ts.apk"
    $stagedApk = Join-Path $apkDir $apkName
    Copy-Item -Path $srcApk -Destination $stagedApk -Force

    try {
        Write-Host "[2/2] Uploading $apkName to Google Drive backup folder..."
        $gdriveFolderId = "107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit"
        $uploaded = $false
        for ($attempt = 1; $attempt -le 3; $attempt++) {
            gdrive mutate upload $stagedApk --mime-type "application/vnd.android.package-archive" --parent $gdriveFolderId
            if ($LASTEXITCODE -eq 0) {
                $uploaded = $true
                break
            }
            Write-Warning "Upload attempt $attempt failed, retrying in 3s..."
            Start-Sleep -Seconds 3
        }
        if (-not $uploaded) {
            throw "Google Drive upload failed after 3 attempts"
        }
    } finally {
        Remove-Item -Path $stagedApk -Force -ErrorAction SilentlyContinue
    }
} finally {
    Pop-Location
}
