function ConvertTo-ReactorNumber([object] $Value) {
    $number = [double]::Parse([string]$Value, [Globalization.CultureInfo]::InvariantCulture)
    if ([double]::IsNaN($number) -or [double]::IsInfinity($number)) { throw 'Non-finite measurement' }
    return $number
}

function Read-ReactorWrkMetric([string] $Text) {
    $lines = @($Text -split '\r?\n' | Where-Object { $_ -match '^METRIC ' })
    if ($lines.Count -ne 1) { throw 'Expected exactly one complete wrk METRIC record' }
    $values = @{}
    foreach ($token in ($lines[0].Trim() -split '\s+' | Select-Object -Skip 1)) {
        if ($token -notmatch '^([a-z0-9_]+)=([^=]+)$') { throw "Invalid METRIC token: $token" }
        $key = $Matches[1]; $value = $Matches[2]
        if ($values.ContainsKey($key)) { throw "Duplicate METRIC field: $key" }
        $values[$key] = ConvertTo-ReactorNumber $value
    }
    foreach ($key in @('requests', 'duration_us', 'rps', 'p99_us', 'connect', 'read', 'write', 'status', 'timeout')) {
        if (-not $values.ContainsKey($key) -or $values[$key] -lt 0) { throw "Missing/negative METRIC field: $key" }
    }
    foreach ($key in @('requests', 'duration_us', 'connect', 'read', 'write', 'status', 'timeout')) {
        if ($values[$key] -ne [math]::Floor($values[$key])) { throw "Non-integer METRIC counter: $key" }
    }
    if ($values.requests -le 0 -or $values.duration_us -le 0 -or $values.p99_us -le 0 `
            -or $values.status -gt $values.requests) { throw 'Invalid wrk counts/duration/latency' }
    $rps = $values.requests * 1e6 / $values.duration_us
    if ([math]::Abs($values.rps - $rps) -gt [math]::Max(0.001, $rps * 0.000001)) {
        throw 'wrk RPS does not match completed requests and duration'
    }
    $transport = $values.connect + $values.read + $values.write + $values.timeout
    return [pscustomobject]@{
        rps = $rps
        # wrk's status counter excludes 3xx. This is not a strict HTTP-200 rate.
        useful_rps = ($values.requests - $values.status) * 1e6 / $values.duration_us
        p99_ms = $values.p99_us / 1000
        requests = [long]$values.requests; non_2xx = [long]$values.status
        non_2xx_pct = 100 * $values.status / $values.requests
        connect_errors = [long]$values.connect; read_errors = [long]$values.read
        write_errors = [long]$values.write; timeout_errors = [long]$values.timeout
        transport_errors = [long]$transport; duration_seconds = $values.duration_us / 1e6
    }
}

function Assert-ReactorTransport([object] $Metric) {
    if ($Metric.transport_errors -ne 0) {
        throw "wrk transport errors: connect=$($Metric.connect_errors) read=$($Metric.read_errors) write=$($Metric.write_errors) timeout=$($Metric.timeout_errors)"
    }
}

function Get-ReactorMemoryWindow {
    param([Parameter(Mandatory)][object[]] $Samples, [double] $Start, [double] $End,
          [double] $MaxGapSeconds = 2.5, [int] $MinimumSamples = 3)
    foreach ($value in @($Start,$End,$MaxGapSeconds)) { [void](ConvertTo-ReactorNumber $value) }
    if ($Start -ge $End -or $MinimumSamples -lt 3 -or $MaxGapSeconds -le 0) { throw 'Invalid memory window' }
    $previous = $null
    foreach ($row in $Samples) {
        foreach ($key in @('epoch','rss_kib','anon_kib','dirty_kib','threads','container_bytes','container_anon','cpu_usec','throttle_usec')) {
            if ($null -eq $row.PSObject.Properties[$key] -or [string]::IsNullOrWhiteSpace($row.$key)) {
                throw "Missing memory field: $key"
            }
            if ((ConvertTo-ReactorNumber $row.$key) -lt 0) { throw "Negative memory field: $key" }
        }
        if ((ConvertTo-ReactorNumber $row.rss_kib) -le 0 -or (ConvertTo-ReactorNumber $row.threads) -le 0) { throw 'Dead process sample' }
        if ($null -ne $previous) {
            if ((ConvertTo-ReactorNumber $row.epoch) -le (ConvertTo-ReactorNumber $previous.epoch)) { throw 'Duplicate/out-of-order memory sample' }
            foreach ($key in @('cpu_usec', 'throttle_usec')) {
                if ((ConvertTo-ReactorNumber $row.$key) -lt (ConvertTo-ReactorNumber $previous.$key)) { throw "Counter reset: $key" }
            }
            foreach ($key in @('pid', 'process_start_ticks', 'cgroup_inode')) {
                if ($null -ne $row.PSObject.Properties[$key] -and $row.$key -ne $previous.$key) { throw "Target identity changed: $key" }
            }
        }
        $previous = $row
    }
    $active = @($Samples | Where-Object { (ConvertTo-ReactorNumber $_.epoch) -ge $Start -and (ConvertTo-ReactorNumber $_.epoch) -le $End })
    if ($active.Count -lt $MinimumSamples) { throw 'Insufficient memory samples' }
    $gaps = @((ConvertTo-ReactorNumber $active[0].epoch) - $Start)
    $gaps += $End - (ConvertTo-ReactorNumber $active[-1].epoch)
    for ($i = 1; $i -lt $active.Count; $i++) { $gaps += (ConvertTo-ReactorNumber $active[$i].epoch) - (ConvertTo-ReactorNumber $active[$i-1].epoch) }
    $maxGap = ($gaps | Measure-Object -Maximum).Maximum
    if ($maxGap -gt $MaxGapSeconds) { throw "Memory sampling gap: $maxGap seconds" }
    $rss = @($active | ForEach-Object { (ConvertTo-ReactorNumber $_.rss_kib) / 1024 })
    $container = @($active | ForEach-Object { (ConvertTo-ReactorNumber $_.container_bytes) / 1MB })
    $elapsed = (ConvertTo-ReactorNumber $active[-1].epoch) - (ConvertTo-ReactorNumber $active[0].epoch)
    $cpu = ((ConvertTo-ReactorNumber $active[-1].cpu_usec) - (ConvertTo-ReactorNumber $active[0].cpu_usec)) / 1e6
    $throttle = ((ConvertTo-ReactorNumber $active[-1].throttle_usec) - (ConvertTo-ReactorNumber $active[0].throttle_usec)) / 1e6
    return [pscustomobject]@{
        load_median_rss_mib = Get-ReactorMedian $rss
        load_sampled_peak_rss_mib = ($rss | Measure-Object -Maximum).Maximum
        lifecycle_sampled_peak_rss_mib = ($Samples | ForEach-Object { (ConvertTo-ReactorNumber $_.rss_kib) / 1024 } | Measure-Object -Maximum).Maximum
        load_median_container_mib = Get-ReactorMedian $container
        load_sampled_peak_container_mib = ($container | Measure-Object -Maximum).Maximum
        load_median_anon_mib = Get-ReactorMedian @($active | ForEach-Object { (ConvertTo-ReactorNumber $_.anon_kib) / 1024 })
        threads = ($active | ForEach-Object { ConvertTo-ReactorNumber $_.threads } | Measure-Object -Maximum).Maximum
        samples = $active.Count; max_gap_seconds = $maxGap
        sampled_cpu_seconds = $cpu; sampled_throttle_seconds = $throttle
        sampled_elapsed_seconds = $elapsed; sampled_cpu_cores = $cpu / $elapsed
    }
}

function Assert-ReactorCellMatrix([object[]] $Cells, [string[]] $Routes, [int[]] $Concurrency, [int] $Pairs) {
    if ($Pairs -lt 1 -or $Routes.Count -lt 1 -or $Concurrency.Count -lt 1 -or
            @($Concurrency | Where-Object { $_ -le 0 }).Count -or
            @($Routes | Sort-Object -Unique).Count -ne $Routes.Count -or
            @($Concurrency | Sort-Object -Unique).Count -ne $Concurrency.Count) { throw 'Invalid expected matrix' }
    $expected = @{}
    foreach ($pair in 1..$Pairs) { foreach ($route in $Routes) { foreach ($c in $Concurrency) { foreach ($arm in @('before','after')) {
        $expected["$pair/$route/$c/$arm"] = $false
    } } } }
    foreach ($cell in $Cells) {
        $key = "$($cell.Pair)/$($cell.Route)/$($cell.Concurrency)/$($cell.Arm)"
        if (-not $expected.ContainsKey($key) -or $expected[$key]) { throw "Unexpected/duplicate cell: $key" }
        $expected[$key] = $true
    }
    $missing = @($expected.Keys | Where-Object { -not $expected[$_] })
    if ($missing.Count) { throw "Missing matrix cells: $($missing -join ', ')" }
}
