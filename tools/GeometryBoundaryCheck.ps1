# Geometry backend dependency boundary (S1).
# ASCII only: Windows PowerShell 5.1 reads BOM-less .ps1 files as ANSI.
#
# Rule: production code outside geometry/legacy must not reference the legacy
# geometry package (CSG / Manifold / PlanarMerge / FilletCutter / FilletGeom).
# Transitional exceptions for S1:
#   - geometry/GeometryRuntime.java: the single bootstrap that installs the backend
#   - sketch/Solid.java: old evaluator implementation; S2 moves its feature orchestration
#     into FeatureEvaluator and removes this exception
# All other callers must go through geometry.GeometryRuntime.backend().

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$srcRoot = $root + '\src\main\java\com\ovo\sablestopnow'
$legacyPrefix = 'geometry/legacy/'
$allow = @('geometry/GeometryRuntime.java', 'sketch/Solid.java')
$forbidden = 'com\.ovo\.sablestopnow\.geometry\.legacy\.|com\.ovo\.sablestopnow\.(client\.manifold|sketch\.csg)\.'

$violations = New-Object System.Collections.Generic.List[string]
$scanned = 0
Get-ChildItem $srcRoot -Recurse -Filter '*.java' | ForEach-Object {
    $rel = $_.FullName.Substring($srcRoot.Length + 1).Replace('\', '/')
    $scanned++
    if ($rel.StartsWith($legacyPrefix) -or ($allow -contains $rel)) {
        return
    }
    $text = Get-Content $_.FullName -Raw -Encoding UTF8
    $matches = [regex]::Matches($text, $forbidden)
    if ($matches.Count -gt 0) {
        $first = $matches[0].Value
        $violations.Add($rel + ' -> ' + $first)
    }
}

Write-Host ("  scanned java files: " + $scanned)
Write-Host ("  transitional exceptions: " + ($allow -join ', '))
if ($violations.Count -gt 0) {
    $violations | ForEach-Object { Write-Host ("  VIOLATION: " + $_) }
    Write-Host ("GEOMETRY_BOUNDARY=FAIL violations=" + $violations.Count)
    exit 1
}
Write-Host "GEOMETRY_BOUNDARY=OK"
exit 0
