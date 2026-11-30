param(
    [Parameter(Mandatory=$true)][string]$Receiver,
    [string]$Screenshots
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class CompanionWindow {
    [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hwnd, out Rect rect);
    [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hwnd, IntPtr dc, uint flags);
    [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr hwnd, uint msg, IntPtr wparam, IntPtr lparam);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hwnd);
    [DllImport("user32.dll")] public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll")] public static extern IntPtr GetDlgItem(IntPtr hwnd, int id);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)]
    public static extern IntPtr SendMessageTimeout(IntPtr hwnd, uint msg, IntPtr size,
        System.Text.StringBuilder text, uint flags, uint timeout, out IntPtr result);
}
'@

function Wait-Until([scriptblock]$Condition, [string]$Failure) {
    $until = [DateTime]::UtcNow.AddSeconds(8)
    while ([DateTime]::UtcNow -lt $until) {
        if (& $Condition) { return }
        Start-Sleep -Milliseconds 100
    }
    throw $Failure
}

function Send-Action([int]$Id) {
    if (-not [CompanionWindow]::PostMessage($window, 0x111, [IntPtr]$Id, [IntPtr]::Zero)) {
        throw "Could not invoke action $Id"
    }
}

function Caption([int]$Id) {
    $child = [CompanionWindow]::GetDlgItem($window, $Id)
    $name = New-Object Text.StringBuilder 128
    $result = [IntPtr]::Zero
    [void][CompanionWindow]::SendMessageTimeout($child, 0xD, [IntPtr]$name.Capacity, $name, 2, 400, [ref]$result)
    return $name.ToString()
}

function Save-Window([string]$Name) {
    if (-not $Screenshots) { return }
    $previousDpi = [CompanionWindow]::SetThreadDpiAwarenessContext([IntPtr](-4))
    try {
        $rect = New-Object CompanionWindow+Rect
        if (-not [CompanionWindow]::GetWindowRect($window, [ref]$rect)) { throw 'Cannot get window bounds' }
        $bitmap = New-Object Drawing.Bitmap ($rect.Right - $rect.Left), ($rect.Bottom - $rect.Top)
        $graphics = [Drawing.Graphics]::FromImage($bitmap)
        try {
            $dc = $graphics.GetHdc()
            try {
                if (-not [CompanionWindow]::PrintWindow($window, $dc, 2)) { throw 'Cannot render the companion window' }
            } finally { $graphics.ReleaseHdc($dc) }
            $bitmap.Save((Join-Path $work.FullName "$Name.png"), [Drawing.Imaging.ImageFormat]::Png)
        } finally { $graphics.Dispose(); $bitmap.Dispose() }
    } finally { [void][CompanionWindow]::SetThreadDpiAwarenessContext($previousDpi) }
}

$directory = if ($Screenshots) { $Screenshots } else { '.tools/companion-test' }
$work = New-Item -ItemType Directory -Force $directory
$udp = New-Object Net.Sockets.UdpClient 0
$port = $udp.Client.LocalEndPoint.Port
$udp.Dispose()
$launch = New-Object Diagnostics.ProcessStartInfo
$launch.FileName = (Resolve-Path $Receiver).Path
$launch.Arguments = "--tray 127.0.0.1:$port"
$launch.UseShellExecute = $false
$launch.CreateNoWindow = $true
$launch.EnvironmentVariables['LOCALAPPDATA'] = Join-Path $work.FullName ([guid]::NewGuid().ToString('N'))
$process = [Diagnostics.Process]::Start($launch)
try {
    Wait-Until { $process.Refresh(); $process.MainWindowHandle -ne [IntPtr]::Zero } 'Companion window did not open'
    $window = $process.MainWindowHandle
    Wait-Until { (Caption 20) -eq 'Pause input' } 'Overview actions were not initialized'
    Save-Window 'overview'
    Send-Action 20
    Wait-Until { (Caption 20) -eq 'Resume input' } 'Pause did not update the visible action'
    Send-Action 11
    Wait-Until { [CompanionWindow]::IsWindowVisible([CompanionWindow]::GetDlgItem($window, 21)) } 'Pairing screen did not open'
    Save-Window 'pairing'
    Send-Action 14
    Wait-Until { [CompanionWindow]::IsWindowVisible([CompanionWindow]::GetDlgItem($window, 24)) } 'Preferences did not open'
    $appearance = Caption 24
    Send-Action 24
    Wait-Until { (Caption 24) -ne $appearance } 'Appearance change was not applied'
    Wait-Until { (Caption 24) -match 'Dark' } 'Dark theme is unavailable'
    Save-Window 'preferences-dark'
    Send-Action 24
    Wait-Until { (Caption 24) -match 'Light' } 'Light theme is unavailable'
    Save-Window 'preferences-light'
    [void][CompanionWindow]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
    Wait-Until { -not [CompanionWindow]::IsWindowVisible($window) } 'Closing the settings window did not hide it'
    if ($process.HasExited) { throw 'Closing the settings window stopped the agent' }
    Send-Action 27
    if (-not $process.WaitForExit(5000) -or $process.ExitCode -ne 0) { throw 'Tray exit did not stop the agent cleanly' }
    Write-Output 'Windows companion navigation, pause, appearance, tray close and exit passed'
} finally {
    if (-not $process.HasExited) { $process.Kill(); $process.WaitForExit() }
    $process.Dispose()
}
