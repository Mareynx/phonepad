<#
.SYNOPSIS
    Starts the PhonePad DS4 PC Host and opens the live web dashboard.
.EXAMPLE
    .\start_phonepad.ps1
    .\start_phonepad.ps1 -Slots 4 -UdpPort 42420 -HttpPort 8080
    .\start_phonepad.ps1 -Mock -NoBrowser
#>
param(
    [int]$UdpPort = 42420,
    [int]$DiscoveryPort = 42421,
    [int]$HttpPort = 8080,
    [int]$Slots = 4,
    [switch]$Mock,
    [switch]$NoBrowser
)

$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
$mainPy = Join-Path $root "pc_host\main.py"

if (-not (Get-Command python -ErrorAction SilentlyContinue)) {
    Write-Error "Python was not found in PATH."
    exit 1
}

# Gentle reminder if Private LAN firewall rules haven't been added yet
$fwRule = Get-NetFirewallRule -DisplayName "PhonePad UDP Gamepad ($UdpPort)" -ErrorAction SilentlyContinue
if (-not $fwRule) {
    Write-Host "[Tip] If your phone cannot see this PC over Wi-Fi, run once:" -ForegroundColor Yellow
    Write-Host "      .\scripts\setup_windows.ps1" -ForegroundColor DarkYellow
    Write-Host ""
}

$argsList = @(
    $mainPy,
    "--port", $UdpPort,
    "--discovery-port", $DiscoveryPort,
    "--http-port", $HttpPort,
    "--slots", $Slots
)
if ($Mock) { $argsList += "--mock" }
if ($NoBrowser) { $argsList += "--no-browser" }

Write-Host "Starting PhonePad DS4 Host (http://localhost:$HttpPort) — press Ctrl+C to stop..." -ForegroundColor Cyan
& python @argsList
exit $LASTEXITCODE
