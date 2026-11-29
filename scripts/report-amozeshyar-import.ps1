param(
    [string]$InputDirectory = (Join-Path $env:USERPROFILE 'Downloads'),
    [string]$ReportPath = (Join-Path $env:TEMP 'uniclass-amozeshyar-import-report.json')
)

$javaExe = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { (Get-Command java -ErrorAction SilentlyContinue).Source }
if (-not $javaExe -or -not (Test-Path -LiteralPath $javaExe)) {
    throw 'برای اجرای گزارش، JDK 17 نصب و متغیر JAVA_HOME تنظیم باشد.'
}
$javaVersion = (& $javaExe -version 2>&1 | Out-String)
if ($javaVersion -notmatch 'version\s+"17(?:\.|\")') {
    throw 'این پروژه برای اجرای تست به JDK 17 نیاز دارد. JAVA_HOME را روی JDK 17 تنظیم کنید.'
}

$resolvedDirectory = (Resolve-Path -LiteralPath $InputDirectory -ErrorAction Stop).Path
$androidDirectory = Join-Path $PSScriptRoot '..\android'
$wrapper = Join-Path $androidDirectory 'gradlew.bat'
$asciiWrapperDirectory = Join-Path $env:TEMP "uniclass-gradle-wrapper-$PID"
$gradleLogPath = Join-Path $env:TEMP "uniclass-import-test-$PID.log"

$gradleArguments = @(
    '--no-daemon', '--console', 'plain', ':app:testDebugUnitTest',
    '--tests', 'com.mhkprog.uniclass.AmozeshyarImportReportTest',
    "-PeclassImportFixturesDir=$resolvedDirectory",
    "-PeclassImportReportPath=$ReportPath"
)

Push-Location $androidDirectory
try {
    if (Test-Path -LiteralPath $wrapper) {
        New-Item -ItemType Directory -Force -Path (Join-Path $asciiWrapperDirectory 'gradle\wrapper') | Out-Null
        Copy-Item -LiteralPath $wrapper -Destination $asciiWrapperDirectory -Force
        Copy-Item -LiteralPath (Join-Path $androidDirectory 'gradle\wrapper\gradle-wrapper.jar'),(Join-Path $androidDirectory 'gradle\wrapper\gradle-wrapper.properties') `
            -Destination (Join-Path $asciiWrapperDirectory 'gradle\wrapper') -Force
        & (Join-Path $asciiWrapperDirectory 'gradlew.bat') @gradleArguments *> $gradleLogPath
    }
    elseif (Get-Command gradle -ErrorAction SilentlyContinue) {
        & gradle @gradleArguments *> $gradleLogPath
    }
    else {
        throw 'Gradle پیدا نشد. پروژهٔ android را در Android Studio باز کنید یا Gradle 8.9 را نصب کنید.'
    }
    if ($LASTEXITCODE -ne 0) {
        Get-Content -LiteralPath $gradleLogPath -Tail 50 | Write-Host
        throw "اجرای تست واردکردن فایل‌ها ناموفق بود (کد $LASTEXITCODE). گزارش خطا: $gradleLogPath"
    }
}
finally {
    Pop-Location
}

if (-not (Test-Path -LiteralPath $ReportPath)) {
    throw "فایل گزارش ساخته نشد: $ReportPath"
}

$results = Get-Content -LiteralPath $ReportPath -Raw -Encoding utf8 | ConvertFrom-Json
Get-Content -LiteralPath $gradleLogPath | Select-String 'IMPORT_RESULT\||Import report written to:' | ForEach-Object { Write-Host $_.Line }
Write-Host ("گزارش استخراج {0} فایل در {1}" -f $results.Count, $ReportPath)
$results | Select-Object file, success, courses, meetings, coursesWithoutTime, message | Format-Table -AutoSize

$problems = @($results | Where-Object { -not $_.success })
if ($problems.Count -gt 0) {
    Write-Warning "$($problems.Count) فایل قابل استخراج نبود. جزئیات در گزارش آمده است؛ PDF اسکن‌شده یا فایل بدون جدول دروس ممکن است پشتیبانی نشود."
}
