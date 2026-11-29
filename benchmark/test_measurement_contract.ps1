$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'gate_statistics.ps1')
. (Join-Path $PSScriptRoot 'measurement_contract.ps1')
$script:checks = 0
function Check([bool]$Value, [string]$Message) {
    if (-not $Value) { throw $Message }
    $script:checks++
}
function Reject([scriptblock]$Action, [string]$Message) {
    $failed = $false
    try { & $Action | Out-Null } catch { $failed = $true }
    Check $failed $Message
}
$valid = 'METRIC requests=100 duration_us=1000000 rps=100 p99_us=1250 connect=0 read=0 write=0 status=2 timeout=0'
$metric = Read-ReactorWrkMetric $valid
Check ($metric.useful_rps -eq 98 -and $metric.p99_ms -eq 1.25) 'Exact units/status accounting'
Assert-ReactorTransport $metric
$previousCulture = [Threading.Thread]::CurrentThread.CurrentCulture
try {
    [Threading.Thread]::CurrentThread.CurrentCulture = [Globalization.CultureInfo]::GetCultureInfo('tr-TR')
    Check ((Read-ReactorWrkMetric $valid).p99_ms -eq 1.25) 'Locale-independent parsing'
} finally { [Threading.Thread]::CurrentThread.CurrentCulture = $previousCulture }
foreach ($key in @('connect','read','write','timeout')) {
    Reject { Assert-ReactorTransport (Read-ReactorWrkMetric ($valid.Replace("$key=0", "$key=1"))) } "Ignored transport error: $key"
}
foreach ($text in @('', "$valid`n$valid", $valid.Replace('timeout=0',''), "$valid requests=100", $valid.Replace('p99_us=1250','p99_us=NaN'), $valid.Replace('rps=100','rps=99'), $valid.Replace('status=2','status=101'), $valid.Replace('status=2','status=-1'), $valid.Replace('status=2','status=1.2'), $valid.Replace('duration_us=1000000','duration_us=0'))) {
    Reject { Read-ReactorWrkMetric $text } 'Invalid wrk record accepted'
}
$samples = @(0..8 | ForEach-Object {
    [pscustomobject]@{epoch="$_"; rss_kib=$(if ($_ -eq 0) {102400} else {10240}); anon_kib=5000; dirty_kib=4000; threads=2;
        container_bytes=20MB; container_anon=10MB; cpu_usec=$_*100000; throttle_usec=$_*100; pid=42; process_start_ticks=123; cgroup_inode=50}
})
$window = Get-ReactorMemoryWindow -Samples $samples -Start 2 -End 7
Check ($window.lifecycle_sampled_peak_rss_mib -eq 100 -and $window.load_sampled_peak_rss_mib -eq 10) 'Startup/load peaks conflated'
Check ($window.load_median_container_mib -eq 20 -and $window.load_median_rss_mib -eq 10) 'Container/process scopes conflated'
Check ([math]::Abs($window.sampled_cpu_cores - 0.1) -lt 0.000001) 'CPU elapsed time mismatch'
Reject { Get-ReactorMemoryWindow -Samples @($samples[0],$samples[1],$samples[7],$samples[8]) -Start 0 -End 8 } 'Sampling gap accepted'
Reject { Get-ReactorMemoryWindow -Samples @($samples + $samples[8]) -Start 2 -End 7 } 'Duplicate timestamp accepted'
Reject { Get-ReactorMemoryWindow -Samples @($samples[0],$samples[1]) -Start 0 -End 1 } 'Missing samples accepted'
$bad = $samples | ConvertTo-Json | ConvertFrom-Json
$bad[4].rss_kib = 'invalid'
Reject { Get-ReactorMemoryWindow -Samples $bad -Start 2 -End 7 } 'Malformed rows silently discarded'
$bad[4].rss_kib = 10240; $bad[4].cpu_usec = 0
Reject { Get-ReactorMemoryWindow -Samples $bad -Start 2 -End 7 } 'Counter reset accepted'
$bad[4].cpu_usec = 400000; $bad[4].pid = 43
Reject { Get-ReactorMemoryWindow -Samples $bad -Start 2 -End 7 } 'PID change accepted'
$cells = @(foreach ($pair in 1..3) { foreach ($c in @(16,64)) { foreach ($arm in @('before','after')) {
    [pscustomobject]@{Pair=$pair;Route='segment';Concurrency=$c;Arm=$arm}
} } })
Assert-ReactorCellMatrix $cells @('segment') @(16,64) 3
Reject { Assert-ReactorCellMatrix @($cells[0..10] + $cells[0]) @('segment') @(16,64) 3 } 'Count-only matrix validation'
Reject { Assert-ReactorCellMatrix $cells @('detail','segment') @(16,64) 3 } 'Missing route accepted'
Reject { Assert-ReactorCellMatrix @($cells + $cells[0]) @('segment') @(16,64) 3 } 'Duplicate cell accepted'
$gate = Get-Content -Raw (Join-Path $PSScriptRoot 'spring_boot_gate.ps1')
$measure = $gate.Substring($gate.IndexOf('function Invoke-Wrk'), $gate.IndexOf('function Median') - $gate.IndexOf('function Invoke-Wrk'))
Check ($measure -notmatch 'Get-ContainerMetrics|docker exec \$Target') 'Application exec in load loop'
Check ($gate -match "SteadyMemoryMode = 'natural'") 'Default memory must be natural'
Check (([regex]::Matches($gate,'Prepare-SteadyMemoryMeasurement (\$name|@\(\$Baseline, \$Candidate\))')).Count -eq 2) 'GC policy diverges by execution mode'
foreach ($path in @('spring_boot_gate.ps1','measurement_contract.ps1','docker_observer.ps1','runtime_evidence_identity.ps1')) {
    $tokens=$null; $errors=$null
    [void][Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot $path),[ref]$tokens,[ref]$errors)
    Check ($errors.Count -eq 0) "Parse failure in ${path}: $errors"
}
Write-Host "Measurement contract checks passed: $script:checks"
