function Resolve-ReactorImage([string] $Image) {
    $id = (& docker image inspect --format '{{.Id}}' $Image 2>$null) -join ''
    if ($LASTEXITCODE -ne 0) {
        Invoke-Checked docker @('pull', $Image) $ProjectRoot | Out-Null
        $id = (& docker image inspect --format '{{.Id}}' $Image 2>&1) -join ''
    }
    if ($LASTEXITCODE -ne 0 -or $id -notmatch '^sha256:[a-f0-9]{64}$') { throw "Cannot resolve immutable image identity: $Image" }
    return $id
}

function Start-ReactorObserver([string] $Target) {
    $name = "$Target-observer"
    $directory = Join-Path $Results ("observer-$Target-" + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $directory | Out-Null
    if ($IsLinux) { & chmod 0777 $directory }
    $ObserverDirectories[$Target] = $directory
    $args = @('run', '-d', '--name', $name, '--network', 'none', '--pid', "container:$Target",
        '--memory', '64m', '--cpus', '0.25', '--cap-drop', 'ALL', '--cap-add', 'SYS_PTRACE', '--security-opt', 'no-new-privileges',
        '--mount', "type=bind,src=$ScriptDir,dst=/observer,readonly",
        '--mount', "type=bind,src=$directory,dst=/evidence", '--entrypoint', 'python3')
    if ($OrchestratorCpuSet) { $args += @('--cpuset-cpus', $OrchestratorCpuSet) }
    $args += @($ObserverImageId, '/observer/proc_observer.py', '--pid', '1', '--output', '/evidence',
        '--interval', '1', '--duration', '7200', '--stop-file', '/evidence/stop')
    Invoke-Checked docker $args $ProjectRoot | Out-Null
    $deadline = [datetime]::UtcNow.AddSeconds(20)
    while (-not (Test-Path (Join-Path $directory 'latest.json'))) {
        if (Test-Path (Join-Path $directory 'observer-error.json')) { throw (Get-Content -Raw (Join-Path $directory 'observer-error.json')) }
        $running = (& docker inspect -f '{{.State.Running}}' $name 2>$null) -join ''
        if ($running -eq 'false') {
            $logs = (& docker logs $name 2>&1) -join "`n"
            throw "Observer exited before first sample ($name): $logs"
        }
        if ([datetime]::UtcNow -ge $deadline) {
            $logs = (& docker logs $name 2>&1) -join "`n"
            throw "Observer did not start: $name`n$logs"
        }
        Start-Sleep -Milliseconds 200
    }
    [void](Get-ReactorObserverSample $Target)
}

function Get-ReactorObserverSample([string] $Target) {
    if (-not $ObserverDirectories.ContainsKey($Target)) { throw "Missing external observer: $Target" }
    $directory = $ObserverDirectories[$Target]
    if (Test-Path (Join-Path $directory 'observer-error.json')) { throw (Get-Content -Raw (Join-Path $directory 'observer-error.json')) }
    $sample = Get-Content -Raw (Join-Path $directory 'latest.json') | ConvertFrom-Json
    $age = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() / 1000.0 - $sample.epoch
    if ($age -gt 3 -or $age -lt -1) { throw "Stale observer or clock mismatch for ${Target}: $age seconds" }
    return $sample
}

function Stop-ReactorObserver([string] $Target) {
    if (-not $ObserverDirectories.ContainsKey($Target)) { return }
    $directory = $ObserverDirectories[$Target]
    New-Item -ItemType File -Path (Join-Path $directory 'stop') -Force | Out-Null
    $deadline = [datetime]::UtcNow.AddSeconds(4)
    while (-not (Test-Path (Join-Path $directory 'observer-complete.json')) -and [datetime]::UtcNow -lt $deadline) {
        if (Test-Path (Join-Path $directory 'observer-error.json')) { break }
        Start-Sleep -Milliseconds 200
    }
    & docker rm -f "$Target-observer" *> $null
    [void]$ObserverDirectories.Remove($Target)
}
