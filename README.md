# Java-Rust Glowroot Agent

[English](README.md) | [Türkçe](README.tr.md)

[![Release](https://img.shields.io/badge/release-0.11.0-blue.svg)](https://github.com/esasmer-dou/java-rust-glowroot-agent/releases/tag/v0.11.0)
[![CI](https://github.com/esasmer-dou/java-rust-glowroot-agent/actions/workflows/ci.yml/badge.svg)](https://github.com/esasmer-dou/java-rust-glowroot-agent/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net/)

**Bounded, low-RSS Glowroot Central telemetry powered by a Rust native exporter — no bytecode weaving.**

Observe HTTP aggregates, slow/error traces, Spring `@Scheduled` jobs, Dubbo calls, and JVM gauges without adding Byte Buddy, ASM, Java gRPC, or Netty to your application.

---

## Choose Your Integration

| Runtime | Dependency to Add | Native Engine |
| --- | --- | --- |
| **Rust-Java REST (`4.17.0`)** | Built-in — no extra starter needed | Uses framework `librust_hyper` |
| **Spring Boot 3 (MVC)** | `java-rust-glowroot-spring-boot-starter:0.11.0` | Standalone native exporter |
| **Spring Boot 3 (WebFlux)** | `java-rust-glowroot-spring-webflux-adapter:0.11.0` | Standalone native exporter |
| **Spring Boot 3 (Non-Web / Scheduler)** | `java-rust-glowroot-spring-runtime:0.11.0` | Standalone native exporter |

---

## Quick Start (5 Minutes)

### Option A: Rust-Java REST

Telemetry is built into `rust-java-rest`. Enable it in `rust-spring.properties`:

```properties
reactor.glowroot.enabled=true
reactor.glowroot.profile=micro
reactor.glowroot.collector.address=http://glowroot-central:8181
reactor.glowroot.agent.id=order-api::pod-1
reactor.glowroot.application.name=order-api
```

### Option B: Spring Boot 3

1. Add the starter to `pom.xml`:

```xml
<dependency>
  <groupId>com.reactor</groupId>
  <artifactId>java-rust-glowroot-spring-boot-starter</artifactId>
  <version>0.11.0</version>
</dependency>
```

2. Enable it in `application.yml`:

```yaml
reactor:
  glowroot:
    enabled: true
    profile: micro
    collector:
      address: http://glowroot-central:8181
    agent:
      id: billing-service::${HOSTNAME:local}
    application:
      name: billing-service
```

---

## Observing Custom Background Operations

Wrap any batch job, Kafka listener, or custom workflow with `NativeOperation` (zero per-call allocation):

```java
NativeOperation refresh = NativeOperation.register(
        NativeTelemetry.current(), "Background", "CustomerCache#refresh");

long started = refresh.start();
try {
    materializer.refresh();
    refresh.success(started);
} catch (RuntimeException | Error failure) {
    refresh.failure(started, failure);
    throw failure;
}
```

Spring `@Scheduled` jobs are observed automatically when `reactor.glowroot.scheduler.enabled=true`.

---

## Tuning Guide & Runtime Profiles

Telemetry is **disabled by default** (`reactor.glowroot.enabled=false`). When enabled, pick the smallest profile that meets your needs:

| Profile | What It Collects | Best For |
| --- | --- | --- |
| `micro` | Exact HTTP/operation counts, latency histograms, error counts, basic gauges | Always-on production (`1 CPU / 128 MiB`) |
| `jvm` | `micro` + extended JVM gauges | Production memory monitoring |
| `sql` | `micro` + bounded SQL statement aggregates (`sql.capacity <= 32`) | DB-heavy services |
| `full` | `micro` + JVM + SQL + bounded slow/error traces | Staging or incident investigation |
| `diagnostic` | `full` + CPU/allocation/contention thread stats | Short-lived live troubleshooting |

### Switch Profiles Live (Without Restart)

Escalate temporarily during an incident, then restore to reclaim memory:

```java
GlowrootTelemetry.switchTo(TelemetryProfile.FULL, Duration.ofSeconds(5));
// ... investigate ...
GlowrootTelemetry.restoreConfiguredProfile();
```

### Recipe 1: Always-On Low-RSS Production (`micro`)

```properties
reactor.glowroot.enabled=true
reactor.glowroot.profile=micro
reactor.glowroot.export.interval-ms=60000
reactor.glowroot.trace.capacity=0
reactor.glowroot.max-routes=64
reactor.glowroot.max-export-bytes=65536
```

### Recipe 2: Incident Investigation (`full`)

```properties
reactor.glowroot.enabled=true
reactor.glowroot.profile=full
reactor.glowroot.trace.slow-threshold-ms=250
reactor.glowroot.http.sample-rate=16
reactor.glowroot.trace.capacity=16
reactor.glowroot.sql.capacity=32
reactor.glowroot.error.trace.capacity=8
```

---

## Documentation

- [Architecture](docs/ARCHITECTURE.md) · [Operations Guide](docs/functional-operations.md) · [Native Availability](docs/native-availability.md)
- [Release Notes (v0.11.0)](docs/releases/0.11.0.md) · [Changelog](CHANGELOG.md)
