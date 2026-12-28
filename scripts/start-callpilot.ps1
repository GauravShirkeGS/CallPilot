<#
Starts CallPilot and the channel reader, and restarts either one if it stops. Paper trading only.

  powershell -ExecutionPolicy Bypass -File scripts\start-callpilot.ps1

Before the first run:
  - Build the app once after every code change:  mvn package -DskipTests   (STS: Run As > Maven build..., goal
    "package -DskipTests"). The script runs the newest target\callpilot-*.jar.
  - For live prices, set ANGEL_API_KEY, ANGEL_CLIENT_CODE, ANGEL_PIN, ANGEL_TOTP_SECRET and CALLPILOT_FEED=angelone
    yourself as Windows user environment variables. This script never reads, prints or stores them; the app gets
    them from Windows like any program.
  - reader.py must have logged in once by hand (python reader.py), so its session exists.

Restarts: after a crash it waits 10 s, then 30 s, 60 s, 120 s, 300 s (the wait resets after 10 minutes of running),
and at most 5 restarts per hour for each program; after that it stops restarting that program and says so.
If Angel One login is blocked (data\angel-login-blocked.txt), CallPilot is not restarted after a crash: delete the
file only after checking why the logins were refused, then start the script again.
Logs: logs\supervisor.log and one log per start in logs\. Ctrl+C stops both programs.
#>
param(
    [string]$Root = (Split-Path -Parent $PSScriptRoot),
    [string]$AppExe = "java",
    [string[]]$AppArgs = @(),
    [string]$ReaderExe = "python",
    [string[]]$ReaderArgs = @("reader.py"),
    [int[]]$Delays = @(10, 30, 60, 120, 300),
    [int]$MaxPerHour = 5,
    [int]$StableSeconds = 600,
    [int]$RunSeconds = 0,
    [string]$BlockFile = ""
)

$ErrorActionPreference = "Stop"
$logs = Join-Path $Root "logs"
New-Item -ItemType Directory -Force $logs | Out-Null
$supervisorLog = Join-Path $logs "supervisor.log"
if ($BlockFile -eq "") { $BlockFile = Join-Path $Root "data\angel-login-blocked.txt" }

function Write-Line([string]$text) {
    $line = (Get-Date -Format "yyyy-MM-dd HH:mm:ss") + "  " + $text
    Write-Host $line
    Add-Content -Path $supervisorLog -Value $line -Encoding utf8
}

if ($AppArgs.Count -eq 0) {
    $jar = Get-ChildItem (Join-Path $Root "target") -Filter "callpilot-*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike "*.original" } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($null -eq $jar) {
        Write-Line "No target\callpilot-*.jar. Build it first: mvn package -DskipTests"
        exit 1
    }
    $AppArgs = @("-jar", $jar.FullName)
}

$programs = @(
    @{ Name = "CallPilot"; Exe = $AppExe; Args = $AppArgs; Dir = $Root; IsApp = $true },
    @{ Name = "reader"; Exe = $ReaderExe; Args = $ReaderArgs; Dir = (Join-Path $Root "reader"); IsApp = $false }
)
foreach ($p in $programs) {
    $p.Proc = $null; $p.Started = $null; $p.NextStart = Get-Date; $p.Attempt = 0
    $p.Restarts = New-Object System.Collections.ArrayList; $p.GaveUp = $false; $p.IsRestart = $false
}

function Start-Program($p) {
    $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
    $out = Join-Path $logs ("{0}-{1}.log" -f $p.Name.ToLower(), $stamp)
    $err = Join-Path $logs ("{0}-{1}.err.log" -f $p.Name.ToLower(), $stamp)
    if ($p.IsApp -and (Test-Path $BlockFile)) {
        Write-Line "Note: Angel One login is blocked ($BlockFile). CallPilot starts, but will not log in."
    }
    $p.Proc = Start-Process -FilePath $p.Exe -ArgumentList $p.Args -WorkingDirectory $p.Dir -NoNewWindow -PassThru `
        -RedirectStandardOutput $out -RedirectStandardError $err
    $null = $p.Proc.Handle # keeps the exit code readable after it stops
    $p.Started = Get-Date
    if ($p.IsRestart) { [void]$p.Restarts.Add($p.Started) }
    $p.NextStart = $null
    Write-Line ("Started {0} (process {1}), log {2}" -f $p.Name, $p.Proc.Id, $out)
}

$until = if ($RunSeconds -gt 0) { (Get-Date).AddSeconds($RunSeconds) } else { [datetime]::MaxValue }
Write-Line "Supervisor started. Paper trading only. Ctrl+C stops both programs."
try {
    while ((Get-Date) -lt $until) {
        $now = Get-Date
        foreach ($p in $programs) {
            if ($p.GaveUp) { continue }
            if ($null -ne $p.Proc -and -not $p.Proc.HasExited) {
                if ($p.Attempt -gt 0 -and ($now - $p.Started).TotalSeconds -ge $StableSeconds) { $p.Attempt = 0 }
                continue
            }
            if ($null -ne $p.Proc -and $null -eq $p.NextStart) {
                # It stopped: decide whether and when to restart it.
                Write-Line ("{0} stopped (exit code {1})." -f $p.Name, $p.Proc.ExitCode)
                $hourAgo = $now.AddHours(-1)
                foreach ($t in @($p.Restarts)) { if ($t -lt $hourAgo) { $p.Restarts.Remove($t) } }
                if ($p.Restarts.Count -ge $MaxPerHour) {
                    Write-Line ("Not restarting {0}: {1} restarts in the last hour. Check its log, then start the script again." -f $p.Name, $MaxPerHour)
                    $p.GaveUp = $true
                    continue
                }
                if ($p.IsApp -and (Test-Path $BlockFile)) {
                    Write-Line "Not restarting CallPilot: Angel One login is blocked ($BlockFile). Check why the logins were refused, delete the file, then start the script again."
                    $p.GaveUp = $true
                    continue
                }
                $delay = $Delays[[Math]::Min($p.Attempt, $Delays.Count - 1)]
                $p.Attempt++
                $p.NextStart = $now.AddSeconds($delay)
                $p.IsRestart = $true
                Write-Line ("Restarting {0} in {1} s." -f $p.Name, $delay)
            }
            if ($null -ne $p.NextStart -and $now -ge $p.NextStart) { Start-Program $p }
        }
        Start-Sleep -Milliseconds 500
    }
} finally {
    foreach ($p in $programs) {
        if ($null -ne $p.Proc -and -not $p.Proc.HasExited) {
            & taskkill.exe /PID $p.Proc.Id /T /F 2>&1 | Out-Null # the program and anything it started
            Write-Line ("Stopped {0}." -f $p.Name)
        }
    }
    Write-Line "Supervisor stopped."
}
