param([string]$Receiver)

$ErrorActionPreference = 'Stop'
$source = Join-Path $PSScriptRoot '../app/src/main/java/org/jadoo/airmouse'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$classes = (New-Item -ItemType Directory -Force (Join-Path $root '.tools/validation-classes')).FullName
$javaSources = @('AirMouseMotion', 'Wire', 'Transport', 'KeyCommands', 'TouchpadGestures', 'MotionCalibration', 'Posture') |
    ForEach-Object { Join-Path $source "$_.java" }
$testSources = (Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.java' -File).FullName

javac -encoding UTF-8 --release 17 -d $classes @javaSources @testSources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

foreach ($test in @('AirMouseMotionTest', 'MonoInteractionTest', 'TransportSnapshotTest')) {
    java -cp $classes "org.jadoo.airmouse.$test"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

if ($Receiver) {
    $receiverPath = (Resolve-Path -LiteralPath $Receiver).Path
    java -cp $classes org.jadoo.airmouse.ProtocolIntegrationTest $receiverPath
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
