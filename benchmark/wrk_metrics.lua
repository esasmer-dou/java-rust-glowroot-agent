-- summary counts completed responses; socket errors are separate, not additive requests.
function done(summary, latency, requests)
  io.write(string.format("METRIC requests=%d duration_us=%d rps=%.6f p99_us=%.6f connect=%d read=%d write=%d status=%d timeout=%d\n",
    summary.requests, summary.duration, summary.requests * 1000000 / summary.duration,
    latency:percentile(99), summary.errors.connect, summary.errors.read,
    summary.errors.write, summary.errors.status, summary.errors.timeout))
end
