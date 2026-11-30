param(
    [Parameter(Mandatory=$true)][string]$Binary,
    [string]$Compiler = 'ISCC.exe',
    [string]$OutputDirectory
)

$ErrorActionPreference = 'Stop'
$manifest = Join-Path $PSScriptRoot '../Cargo.toml'
$versionLine = Select-String -LiteralPath $manifest -Pattern '^version = "(\d+\.\d+\.\d+)"$' | Select-Object -First 1
if (-not $versionLine) { throw 'No installer version found in the receiver manifest.' }
$appVersion = $versionLine.Matches[0].Groups[1].Value
$agent = (Resolve-Path -LiteralPath $Binary).Path
$iscc = (Get-Command $Compiler -ErrorAction Stop).Source
if (-not $OutputDirectory) { $OutputDirectory = Join-Path $PSScriptRoot '../../.tools/windows-installer' }
$outputDir = (New-Item -ItemType Directory -Force $OutputDirectory).FullName
& $iscc "/DAgentBinary=$agent" "/DAppVersion=$appVersion" "/O$outputDir" (Join-Path $PSScriptRoot 'air.iss')
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Get-Item -LiteralPath (Join-Path $outputDir "air-windows-x64-$appVersion-setup.exe")
