# Run elevated: installs Mosquitto silently, locks its folder, then runs setup_mosquitto.ps1.
$ErrorActionPreference = 'Stop'
$dir = 'D:\AndroidDev\mosquitto'
$log = "$PSScriptRoot\install.log"
Start-Transcript -Path $log -Force | Out-Null
try {
    if (-not (Test-Path "$dir\mosquitto.exe")) {
        Write-Host 'Installing Mosquitto...'
        $p = Start-Process 'D:\AndroidDev\downloads\mosquitto-2.1.4-install-windows-x64.exe' `
            -ArgumentList '/S', "/D=$dir" -Wait -PassThru
        if ($p.ExitCode -ne 0) { throw "Installer exit code $($p.ExitCode)" }
    }
    # The service runs as SYSTEM, so ordinary users must not be able to replace its files.
    icacls $dir /inheritance:r /grant '*S-1-5-32-544:(OI)(CI)F' '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-545:(OI)(CI)RX' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not set folder permissions.' }
    if (-not (Get-Service mosquitto -ErrorAction SilentlyContinue)) {
        & "$dir\mosquitto.exe" install
    }
    & "$PSScriptRoot\setup_mosquitto.ps1" -Dir $dir
    Write-Host 'SETUP-DONE'
}
catch {
    Write-Host "SETUP-FAILED: $($_.Exception.Message)"
}
Stop-Transcript | Out-Null
Read-Host 'Press Enter to close this window'
