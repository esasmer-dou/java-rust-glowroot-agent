$ErrorActionPreference = 'Stop'
$root = Join-Path ([IO.Path]::GetTempPath()) ('owner-analysis-' + [guid]::NewGuid().ToString('N'))
$data = Join-Path $root 'ab-repaired-results'
$before = Join-Path $data '01-p1-segment-c16-before'
$after = Join-Path $data '02-p1-segment-c16-after'
$metric = 'METRIC requests=1500 duration_us=15000000 rps=100 p99_us=1000 connect=0 read=0 write=0 status=0 timeout=0'
try {
    New-Item -ItemType Directory -Path $before,$after | Out-Null
    '0' | Set-Content "$data/run.exit"
    '0' | Set-Content "$data/probe.exit"
    foreach ($cell in @($before,$after)) {
        $metric | Set-Content "$cell/measure.log"
        $metric | Set-Content "$cell/warmup.log"
        '0' | Set-Content "$cell/measurement.start"
        '15' | Set-Content "$cell/measurement.end"
        '0' | Set-Content "$cell/app.exit"
        'pins=0 hits=100 misses=0' | Set-Content "$cell/ownership.txt"
        0..15 | ForEach-Object {
            [pscustomobject]@{epoch=$_;rss_kib=10240;anon_kib=5120;dirty_kib=5000;threads=2;
                container_bytes=20MB;container_anon=10MB;cpu_usec=$_*10000;throttle_usec=0}
        } | Export-Csv -NoTypeInformation "$cell/memory.csv"
    }
    function Analyze([string]$Name,[int]$Expected) {
        & pwsh -NoLogo -NoProfile -File "$PSScriptRoot/analyze_owner_ab.ps1" -Evidence $root -OutputDirectory "$root/$Name" -Routes segment -Concurrency 16 -Pairs 1 *> "$root/$Name.log"
        if ($LASTEXITCODE -ne $Expected) { throw "${Name}: expected exit $Expected, got $LASTEXITCODE. $(Get-Content -Raw "$root/$Name.log")" }
    }
    Analyze 'valid' 0
    if (-not (Get-Content -Raw "$root/valid/analysis.json" | ConvertFrom-Json).Passed) { throw 'Clean pair rejected' }
    Analyze 'valid' 1
    $metric.Replace('p99_us=1000','p99_us=1200') | Set-Content "$after/measure.log"
    Analyze 'regression' 2
    if ((Get-Content -Raw "$root/regression/analysis.json" | ConvertFrom-Json).Passed) { throw 'Regression accepted' }
    $metric.Replace('timeout=0','timeout=1') | Set-Content "$after/measure.log"
    Analyze 'transport' 1
    $metric | Set-Content "$after/measure.log"
    Copy-Item $before "$data/03-p1-segment-c16-before" -Recurse
    Analyze 'duplicate' 1
    Remove-Item -LiteralPath "$data/03-p1-segment-c16-before" -Recurse
    Remove-Item -LiteralPath "$after/measure.log"
    Analyze 'incomplete' 1
    Write-Host 'Owner analyzer integration: 6 scenarios passed (PASS, FAIL, invalid evidence).'
} finally {
    if (Test-Path -LiteralPath $root) { Remove-Item -LiteralPath $root -Recurse }
}
