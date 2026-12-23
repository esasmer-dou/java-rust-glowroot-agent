# Java-Rust Glowroot Agent

[English](README.md) | [Türkçe](README.tr.md)

[![Sürüm](https://img.shields.io/badge/release-0.11.0-blue.svg)](https://github.com/esasmer-dou/java-rust-glowroot-agent/releases/tag/v0.11.0)
[![CI](https://github.com/esasmer-dou/java-rust-glowroot-agent/actions/workflows/ci.yml/badge.svg)](https://github.com/esasmer-dou/java-rust-glowroot-agent/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net/)

**Bytecode weaving olmadan, Rust native exporter ile çalışan düşük RSS'li Glowroot Central telemetri ajanı.**

Uygulamanıza Byte Buddy, ASM, Java gRPC veya Netty eklemeden kesin HTTP metrikleri, slow/error izleri, Spring `@Scheduled` görevleri, Dubbo çağrıları ve JVM ölçümlerini Glowroot Central'a gönderin.

---

## Entegrasyon Seçimi

| Çalışma Ortamı | Eklenecek Bağımlılık | Native Motor |
| --- | --- | --- |
| **Rust-Java REST (`4.17.0`)** | Yerleşik — ek starter gerekmez | Framework'ün `librust_hyper` kütüphanesi |
| **Spring Boot 3 (MVC)** | `java-rust-glowroot-spring-boot-starter:0.11.0` | Bağımsız native exporter |
| **Spring Boot 3 (WebFlux)** | `java-rust-glowroot-spring-webflux-adapter:0.11.0` | Bağımsız native exporter |
| **Spring Boot 3 (Web'siz / Scheduler)** | `java-rust-glowroot-spring-runtime:0.11.0` | Bağımsız native exporter |

---

## Hızlı Başlangıç (5 Dakika)

### Seçenek A: Rust-Java REST

Telemetri `rust-java-rest` içinde yerleşiktir. `rust-spring.properties` dosyasında açmanız yeterlidir:

```properties
reactor.glowroot.enabled=true
reactor.glowroot.profile=micro
reactor.glowroot.collector.address=http://glowroot-central:8181
reactor.glowroot.agent.id=order-api::pod-1
reactor.glowroot.application.name=order-api
```

### Seçenek B: Spring Boot 3

1. `pom.xml` dosyanıza starter'ı ekleyin:

```xml
<dependency>
  <groupId>com.reactor</groupId>
  <artifactId>java-rust-glowroot-spring-boot-starter</artifactId>
  <version>0.11.0</version>
</dependency>
```

2. `application.yml` dosyasında etkinleştirin:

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

## Özel Arka Plan İşlemlerini İzleme

Batch işleri, Kafka dinleyicileri veya özel iş akışlarını `NativeOperation` ile sarabilirsiniz (çağrı başı sıfır tahsis):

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

Spring `@Scheduled` görevleri `reactor.glowroot.scheduler.enabled=true` olduğunda otomatik izlenir.

---

## Tuning Rehberi ve Çalışma Profilleri

Telemetri **varsayılan olarak kapalıdır** (`reactor.glowroot.enabled=false`). Açtığınızda ihtiyacınıza uyan en küçük profili seçin:

| Profil | Neyi Toplar? | Önerilen Kullanım |
| --- | --- | --- |
| `micro` | Kesin HTTP/işlem sayaçları, gecikme histogramı, hata sayıları, temel gauge'lar | Sürekli açık üretim (`1 CPU / 128 MiB`) |
| `jvm` | `micro` + genişletilmiş JVM gauge'ları | Üretim bellek takibi |
| `sql` | `micro` + sınırlı SQL sorgu özetleri (`sql.capacity <= 32`) | Veritabanı yoğun servisler |
| `full` | `micro` + JVM + SQL + sınırlı slow/error trace | Test veya olay incelemesi |
| `diagnostic` | `full` + CPU/allocation/contention thread istatistikleri | Kısa süreli canlı sorun giderme |

### Yeniden Başlatmadan Profil Değiştirme

Sorun anında geçici olarak `FULL` seviyesine çıkıp ardından belleği geri bırakmak için başlangıç profiline dönebilirsiniz:

```java
GlowrootTelemetry.switchTo(TelemetryProfile.FULL, Duration.ofSeconds(5));
// ... inceleme ...
GlowrootTelemetry.restoreConfiguredProfile();
```

### Reçete 1: Sürekli Açık Düşük RSS Üretim (`micro`)

```properties
reactor.glowroot.enabled=true
reactor.glowroot.profile=micro
reactor.glowroot.export.interval-ms=60000
reactor.glowroot.trace.capacity=0
reactor.glowroot.max-routes=64
reactor.glowroot.max-export-bytes=65536
```

### Reçete 2: Canlı Olay İncelemesi (`full`)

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

## Dokümantasyon

- [Mimari](docs/ARCHITECTURE.tr.md) · [Operasyon Rehberi](docs/functional-operations.tr.md) · [Native Uyumluluk](docs/native-availability.tr.md)
- [Sürüm Notları (v0.11.0)](docs/releases/0.11.0.tr.md) · [Değişiklik Kaydı](CHANGELOG.md)
