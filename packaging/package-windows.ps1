[CmdletBinding()]
param(
    [string]$JarPath = "",
    [string]$LibDir = "",
    [string]$JdkHome = $env:ASCIIRENDERER_JDK25_HOME,
    [string]$WixBin = $env:ASCIIRENDERER_WIX_BIN,
    [string]$AppVersion = "1.0.0",
    [switch]$SkipBuild,
    [switch]$SkipInstaller
)

$ErrorActionPreference = "Stop"

$corePath = Join-Path $PSScriptRoot "package-windows.core.ps1"
if (-not (Test-Path -LiteralPath $corePath)) {
    throw "Missing packaging core script: $corePath"
}

$coreText = [System.IO.File]::ReadAllText(
    $corePath,
    [System.Text.Encoding]::UTF8
)

$previousRoot = $env:ASCIIRENDERER_PACKAGE_SCRIPT_ROOT
$env:ASCIIRENDERER_PACKAGE_SCRIPT_ROOT = $PSScriptRoot
$coreText = $coreText.Replace(
    '$PSScriptRoot',
    '$env:ASCIIRENDERER_PACKAGE_SCRIPT_ROOT'
)

try {
    $core = [ScriptBlock]::Create($coreText)
    & $core @PSBoundParameters
} finally {
    $env:ASCIIRENDERER_PACKAGE_SCRIPT_ROOT = $previousRoot
}
