<#
Tests start-callpilot.ps1 with stand-in programs in a temporary folder: no CallPilot, no reader, no secrets.
  powershell -ExecutionPolicy Bypass -File scripts\test-start-callpilot.ps1
#>
$ErrorActionPreference = "Stop"
$script = Join-Path $PSScriptRoot "start-callpilot.ps1"
$failures = 0

function Assert-True([bool]$ok, [string]$what) {
    if ($ok) { Write-Host "ok    $what" } else { Write-Host "FAIL  $what"; $script:failures++ }
}

function New-Root {
    $root = Join-Path ([IO.Path]::GetTempPath()) ("cp-sup-" + [guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Force (Join-Path $root "reader"), (Join-Path $root "data") | Out-Null
    return $root
}

function Invoke-Supervisor($root, [int]$seconds, [int]$max) {
    # The app stand-in crashes at once with exit code 3; the reader stand-in keeps running.
    & $script -Root $root -AppExe "cmd.exe" -AppArgs @("/c", "exit 3") `
        -ReaderExe "cmd.exe" -ReaderArgs @("/c", "ping -n 60 127.0.0.1 >nul") -Delays @(1, 2) -MaxPerHour $max `
        -RunSeconds $seconds | Out-Null
    return Get-Content (Join-Path $root "logs\supervisor.log")
}

# 1. Crashes are restarted with growing waits, at most MaxPerHour times; the running reader is left alone.
$root = New-Root
$log = Invoke-Supervisor $root 14 3
$starts = @($log | Where-Object { $_ -match "Started CallPilot" }).Count
Assert-True ($starts -eq 4) "CallPilot started once and restarted 3 times (found $starts starts)"
Assert-True (@($log | Where-Object { $_ -match "Restarting CallPilot in 1 s" }).Count -eq 1) "first wait 1 s"
Assert-True (@($log | Where-Object { $_ -match "Restarting CallPilot in 2 s" }).Count -eq 2) "later waits 2 s"
Assert-True (@($log | Where-Object { $_ -match "Not restarting CallPilot: 3 restarts in the last hour" }).Count -eq 1) "gives up after the limit"
Assert-True (@($log | Where-Object { $_ -match "exit code 3" }).Count -ge 1) "shows the exit code"
Assert-True (@($log | Where-Object { $_ -match "Started reader" }).Count -eq 1) "reader started once"
Assert-True (@($log | Where-Object { $_ -match "Stopped reader" }).Count -eq 1) "reader stopped with the supervisor"
Remove-Item -Recurse -Force $root

# 2. With Angel One login blocked, a crashed CallPilot is not restarted.
$root = New-Root
Set-Content (Join-Path $root "data\angel-login-blocked.txt") "blocked for the test"
$log = Invoke-Supervisor $root 6 5
Assert-True (@($log | Where-Object { $_ -match "Started CallPilot" }).Count -eq 1) "blocked: started once only"
Assert-True (@($log | Where-Object { $_ -match "Not restarting CallPilot: Angel One login is blocked" }).Count -eq 1) "blocked: says why"
Remove-Item -Recurse -Force $root

if ($failures -gt 0) { Write-Host "$failures FAILED"; exit 1 }
Write-Host "All supervisor tests passed."
