# Package a prepared embedded Python runtime plus sidecar.py into runtime.zip.
# ASCII only (Windows PowerShell 5.1 reads BOM-less .ps1 as ANSI).
#
# Usage (Windows):
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\package-smlib-runtime.ps1 `
#       -PythonDir .dsh-tmp\embed-slim -OutZip .dsh-tmp\smlib-runtime-win-x64.zip
# For a prepared Linux/macOS bundle, pass -PythonDir pointing at the directory that
# contains python3/python and pass -OutZip with the target platform in the filename.
param(
    [Parameter(Mandatory = $true)][string]$PythonDir,
    [string]$OutZip = '.dsh-tmp\smlib-runtime-win-x64.zip',
    [string]$Sidecar = '',
    [string]$PythonExecutable = ''
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $Sidecar) { $Sidecar = $root + '\tools\smlibpy-backend\sidecar.py' }
if (-not (Test-Path $PythonDir)) { throw "PythonDir does not exist: $PythonDir" }
$pythonDirAbs = (Resolve-Path $PythonDir).Path
if (-not $PythonExecutable) {
    foreach ($candidate in @('python.exe', 'python3', 'python')) {
        if (Test-Path (Join-Path $pythonDirAbs $candidate)) {
            $PythonExecutable = $candidate
            break
        }
    }
}
if (-not $PythonExecutable) {
    throw "python.exe/python3/python not found in PythonDir: $pythonDirAbs"
}
if (-not (Test-Path (Join-Path $pythonDirAbs $PythonExecutable))) {
    throw "Python executable not found in PythonDir: $PythonExecutable"
}
if (-not (Test-Path $Sidecar)) { throw "sidecar.py not found: $Sidecar" }
$outAbs = [System.IO.Path]::GetFullPath($OutZip)
$outParent = Split-Path -Parent $outAbs
if (-not (Test-Path $outParent)) { New-Item -ItemType Directory -Force -Path $outParent | Out-Null }
if (Test-Path $outAbs) { Remove-Item -Force $outAbs }

$stage = Join-Path $env:TEMP ('sablestopnow-smlib-stage-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $stage | Out-Null
try {
    Copy-Item -Path ($pythonDirAbs + '\*') -Destination $stage -Recurse -Force
    Copy-Item -Path $Sidecar -Destination (Join-Path $stage 'sidecar.py') -Force
    Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $outAbs -CompressionLevel Optimal -Force
    $info = Get-Item $outAbs
    Write-Host ('SMLIB_RUNTIME_ZIP=OK path=' + $info.FullName + ' bytes=' + $info.Length)
} finally {
    if (Test-Path $stage) { Remove-Item -Recurse -Force $stage -ErrorAction SilentlyContinue }
}
