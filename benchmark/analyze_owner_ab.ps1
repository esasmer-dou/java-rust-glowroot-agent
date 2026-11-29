#requires -Version 7.0
param(
    [Parameter(Mandatory)][string]$Evidence,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [string[]]$Routes = @('segment'),
    [int[]]$Concurrency = @(16,64),
    [int]$Pairs = 3
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/gate_statistics.ps1"
. "$PSScriptRoot/measurement_contract.ps1"
if (Test-Path $OutputDirectory) { throw 'Use a new analysis directory; historical evidence must not be overwritten.' }
$root = Join-Path $Evidence 'ab-repaired-results'
foreach ($file in @('run.exit','probe.exit')) {
    if ((Get-Content -Raw "$root/$file").Trim() -ne '0') { throw "Incomplete run: $file" }
}
$cells = @(foreach ($d in Get-ChildItem $root -Directory | Sort-Object Name) {
    if ($d.Name -notmatch '^\d+-p(\d+)-(detail|segment)-c(\d+)-(before|after)$') { throw "Unexpected cell: $($d.Name)" }
    $pair=[int]$Matches[1]; $route=$Matches[2]; $c=[int]$Matches[3]; $arm=$Matches[4]
    $m=Read-ReactorWrkMetric (Get-Content -Raw "$($d.FullName)/measure.log")
    $w=Read-ReactorWrkMetric (Get-Content -Raw "$($d.FullName)/warmup.log")
    Assert-ReactorTransport $m
    Assert-ReactorTransport $w
    $start=ConvertTo-ReactorNumber (Get-Content -Raw "$($d.FullName)/measurement.start")
    $end=ConvertTo-ReactorNumber (Get-Content -Raw "$($d.FullName)/measurement.end")
    $all=@(Import-Csv "$($d.FullName)/memory.csv")
    $memory=Get-ReactorMemoryWindow -Samples $all -Start $start -End $end -MinimumSamples 10
    $ownership=(Get-Content -Raw "$($d.FullName)/ownership.txt").Trim()
    if ($ownership -notmatch '^pins=(\d+) hits=(\d+) misses=(\d+)$') { throw "Missing ownership evidence: $($d.Name)" }
    $pins=[long]$Matches[1]; $hits=[long]$Matches[2]; $misses=[long]$Matches[3]
    $appExit=(Get-Content -Raw "$($d.FullName)/app.exit").Trim()
    if ($appExit -ne '0' -and -not ($arm -eq 'before' -and $pins -gt 0 -and
            (Get-Content -Raw "$($d.FullName)/app.log") -match 'Leaked snapshot pins:')) {
        throw "Unexpected application failure: $($d.Name)"
    }
    [pscustomobject]@{
        Cell=$d.Name; Pair=$pair; Route=$route; Concurrency=$c; Arm=$arm
        UsefulRps=$m.useful_rps; P99ms=$m.p99_ms; Errors=$m.non_2xx; WarmErrors=$w.non_2xx
        RssMiB=$memory.load_median_rss_mib; PeakMiB=$memory.lifecycle_sampled_peak_rss_mib
        LoadSampledPeakMiB=$memory.load_sampled_peak_rss_mib
        AnonMiB=$memory.load_median_anon_mib; ContainerMiB=$memory.load_median_container_mib
        ContainerPeakMiB=($all | ForEach-Object { (ConvertTo-ReactorNumber $_.container_bytes)/1MB } | Measure-Object -Maximum).Maximum
        LoadContainerSampledPeakMiB=$memory.load_sampled_peak_container_mib
        CpuSeconds=$memory.sampled_cpu_seconds; ThrottleSeconds=$memory.sampled_throttle_seconds
        CpuCores=$memory.sampled_cpu_cores; MaxSampleGapSeconds=$memory.max_gap_seconds
        Pins=$pins; Hits=$hits; Misses=$misses; Samples=$memory.samples
        TransportErrors=$m.transport_errors; WarmTransportErrors=$w.transport_errors
        BaselineKnownOwnershipFailure=($appExit -ne '0')
    }
})
Assert-ReactorCellMatrix $cells $Routes $Concurrency $Pairs
$comparisons=@(foreach ($group in $cells | Group-Object Pair,Route,Concurrency) {
    $b=$group.Group | Where-Object Arm -eq before
    $a=$group.Group | Where-Object Arm -eq after
    if ($b.UsefulRps -le 0) { throw 'Empty useful baseline' }
    $rps=$a.UsefulRps/$b.UsefulRps; $p99=$a.P99ms/$b.P99ms
    $rss=$a.RssMiB-$b.RssMiB; $peak=$a.PeakMiB-$b.PeakMiB
    $fail=@()
    if ($rps -lt .98) { $fail+='RPS' }
    if ($p99 -gt 1.10) { $fail+='p99' }
    if ($rss -gt 3) { $fail+='RSS' }
    if ($peak -gt 3) { $fail+='peak RSS' }
    if ($a.Pins -ne 0) { $fail+='candidate ownership' }
    if ($a.Errors+$b.Errors+$a.WarmErrors+$b.WarmErrors -ne 0) { $fail+='HTTP errors' }
    [pscustomobject]@{Pair=$a.Pair; Route=$a.Route; Concurrency=$a.Concurrency;
        RpsBefore=$b.UsefulRps; RpsAfter=$a.UsefulRps; RpsPercent=100*($rps-1);
        P99Before=$b.P99ms; P99After=$a.P99ms; P99Percent=100*($p99-1);
        RssDeltaMiB=$rss; PeakDeltaMiB=$peak; LoadSampledPeakDeltaMiB=$a.LoadSampledPeakMiB-$b.LoadSampledPeakMiB;
        PinsBefore=$b.Pins; PinsAfter=$a.Pins; ErrorsBefore=$b.Errors; ErrorsAfter=$a.Errors;
        Failures=($fail -join ', '); Pass=($fail.Count -eq 0)}
})
$passed=@($comparisons | Where-Object Pass).Count
$result=[ordered]@{Schema=2; Evidence=(Resolve-Path $Evidence).Path; Cells=$cells; Pairs=$comparisons;
    PassedPairs=$passed; ExpectedPairs=$Pairs*$Routes.Count*$Concurrency.Count;
    Passed=($passed -eq $comparisons.Count);
    Contract=[ordered]@{PeakMiB='lifecycle_sampled_peak_including_startup'; LoadSampledPeakMiB='load_window_sampled_peak';
        UsefulRps='completed_2xx_and_3xx_not_strict_200'; Transport='zero_required';
        HistoricalObserverOverhead='not_subtracted'; Thresholds='unchanged_rps_0.98_p99_1.10_rss_3MiB'}}
New-Item -ItemType Directory -Path $OutputDirectory | Out-Null
$result | ConvertTo-Json -Depth 8 | Set-Content -Encoding utf8 "$OutputDirectory/analysis.json"
$cells | Export-Csv -NoTypeInformation -Encoding utf8 "$OutputDirectory/cells.csv"
$comparisons | Export-Csv -NoTypeInformation -Encoding utf8 "$OutputDirectory/pairs.csv"
Write-Host "Complete pairs passed: $passed/$($comparisons.Count). Output: $OutputDirectory"
if (-not $result.Passed) { exit 2 }
