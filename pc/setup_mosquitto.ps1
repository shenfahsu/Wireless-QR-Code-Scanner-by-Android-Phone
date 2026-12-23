# Run once in an ADMINISTRATOR PowerShell, after installing Mosquitto.
param(
    [string]$Dir = 'D:\AndroidDev\mosquitto',
    [string]$User = 'scanner'
)
$ErrorActionPreference = 'Stop'

$admin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
    ).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $admin) { throw 'Please run this in an administrator PowerShell.' }
if (-not (Test-Path "$Dir\mosquitto_passwd.exe")) { throw "Mosquitto not found in $Dir (use -Dir)." }

Write-Host "Choose a password for MQTT user '$User' (typed twice, not shown):"
& "$Dir\mosquitto_passwd.exe" -c "$Dir\passwd" $User
if ($LASTEXITCODE -ne 0) { throw 'Password was not set.' }
# mosquitto_passwd leaves the file readable by its creator only; the service runs as SYSTEM.
icacls "$Dir\passwd" /grant '*S-1-5-18:R' '*S-1-5-32-544:F' | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not let the service read the password file.' }

$conf = "$Dir\mosquitto.conf"
if ((Test-Path $conf) -and -not (Test-Path "$conf.orig")) { Copy-Item $conf "$conf.orig" }
@(
    'listener 1883'
    'allow_anonymous false'
    "password_file $Dir\passwd"
) | Set-Content $conf -Encoding ascii

if (-not (Get-NetFirewallRule -DisplayName 'Mosquitto wireless scanner' -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName 'Mosquitto wireless scanner' -Direction Inbound -Action Allow `
        -Protocol TCP -LocalPort 1883 -RemoteAddress LocalSubnet | Out-Null
}

Restart-Service mosquitto
Start-Sleep -Seconds 2
Get-Service mosquitto
Write-Host 'This PC address(es) - type one into the phone Setup tab:'
Get-NetIPAddress -AddressFamily IPv4 |
    Where-Object { $_.IPAddress -notmatch '^(127\.|169\.254\.)' } |
    Format-Table InterfaceAlias, IPAddress
