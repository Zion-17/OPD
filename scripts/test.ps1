$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
& (Join-Path $PSScriptRoot 'build.ps1')
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

$testClasses = Join-Path $root 'build/test-classes'
$testSources = @(Get-ChildItem (Join-Path $root 'src/test/java') -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })

if ($testSources.Count -eq 0) {
    throw 'No Java test sources found.'
}

New-Item -ItemType Directory -Force -Path $testClasses | Out-Null
& javac --release 17 -encoding UTF-8 -cp (Join-Path $root 'build/classes') `
    -d $testClasses @testSources
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

$classpath = (Join-Path $root 'build/classes') + [IO.Path]::PathSeparator + $testClasses
& java '-Dfile.encoding=UTF-8' -cp $classpath opd.AllTests
exit $LASTEXITCODE
