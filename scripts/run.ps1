param(
    [ValidateRange(1, 65535)]
    [int]$Port = 8080,
    [string]$DataDir = ''
)

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($DataDir)) {
    $DataDir = Join-Path $root 'data'
}
& (Join-Path $PSScriptRoot 'build.ps1')
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

$javaArgs = @(
    '-cp', (Join-Path $root 'build/classes'), 'opd.App',
    '--port', $Port,
    '--data-dir', $DataDir,
    '--web-dir', (Join-Path $root 'web')
)
& java @javaArgs
exit $LASTEXITCODE
