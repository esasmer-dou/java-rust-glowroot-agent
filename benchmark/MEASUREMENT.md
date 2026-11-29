# Performance Measurement Contract

[English](MEASUREMENT.md) | [Turkish](MEASUREMENT.tr.md)

This guide is for maintainers. These tools are not part of the application runtime.

## What Changed

The observer runs outside the measured application's cgroup. It reads `/proc` and cgroup v2 files directly. It does not start a shell, `awk`, or `cat` inside the application for each sample. The load loop only polls the load runner for completion.

The observer still uses host CPU and reads kernel accounting data. Separate accounting does not mean zero interference. Keep the application, load generator, collector, and observer CPU roles separated. Validate observer-on/off effects before a new quantitative performance claim.

## Read the Metrics Correctly

| Metric | Meaning |
| --- | --- |
| Process RSS | Resident process pages from `smaps_rollup`. Shared pages count toward this value. |
| PSS | Shared pages divided among the processes using them. Recorded for diagnosis. |
| Anonymous memory | The `Anonymous` value from `smaps_rollup`; not just Java heap. |
| Container memory | The target cgroup's `memory.current`. This is not process RSS. |
| Load sampled peak | Highest observed value inside the load window. A one-second sampler can miss shorter spikes. |
| Lifecycle sampled peak | Highest observed value since the observer started. It can include warmup. It is not the kernel's lifetime peak. |
| `VmHWM` | Kernel process high-water RSS, recorded separately. The sampling interval does not reset it. |
| Useful RPS | Completed 2xx and 3xx responses per second. It is not a strict HTTP-200 rate. |
| p99 | `wrk` run percentile in milliseconds. The median of run p99 values is not a pooled request percentile. |
| CPU and throttling | Counter differences divided by the actual observed elapsed time, not the configured test duration. |

The Spring gate labels its memory window `orchestrated_wrk_window`. This includes command-launch and completion-poll delay. It is not an exact timestamp for the first and last request. RPS uses `wrk`'s own completed count and duration.

## Valid Evidence

- Keep all raw load logs, memory rows, phase timestamps, image identities, and source identities.
- Require exactly one complete machine-readable `METRIC` record per load invocation.
- Reject connect, read, write, or timeout errors. HTTP status errors remain a separate acceptance check.
- Reject missing, malformed, duplicate, or out-of-order samples. Do not silently discard them.
- Verify every expected pair, route, concurrency, and arm exactly once.
- Keep missing kernel counters absent. For example, older cgroup v2 kernels may not report the aggregate `kernel` memory field. Do not replace absence with zero.
- Refuse an observer running in the target cgroup. The target process and cgroup identities must remain unchanged.
- Never subtract an estimated observer cost from historical results.

`analyze_owner_ab.ps1` returns `0` for a complete passing comparison, `2` for a complete failing comparison, and `1` for invalid or incomplete evidence. It refuses to overwrite an analysis directory.

## GC Policy and Release Evidence

`spring_boot_gate.ps1` defaults to `-SteadyMemoryMode natural`. Both arms use the same idle wait without requesting GC.

`-SteadyMemoryMode post-gc` is a separate Spring diagnostic experiment. It is classified as `diagnostic-reclaim` and cannot qualify a release. REST has no matching forced-GC endpoint, so this mode is rejected for REST.

Schema 2 binds the measurement sources as well as runtime sources to evidence. Results produced by the previous sampler cannot silently qualify a new release. The numerical memory, RPS, and p99 limits have not been relaxed.

## Run the Checks

Run these commands on the approved test host, from the repository root. These are measurement-tool checks, not a product load test.

```powershell
python3 -m unittest discover -s benchmark -p test_proc_observer.py -v
pwsh -NoProfile -File benchmark/test_measurement_contract.ps1
pwsh -NoProfile -File benchmark/test_owner_analysis.ps1
```

To re-analyze an existing ownership comparison, use a new output directory:

```powershell
./benchmark/analyze_owner_ab.ps1 `
    -Evidence /work/p03-evidence `
    -OutputDirectory /work/p03-reanalysis-schema2 `
    -Routes detail,segment -Concurrency 16,64 -Pairs 3
```

The evidence root must contain `ab-repaired-results` and the complete expected matrix. An old segment-only run must be analyzed with `-Routes segment`; it cannot supply missing detail evidence.

## Verification Boundary

On November 9, 2026, EmaTech checks passed for the Python observer/drain tests, seven PowerShell test scripts, a live external-cgroup observer, same-cgroup rejection, and six P10 histogram boundary/reuse checks. The P10 checks used a compile-only HTTP client stub; they do not establish client runtime performance.

Historical P03 results still passed only two of six pairs. This repair does not close that performance issue. A new full workload A/B and a Docker-wrapper end-to-end run were not performed as part of these checks. The sampled idle observer CPU is not a substitute for observer-on/off load calibration.
