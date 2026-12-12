<#
.SYNOPSIS
    PhonePad Windows Setup Helper — installs ViGEmBus v1.22.0, Python dependencies,
    and Windows Defender Firewall rules for Private LAN Wi-Fi play.
#>
param(
    [int]$UdpPort = 42420,
    [int]$DiscoveryPort = 42421,
    [int]$HttpPort = 8080,
    [switch]$SkipViGEm,
    [switch]$SkipFirewall
)

$ErrorActionPreference = "Stop"

function Test-IsAdmin {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

Write-Host "=== PhonePad Windows Setup ===" -ForegroundColor Cyan

# 1. Check Python dependencies
Write-Host "[1/3] Checking Python dependencies (vgamepad, qrcode, tornado)..." -ForegroundColor Yellow
python -m pip install --upgrade --quiet vgamepad qrcode tornado
if ($LASTEXITCODE -ne 0) {
    Write-Warning "pip install returned exit code $LASTEXITCODE"
} else {
    Write-Host "  Python dependencies ready." -ForegroundColor Green
}

# Require elevation for ViGEmBus driver & Firewall rules
if (-not (Test-IsAdmin)) {
    Write-Host ""
    Write-Host "Administrator privileges are required to install ViGEmBus and add Windows Firewall rules." -ForegroundColor Yellow
    Write-Host "Relaunching elevated PowerShell prompt..." -ForegroundColor Yellow
    $argList = @(
        "-NoProfile",
        "-ExecutionPolicy", "Bypass",
        "-File", "`"$PSCommandPath`"",
        "-UdpPort", $UdpPort,
        "-DiscoveryPort", $DiscoveryPort,
        "-HttpPort", $HttpPort
    )
    if ($SkipViGEm) { $argList += "-SkipViGEm" }
    if ($SkipFirewall) { $argList += "-SkipFirewall" }
    Start-Process powershell.exe -Verb RunAs -ArgumentList $argList -Wait
    exit 0
}

# 2. Install ViGEmBus v1.22.0 if not already installed
if (-not $SkipViGEm) {
    Write-Host "[2/3] Checking ViGEmBus kernel driver..." -ForegroundColor Yellow
    $driver = Get-WmiObject Win32_SystemDriver | Where-Object { $_.Name -match "ViGEmBus" }
    if ($driver) {
        Write-Host "  ViGEmBus is already installed ($($driver.State))." -ForegroundColor Green
    } else {
        Write-Host "  Installing ViGEm.ViGEmBus via winget..." -ForegroundColor Cyan
        winget install --id ViGEm.ViGEmBus --exact --accept-package-agreements --accept-source-agreements
        if ($LASTEXITCODE -ne 0) {
            Write-Warning "winget install returned $LASTEXITCODE. You can also download ViGEmBus_1.22.0_x64_x86_arm64.exe from https://github.com/nefarius/ViGEmBus/releases"
        } else {
            Write-Host "  ViGEmBus installed successfully." -ForegroundColor Green
        }
    }
}

# 3. Add Windows Firewall inbound rules (Private profile)
if (-not $SkipFirewall) {
    Write-Host "[3/3] Configuring Windows Defender Firewall (Private LAN)..." -ForegroundColor Yellow
    $rules = @(
        @{ Name = "PhonePad UDP Gamepad ($UdpPort)"; Protocol = "UDP"; Port = $UdpPort },
        @{ Name = "PhonePad UDP Discovery ($DiscoveryPort)"; Protocol = "UDP"; Port = $DiscoveryPort },
        @{ Name = "PhonePad Dashboard & APK ($HttpPort)"; Protocol = "TCP"; Port = $HttpPort }
    )
    foreach ($r in $rules) {
        $existing = Get-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue
        if ($existing) {
            Write-Host "  Rule exists: $($r.Name)" -ForegroundColor DarkGray
        } else {
            New-NetFirewallRule `
                -DisplayName $r.Name `
                -Direction Inbound `
                -Action Allow `
                -Protocol $r.Protocol `
                -LocalPort $r.Port `
                -Profile Private `
                -Description "Allow PhonePad Android controllers on local Wi-Fi LAN" | Out-Null
            Write-Host "  Added rule: $($r.Name)" -ForegroundColor Green
        }
    }
}

Write-Host ""
Write-Host "Setup complete! Start PhonePad with:" -ForegroundColor Green
Write-Host "  python `"$PSScriptRoot\..\pc_host\main.py`"" -ForegroundColor White
