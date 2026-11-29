# Performans Ölçüm Sözleşmesi

[English](MEASUREMENT.md) | [Turkish](MEASUREMENT.tr.md)

Bu rehber bakım ve geliştirme ekibi içindir. Bu araçlar uygulamanın çalışma zamanı bağımlılığı değildir.

## Ne Değişti?

Gözlemci, ölçülen uygulamanın kaynak grubunun (`cgroup`) dışında çalışır. `/proc` ve cgroup v2 dosyalarını doğrudan okur. Her örnekte uygulamanın içinde shell, `awk` veya `cat` başlatmaz. Yük döngüsü yalnız yük üreticisinin bitip bitmediğini kontrol eder.

Gözlemci yine sunucunun CPU'sunu kullanır ve çekirdek sayaçlarını okur. Ayrı kaynak hesabı, sıfır etki anlamına gelmez. Uygulama, yük üreticisi, collector ve gözlemci için CPU rollerini ayırın. Yeni bir performans kazancı açıklamadan önce gözlemci açık/kapalı etkisini ölçün.

## Metrikleri Doğru Okuyun

| Metrik | Anlamı |
| --- | --- |
| Süreç RSS | `smaps_rollup` üzerinden okunan yerleşik süreç belleğidir. Paylaşılan sayfalar da bu değere dahildir. |
| PSS | Paylaşılan sayfaların, onları kullanan süreçlere bölünmüş karşılığıdır. Teşhis için kaydedilir. |
| Anonymous bellek | `smaps_rollup` içindeki `Anonymous` değeridir. Yalnız Java heap değildir. |
| Container belleği | Hedef cgroup'un `memory.current` değeridir. Süreç RSS'i ile aynı şey değildir. |
| Yükte örneklenen tepe | Yük penceresinde görülen en yüksek değerdir. Saniyede bir ölçüm, daha kısa sıçramaları kaçırabilir. |
| Gözlem süresindeki tepe | Gözlemcinin başlangıcından itibaren görülen en yüksek değerdir. Isınmayı içerebilir. Çekirdeğin süreç ömrü boyunca tuttuğu tepe değildir. |
| `VmHWM` | Çekirdeğin tuttuğu süreç RSS tepesidir. Ayrı kaydedilir. Ölçüm aralığı değişince sıfırlanmaz. |
| Yararlı RPS | Saniyede tamamlanan 2xx ve 3xx yanıtlardır. Yalnız HTTP 200 sayısı değildir. |
| p99 | Bir `wrk` koşusunun milisaniye cinsinden yüzdelik değeridir. Koşu p99'larının medyanı, tüm isteklerin ortak p99'u değildir. |
| CPU ve kısıtlanma | Sayaç farkları gerçek gözlem süresine bölünür. Ayarlanan test süresi doğrudan payda yapılmaz. |

Spring ölçümü bellek penceresini `orchestrated_wrk_window` olarak kaydeder. Bu pencere, komut başlatma ve bitiş kontrolü gecikmesini içerir. İlk ve son isteğin kesin zaman damgası değildir. RPS hesabında `wrk`'nin kendi istek sayısı ve süresi kullanılır.

## Geçerli Kanıt Kuralları

- Ham yük loglarını, tüm bellek satırlarını, faz zamanlarını, image ve kaynak kimliklerini saklayın.
- Her yük çağrısında eksiksiz ve tek bir `METRIC` kaydı bulunmalıdır.
- Bağlantı, okuma, yazma veya zaman aşımı hatası varsa ölçümü geçerli saymayın. HTTP durum hatalarını ayrıca değerlendirin.
- Eksik, bozuk, tekrarlanan veya sırası değişen örnekleri reddedin. Bu satırları sessizce atmayın.
- Beklenen her çift, rota, eşzamanlılık ve önce/sonra kolu tam bir kez bulunmalıdır.
- Olmayan çekirdek sayacını sıfır göstermeyin. Örneğin bazı eski cgroup v2 çekirdeklerinde toplam `kernel` bellek alanı yoktur.
- Gözlemci hedef cgroup içindeyse ölçümü reddedin. Hedef süreç ve cgroup kimlikleri değişmemelidir.
- Eski sonuçlardan tahmini bir gözlemci maliyeti çıkarmayın.

`analyze_owner_ab.ps1`, eksiksiz ve başarılı karşılaştırmada `0`, eksiksiz fakat başarısız karşılaştırmada `2`, eksik veya geçersiz kanıtta `1` döndürür. Mevcut analiz dizininin üzerine yazmaz.

## GC Politikası ve Yayın Kanıtı

`spring_boot_gate.ps1` varsayılan olarak `-SteadyMemoryMode natural` kullanır. İki kol da aynı boşta bekleme süresini uygular. Zorunlu GC çağrılmaz.

`-SteadyMemoryMode post-gc`, Spring için ayrı bir teşhis deneyidir. `diagnostic-reclaim` olarak işaretlenir. Yayın kabul kanıtı olamaz. REST tarafında eşdeğer zorunlu GC endpoint'i bulunmadığı için bu seçenek reddedilir.

Şema 2, çalışma zamanı kaynakları yanında ölçüm kaynaklarının kimliğini de kanıta bağlar. Eski gözlemciyle alınan sonuçlar yeni sürümün kabulü için sessizce kullanılamaz. Bellek, RPS ve p99 sayısal sınırları gevşetilmedi.

## Kontrolleri Çalıştırın

Aşağıdaki komutları onaylı test ortamında, repository kökünden çalıştırın. Bunlar ölçüm araçlarını doğrular. Ürün yük testinin yerine geçmez.

```powershell
python3 -m unittest discover -s benchmark -p test_proc_observer.py -v
pwsh -NoProfile -File benchmark/test_measurement_contract.ps1
pwsh -NoProfile -File benchmark/test_owner_analysis.ps1
```

Mevcut ownership karşılaştırmasını tekrar analiz ederken yeni bir çıktı dizini kullanın:

```powershell
./benchmark/analyze_owner_ab.ps1 `
    -Evidence /work/p03-evidence `
    -OutputDirectory /work/p03-reanalysis-schema2 `
    -Routes detail,segment -Concurrency 16,64 -Pairs 3
```

Kanıt kökünde `ab-repaired-results` ve beklenen tüm koşular bulunmalıdır. Yalnız segment içeren eski koşuyu `-Routes segment` ile analiz edin. Bu koşu, eksik detail sonuçlarının yerine geçmez.

## Doğrulamanın Sınırı

9 Kasım 2026 tarihinde EmaTech üzerinde Python gözlemci/bağlantı boşalma testleri, yedi PowerShell test betiği, ayrı cgroup canlı gözlemci testi, aynı cgroup'u reddetme testi ve P10 için altı histogram sınır/yeniden kullanım kontrolü geçti. P10 kontrolünde yalnız derlemeyi sağlayan HTTP client test sınıfı kullanıldı. Gerçek client performansı bu testle doğrulanmadı.

Eski P03 sonuçları hâlâ altı çiftin yalnız ikisinde sınırları geçti. Bu düzeltme o performans maddesini kapatmıyor. Bu kontroller kapsamında yeni tam yük A/B'si ve Docker başlatıcısının uçtan uca testi yapılmadı. Boşta gözlemci CPU ölçümü, yük altında gözlemci açık/kapalı karşılaştırmasının yerine geçmez.
