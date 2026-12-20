# Offline full-source type check + GUI/outline self-checks, WITHOUT invoking Gradle.
#
# Replaces the old mate-geometry harness runner (P5 removed the old mate/coupling
# implementation and tools/MateFramesCheck.java; new mate logic is covered by
# PartDataCheck via verify-all.ps1).
#
# Requires the project to have been built at least once (for the merged jar and
# client legacy classpath file).
# ASCII only: PowerShell 5.1 reads a BOM-less .ps1 as ANSI.
param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$GradleCache = (Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1')
)

$ErrorActionPreference = 'Continue'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$out = Join-Path ([System.IO.Path]::GetTempPath()) 'typecheck-out-nogradle'

if (-not $Jdk -or -not (Test-Path (Join-Path $Jdk 'bin\javac.exe'))) {
    throw "JDK 21 not found. Set `$env:JAVA_HOME or pass -Jdk <path>."
}
$classesDir = Join-Path $root 'build\classes\java\main'
if (-not (Test-Path $classesDir)) {
    throw "project classes missing - run gradlew build first."
}

$parts = New-Object System.Collections.Generic.List[string]
$parts.Add($classesDir)
$merged = Join-Path $root 'build\moddev\artifacts\neoforge-21.1.248-merged.jar'
if (Test-Path $merged) { $parts.Add($merged) }

$cpFile = Join-Path $root 'build\moddev\clientLegacyClasspath.txt'
if (Test-Path $cpFile) {
    Get-Content $cpFile | Where-Object { $_.Trim() -ne '' } | ForEach-Object { $parts.Add($_.Trim()) }
}
Get-ChildItem (Join-Path $root 'lib') -Filter '*.jar' -ErrorAction SilentlyContinue |
    ForEach-Object { $parts.Add($_.FullName) }
foreach ($g in @('dev.ryanhcode.sable', 'dev.ryanhcode.sable-companion', 'dev.simulated_team.simulated',
                 'org.joml', 'org.jetbrains', 'io.github.llamalad7')) {
    $d = Join-Path $GradleCache $g
    if (-not (Test-Path $d)) { continue }
    Get-ChildItem $d -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } |
        ForEach-Object { $parts.Add($_.FullName) }
}
$cp = (($parts | Select-Object -Unique) -join ';')
$cpNoClasses = (($parts | Select-Object -Unique | Where-Object { $_ -ne $classesDir }) -join ';')

$javac = Join-Path $Jdk 'bin\javac.exe'
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $out | Out-Null

# Pass 1: full-source type check. Compiles EVERY mod source into a scratch dir.
$srcRoot = Join-Path $root 'src\main\java'
$full = Join-Path ([System.IO.Path]::GetTempPath()) 'typecheck-full'
Remove-Item -Recurse -Force $full -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $full | Out-Null

$sources = @(Get-ChildItem $srcRoot -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$argFile = Join-Path ([System.IO.Path]::GetTempPath()) 'typecheck-sources.txt'
Set-Content -Path $argFile -Value ($sources | ForEach-Object { '"' + ($_ -replace '\\', '\\') + '"' }) -Encoding ASCII
Get-ChildItem (Join-Path $root 'build\generated') -Recurse -Filter '*.java' -ErrorAction SilentlyContinue |
    ForEach-Object { Add-Content -Path $argFile -Value ('"' + ($_.FullName -replace '\\', '\\') + '"') }

Write-Host "=== pass 1: full type check ($($sources.Count) sources) ==="
$fullLog = Join-Path ([System.IO.Path]::GetTempPath()) 'typecheck-full.log'
& $javac -encoding UTF-8 -nowarn -cp $cpNoClasses -d $full "@$argFile" 2>&1 | Tee-Object -FilePath $fullLog
$fullExit = $LASTEXITCODE
if ($fullExit -eq 0) {
    Write-Host "FULL_TYPECHECK=OK"
} else {
    $errCount = (Select-String -Path $fullLog -Pattern 'error:|错误:' -ErrorAction SilentlyContinue).Count
    Write-Host "FULL_TYPECHECK=FAILED errors=$errCount"
}
if ($fullExit -ne 0) {
    Write-Host "NOTE: full type check failed - see $fullLog"
    exit 2
}

$code = 0

# Pass 2: GUI self-check harness.
Write-Host "=== pass 2: GUI self-check harness ==="
& $javac -encoding UTF-8 -nowarn -cp "$full;$cp" -d $out `
    (Join-Path $root 'tools\GuiLintCheck.java') 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Host "GUI_LINT=COMPILE_FAILED"
    $code = 3
} else {
    & (Join-Path $Jdk 'bin\java.exe') "-Dfile.encoding=UTF-8" -cp "$full;$out;$cp" com.ovo.sablestopnow.tools.GuiLintCheck 2>&1
    $lintExit = $LASTEXITCODE
    Write-Host "GUI_LINT_HARNESS_EXIT=$lintExit"
    if ($lintExit -ne 0 -and $code -eq 0) { $code = $lintExit }
}

# Pass 3: model-outline geometry assertions.
Write-Host "=== pass 3: outline geometry harness ==="
& $javac -encoding UTF-8 -nowarn -cp "$full;$cp" -d $out `
    (Join-Path $root 'tools\OutlineCheck.java') 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Host "OUTLINE_CHECK=COMPILE_FAILED"
    if ($code -eq 0) { $code = 4 }
} else {
    & (Join-Path $Jdk 'bin\java.exe') "-Dfile.encoding=UTF-8" -cp "$full;$out;$cp" com.ovo.sablestopnow.tools.OutlineCheck 2>&1
    $outlineExit = $LASTEXITCODE
    Write-Host "OUTLINE_CHECK_EXIT=$outlineExit"
    if ($outlineExit -ne 0 -and $code -eq 0) { $code = $outlineExit }
}

exit $code
