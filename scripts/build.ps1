$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$classes = Join-Path $root 'build/classes'
$sources = @(Get-ChildItem (Join-Path $root 'src/main/java') -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })

if ($sources.Count -eq 0) {
    throw 'No main Java sources found.'
}

New-Item -ItemType Directory -Force -Path $classes | Out-Null
& javac --release 17 -encoding UTF-8 -d $classes @sources
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

Write-Output "Build OK: $($sources.Count) Java files -> build/classes"
