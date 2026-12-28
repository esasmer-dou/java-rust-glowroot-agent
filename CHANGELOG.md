# Changelog

## 0.12.0 - 2026-12-28

Eliminates eager JMX, JUL, MVC, and scheduling class loading across the agent and Spring adapters while keeping ABI 6.

- **Conditional JMX & Scheduling:** Defers MXBean/JMX registration and scheduling beans until enabled (-118 JMX classes).
- **Lean Auto-Configuration:** Moves MVC/Tomcat/Undertow/Jetty beans into lazy holders with build-time metadata filtering.
- **Measured OpenJ9 Gains:** Cuts Spring micro startup by 188 classes (-31.3 MiB peak RSS) and standalone RSS by 13.9 MiB.

ABI 6 uyumluluğunu koruyarak agent ve Spring adapter'larında gereksiz JMX, JUL, MVC ve zamanlama sınıf yükünü kaldırır.

- **Koşullu JMX ve Zamanlama:** MXBean kaydını ve zamanlama bean'lerini yalnızca etkinse yükler (-118 JMX sınıfı).
- **Yalın Auto-Configuration:** MVC/Tomcat/Undertow/Jetty bean'lerini lazy holder'a alır ve derleme metadata filtresi ekler.
- **Ölçülü OpenJ9 Kazancı:** Spring micro açılışında 188 sınıf (-31,3 MiB tepe RSS) ve standalone RSS'te 13,9 MiB düşüş.

## 0.11.0 - 2026-12-23

Exposes native runtime metrics over JMX, adds hot-path allocation budgets, and bundles hardened v4.17.0 native exporters on ABI 6.

- **Native JMX Bridge:** Registers `NativeRuntimeMetricsMXBean` for native RSS, pool occupancy, and JNI guard counters.
- **Allocation & FFI Safety:** Enforces HTTP filter `bytes/req` budgets and wraps standalone Glowroot JNI exports with guards.
- **Ecosystem Alignment:** Bundles `rust-spring v4.17.0` binaries; aligns with platform 4.17.0, cache 0.17.0, and Dubbo 0.17.0.

ABI 6 üzerinde native çalışma zamanı metriklerini JMX ile açar, allocation bütçeleri ekler ve sertleştirilmiş v4.17.0 exporter'ları paketler.

- **Native JMX Köprüsü:** Native RSS, havuz doluluğu ve JNI guard sayaçları için `NativeRuntimeMetricsMXBean` kaydedildi.
- **Allocation ve FFI:** HTTP filtre `bytes/req` bütçeleri eklendi; standalone Glowroot JNI export'ları guard ile sarıldı.
- **Ekosistem Hizalaması:** `rust-spring v4.17.0` paketler; platform 4.17.0, cache 0.17.0 ve Dubbo 0.17.0 ile uyumludur.

## 0.10.0 - 2026-12-17

Cuts startup footprint and request-path telemetry overhead while keeping Glowroot ABI 6 unchanged.

- **Startup Footprint:** Embedded hash verification cuts startup classes -10.0% (-99) and startup RSS by 2.81 MiB.
- **Telemetry Hot Path:** Removes HTTP/Dubbo URI allocs (+1.41% throughput, -1.18% CPU/req, -0.62 MiB peak RSS).
- **Native & Alignment:** Bundles v4.16.0 native exporters; aligns with platform 4.16.0 and Dubbo 0.16.0.

Glowroot ABI 6 sözleşmesini koruyarak başlangıç bellek ayak izini ve istek başı telemetri yükünü düşürür.

- **Başlangıç Ayak İzi:** Gömülü hash doğrulama başlangıç sınıflarını -%10,0 (-99) ve RSS belleği 2,81 MiB azaltır.
- **Telemetri Yolu:** HTTP/Dubbo URI tahsislerini kaldırır (+%1,41 hız, -%1,18 CPU/istek, -0,62 MiB tepe RSS).
- **Paket ve Hizalama:** v4.16.0 native exporter'ları içerir; platform 4.16.0 ve Dubbo 0.16.0 ile uyumludur.

## 0.9.0 - 2026-12-16

Introduces a zero-dependency HTTP/2 standalone exporter and 4-stripe counter sharding on Glowroot ABI 6.

- **Leaner Exporter:** Pure-stdlib HTTP/2 client shrinks binaries (-29.2% Linux, -37.0% Windows) and lib memory -35.1%.
- **Lower Overhead:** Adds 4-stripe sharded counters, identity-cached route lookups, and lazy diagnostic buffers.
- **Verified Gates:** Holds +2.31 MiB Spring / -0.44 MiB REST RSS with 0% errors; aligns with platform 4.15.0.

Glowroot ABI 6 üzerinde bağımlılıksız HTTP/2 standalone exporter ve 4 şeritli sayaç bölümlemesi sunar.

- **Hafif Exporter:** Saf stdlib HTTP/2 istemcisi binary'leri (-%29,2 Linux, -%37,0 Windows) ve bellek yükünü -%35,1 küçültür.
- **Düşük Ek Yük:** 4 şeritli sayaçlar, kimlik önbellekli rota aramaları ve lazy tanılama tamponları ekler.
- **Doğrulanmış Sınırlar:** Spring'de +2,31 MiB, REST'te -0,44 MiB RSS ve %0 hata ile platform 4.15.0 ile uyumludur.

## 0.8.0 - 2026-12-13

Reduces telemetry memory overhead and accelerates diagnostic profiling across Spring Boot and Rust-Java REST.

- **Leaner Footprint:** Shrinks exporters (-215 KiB Linux, -245 KiB Windows) and trims startup allocations and registries.
- **Faster Diagnostics:** Sampled contention capture achieves 2.9x throughput and -85.4% p99 under diagnostic profiles.
- **Verified & Aligned:** Holds +1.55 MiB Spring / +0.76 MiB REST RSS with ABI 6 and REST 4.14.2 compatibility.

Spring Boot ve Rust-Java REST'te telemetri bellek yükünü azaltır ve tanılama profillerini belirgin hızlandırır.

- **Daha Küçük Boyut:** Exporter'ları (-215 KiB Linux, -245 KiB Windows) küçültür ve başlangıç tahsislerini azaltır.
- **Hızlı Tanılama:** Örneklemeli çekişme yakalama, tanılama profillerinde 2,9x hız ve -%85,4 p99 gecikme sağlar.
- **Doğrulama ve Uyum:** Spring +1,55 MiB / REST +0,76 MiB RSS ile ABI 6 ve REST 4.14.2 uyumluluğunu korur.

## 0.7.1 - 2026-10-29

Delivers a coordinated native engine distribution aligned with platform 4.8.0 and cache/Dubbo 0.9.0.

- **Native Capabilities:** Adds optional L1/shared-slab cache, edge JWT checks, outbound HTTP, and response ownership.
- **Release Provenance:** Ships clean-build binaries with checksums, Linux OpenJ9 verification, and multi-OS builds.
- **ABI Stability:** Preserves REST 29, Dubbo 7, Redis 6, and Glowroot 6 with JNI as the primary OpenJ9 bridge.

Platform 4.8.0 ve cache/Dubbo 0.9.0 ile uyumlu bir native motor dağıtımı sunar.

- **Native Yetenekler:** İsteğe bağlı L1/paylaşımlı cache, uçta JWT doğrulama, giden HTTP ve yanıt sahipliği ekler.
- **Sürüm Güvenilirliği:** Sağlama toplamlı temiz derlemeler, Linux OpenJ9 doğrulaması ve çoklu OS desteği sunar.
- **ABI Kararlılığı:** REST 29, Dubbo 7, Redis 6 ve Glowroot 6 ABI'lerini ve birincil JNI köprüsünü korur.

## 0.7.0 - 2026-10-20

Refines Spring and Tomcat telemetry lifecycles on an isolated Rust aggregation and export runtime.

- **Lifecycle & Config:** Activates post-singleton, dedupes Tomcat timers, skips micro samplers, and cleans restarts.
- **Verified Overhead:** Records 0 HTTP errors with +0.972 MiB Spring and +0.308 MiB REST memory deltas.
- **Version Alignment:** Preserves Glowroot ABI 6 and REST ABI 29, aligning with REST 4.7.1 and cache 0.8.1.

Toplama ve aktarımı izole Rust runtime'da tutarak Spring ve Tomcat telemetri yaşam döngülerini iyileştirir.

- **Yaşam Döngüsü:** Singleton sonrası başlar, Tomcat zamanlayıcıları sadeleştirir ve hızlı restart temizliği yapar.
- **Doğrulanmış Yük:** Sıfır HTTP hatasıyla Spring'de +0,972 MiB ve REST'te +0,308 MiB bellek farkı kaydeder.
- **Sürüm Uyumu:** Glowroot ABI 6 ve REST ABI 29'u korur; REST 4.7.1 ve cache 0.8.1 ile uyumludur.

## 0.6.0 - 2026-10-16

Adds non-web transaction visibility for schedulers, Dubbo providers, and custom ops without bytecode weaving.

- **Non-Web Telemetry:** Tracks Scheduler, Dubbo Provider, and NativeOperation within a shared 64-route budget.
- **Runtime Efficiency:** Defers MXBean setup and holds +1.574 MiB Spring / +0.317 MiB REST RSS with 1 OS thread.
- **Version Alignment:** Aligns modules to 0.6.0 on Glowroot ABI 6 with REST 4.6.2 on Linux x64 and Windows x64.

Bayt kodu enjeksiyonu olmadan zamanlayıcılar, Dubbo provider'lar ve özel işlemler için web dışı izleme ekler.

- **Web Dışı İzleme:** Paylaşımlı 64 rota bütçesinde Scheduler, Dubbo Provider ve NativeOperation takibi ekler.
- **Çalışma Verimliliği:** MXBean kurulumunu erteler; tek OS thread ile +1,574 MiB Spring / +0,317 MiB REST RSS korur.
- **Sürüm Uyumu:** Modülleri Glowroot ABI 6 üzerinde 0.6.0'a hizalar; REST 4.6.2, Linux x64 ve Windows x64 uyumludur.

## 0.5.4 - 2026-08-27

Enforces automated performance qualification as a release gate while preserving bounded collector reconnects.

- **Release Quality Gate:** Requires Spring Boot and REST correctness, protocol smoke, and fail-open checks to pass.
- **Strict Thresholds:** Caps RPS loss at 2%, p99 growth at 10%, RSS growth at 3 MiB, 0% errors, and 1 exporter thread.
- **Version Alignment:** Ships starter 0.5.4 with matching natives, preserving REST ABI 29 and Glowroot ABI 6.

Sınırlı collector yeniden bağlanmasını korurken otomatik performans doğrulamasını zorunlu sürüm kapısı yapar.

- **Kalite Kapısı:** Spring Boot ve REST doğruluk, protokol ve fail-open kontrolleri geçmeden yayını engeller.
- **Sıkı Eşikler:** RPS kaybını %2, p99 artışını %10, RSS artışını 3 MiB ile sınırlar; tek exporter thread zorlar.
- **Sürüm Uyumu:** 0.5.4 starter'ını eşleşen native kütüphaneler, REST ABI 29 ve Glowroot ABI 6 ile sunar.

## 0.5.3 - 2026-08-26

Prevents transaction interval loss during Glowroot Central's 20-minute HTTP/2 connection rotations.

- **Proactive Rotation:** Replaces retained HTTP/2 collector connections at 15 minutes after confirming readiness.
- **Bounded Retry:** Buffers one aggregate batch until acked, exposing rotation, retry, and pending counters.
- **Version Alignment:** Ships 0.5.3 starter and natives with unchanged Glowroot ABI 6 and glibc 2.17 Linux support.

Glowroot Central'ın 20 dakikalık HTTP/2 bağlantı yenilemelerinde oluşan işlem aralığı kaybını giderir.

- **Önleyici Yenileme:** Tutulan HTTP/2 collector bağlantılarını 15 dakika sonra hazırlık onayıyla yeniler.
- **Sınırlı Deneme:** Onay alınana dek tek toplu yığını tamponlar; yenileme ve yeniden deneme sayaçlarını açar.
- **Sürüm Uyumu:** 0.5.3 starter ve native paketlerini değişmeyen Glowroot ABI 6 ve glibc 2.17 desteğiyle sunar.

## 0.5.2 - 2026-08-26

Completes bounded Spring diagnostics with live JVM inspection and Dubbo consumer visibility.

- **Live Diagnostics:** Adds slow/error traces, Dubbo consumer timers, thread dumps, OpenJ9 heap actions, and MBeans.
- **Privacy-Safe Bounds:** Keeps queues and HTTP/2 streams in Rust while excluding bodies, headers, and payloads.
- **Version Alignment:** Ships 0.5.2 for Java 21 OpenJ9 with Glowroot ABI 6, REST 4.6.1, and Linux glibc 2.17+.

Canlı JVM incelemesi ve Spring Dubbo consumer görünürlüğü ile sınırlı Spring tanılama yolunu tamamlar.

- **Canlı Tanılama:** Yavaş/hata izleri, Dubbo consumer zamanlayıcıları, thread dump, heap ve MBean komutları ekler.
- **Güvenli Sınırlar:** Kuyruk ve HTTP/2 akışlarını Rust'ta tutar; gövde, başlık ve yük verilerini hariç tutar.
- **Sürüm Uyumu:** Java 21 OpenJ9 için 0.5.2 sürümünü Glowroot ABI 6, REST 4.6.1 ve glibc 2.17+ ile sunar.

## 0.5.1 - 2026-08-21

Surfaces container packaging mismatches at startup so shared layers never silently disable telemetry.

- **Startup Safeguards:** Logs adapter readiness, defaults to spring.application.name, and adds container audit script.
- **Layer Validation:** Verified on Spring Boot 3.2.4, Jetty, and OpenJ9 21 with externalized BOOT-INF/lib layers.
- **Version Alignment:** Ships 0.5.1 Java packaging guards while preserving Glowroot ABI 4 and 0.5.0 natives.

Paylaşımlı katmanların telemetriyi sessizce kapatmasını önlemek için konteyner paketleme uyumsuzluklarını bildirir.

- **Başlangıç Koruması:** Adapter hazırlığını loglar, spring.application.name varsayar ve doğrulama betiği ekler.
- **Katman Doğrulaması:** Harici BOOT-INF/lib katmanlarıyla Spring Boot 3.2.4, Jetty ve OpenJ9 21'de doğrulandı.
- **Sürüm Uyumu:** 0.5.1 Java koruma güncellemesi olarak Glowroot ABI 4 ve 0.5.0 native paketlerini korur.

## 0.5.0 - 2026-08-21

Delivers exact bounded HTTP aggregates in Glowroot Web dashboards while keeping trace capture optional.

- **Exact Aggregates:** Counts every request once toward metrics while sample-rate controls only trace detail.
- **Server Adapters:** Supports Tomcat, Jetty, Undertow, Spring MVC, and WebFlux without application code changes.
- **Version Alignment:** Aligns 0.5.0 on Glowroot ABI 4 (rejects ABI 3) with REST 4.6.0 and cache 0.7.6.

Ayrıntılı iz yakalamayı opsiyonel tutarken Glowroot Web panolarında eksiksiz HTTP telemetrisi sunar.

- **Kesin Özetler:** Her isteği metriklere eksiksiz işler; sample-rate yalnızca ayrıntılı izleri sınırlar.
- **Sunucu Desteği:** Kod değişikliği olmadan Tomcat, Jetty, Undertow, Spring MVC ve WebFlux adapter'ları sunar.
- **Sürüm Uyumu:** 0.5.0'ı Glowroot ABI 4 (ABI 3 reddedilir), REST 4.6.0 ve cache 0.7.6 ile hizalar.

## 0.4.1 - 2026-08-18

Restores enterprise Linux compatibility by enforcing a glibc 2.17 symbol ceiling on the Linux x64 native.

- **GLIBC 2.17 Ceiling:** Rebuilds Linux x64 natives (down from 2.34) with automated glibc-minimum=2.17 gating.
- **Version Alignment:** Updates starter and natives to 0.4.1 with unchanged behavior and Glowroot ABI 3.

Linux x64 native kütüphanesinde glibc 2.17 sembol üst sınırını zorlayarak kurumsal Linux uyumluluğunu geri getirir.

- **GLIBC 2.17 Sınırı:** Linux x64 kütüphanesini 2.34'ten 2.17 sınırına çeker ve otomatik kontrol ekler.
- **Sürüm Uyumu:** Starter ve native paketini 0.4.1'e günceller; davranış ve Glowroot ABI 3 değişmez.

## 0.4.0 - 2026-08-18

Brings a unified bounded telemetry contract to Spring MVC, WebFlux, and non-web Spring Boot workers.

- **Adaptive Runtimes:** Auto-detects Tomcat, Jetty, and Undertow while adding dedicated WebFlux and non-web paths.
- **Off-Path Export:** Passes weak refs to the Rust exporter, holding +2.23 MiB Tomcat and +2.11 MiB WebFlux RSS.
- **Version Alignment:** Aligns 0.4.0 with REST 4.5.5, REST ABI 29, and Glowroot ABI 3 under reactor.glowroot.enabled.

Ek sunucu bağımlılığı olmadan Spring MVC, WebFlux ve web dışı çalışanlar için birleşik telemetri sözleşmesi sunar.

- **Uyumlu Altyapı:** Tomcat, Jetty ve Undertow'u otomatik algılar; WebFlux ve web dışı çalışanları kapsar.
- **İstek Dışı Aktarım:** Rust exporter'a zayıf referans aktarır; Tomcat +2,23 MiB, WebFlux +2,11 MiB RSS tutar.
- **Sürüm Uyumu:** 0.4.0 sürümünü REST 4.5.5, REST ABI 29 ve Glowroot ABI 3 ile hizalar.

## 0.3.0 - 2026-08-16

Adds runtime-switchable telemetry profiles and a native Tomcat valve without modifying business code.

- **Dynamic Profiles:** Switches micro, jvm, sql, full, and diagnostic profiles with restoreConfiguredProfile().
- **Isolated Export:** Runs HTTP/2 export on a 256 KiB-stack Rust thread while non-web workers need no Servlet deps.
- **Version Alignment:** Aligns 0.3.0 with REST 4.5.4 (REST ABI 29, Glowroot ABI 3) on Windows and Linux x64.

İş kodunu değiştirmeden çalışma zamanında değişebilen telemetri profilleri ve native Tomcat valfi ekler.

- **Dinamik Profiller:** micro, jvm, sql, full ve diagnostic arasında geçiş ve restoreConfiguredProfile() sunar.
- **İzole Aktarım:** HTTP/2 aktarımını 256 KiB yığınlı Rust thread'inde yürütür; web dışı mod Servlet gerektirmez.
- **Sürüm Uyumu:** Windows ve Linux x64'te REST 4.5.4 (REST ABI 29, Glowroot ABI 3) ile 0.3.0'ı hizalar.

## 0.2.1 - 2026-08-14

Brings unified production gating to REST and Spring MVC while removing per-request route allocations.

- **Leaner MVC Path:** Replaces the Servlet filter with a bounded interceptor and allocation-free route table.
- **Strict Verification:** Enforces collector fail-open, +3 MiB RSS cap, and zero extra REST threads.
- **Version Alignment:** Supports starter 0.2.1 (ABI 1) and REST 4.4.1 (ABI 28); excludes WebFlux and JDBC.

İstek başı filtre ve rota tahsislerini kaldırırken REST ve Spring MVC için birleşik üretim kapıları sunar.

- **Hafif MVC Yolu:** Servlet filtresini sınırlı interceptor ve tahsissiz rota tablosuyla değiştirir.
- **Sıkı Doğrulama:** Collector fail-open davranışını, +3 MiB RSS sınırını ve sıfır ek REST thread'ini doğrular.
- **Sürüm Uyumu:** starter 0.2.1 (ABI 1) ve REST 4.4.1 (ABI 28) destekler; WebFlux ve JDBC kapsam dışıdır.

## 0.2.0 - 2026-08-13

Delivers production-gated Spring Servlet MVC and embedded REST telemetry with no code changes.

- **Spring Boot Starter:** Adds starter 0.2.0 with exact 5xx counts, sampling, and a 1-thread HTTP/2 Rust exporter.
- **Bounded Telemetry:** Tracks RSS, threads, HTTP, Dubbo, and Redis within +3 MiB RSS and zero added REST threads.
- **Version Alignment:** Supports Servlet MVC and REST 4.4.0 on Win/Linux x64; excludes WebFlux and JDBC profiling.

Kod değişikliği olmadan üretim doğrulamalı Spring Servlet MVC ve gömülü REST telemetrisi sunar.

- **Spring Starter:** 0.2.0 starter ile kesin 5xx sayımı, örnekleme ve tek thread'li HTTP/2 Rust exporter ekler.
- **Sınırlı İzleme:** RSS, thread, HTTP, Dubbo ve Redis'i +3 MiB RSS içinde ve sıfır ek REST thread'le izler.
- **Sürüm Uyumu:** Win/Linux x64'te Servlet MVC ve REST 4.4.0 destekler; WebFlux ve JDBC kapsam dışıdır.
