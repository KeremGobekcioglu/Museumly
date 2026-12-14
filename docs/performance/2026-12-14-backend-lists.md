# Performans testi: tüm listeler Museumly backend'inde

- **Tarih:** 2026-12-14, iki koşu
  - Koşu 1: 03:12:16 – 03:14:00 (104 sn)
  - Koşu 2: 03:14:01 – 03:16:05 (124 sn)
- **Cihaz:** `emulator-5554` (1080x2400)
- **Sürüm:** `9d91916` (`feature/backendLists`), test için yeniden derlenen debug APK. Uygulama kaldırılıp sıfırdan kuruldu.
- **Başlangıç durumu:** her koşudan önce `pm clear com.kg.museumly` (veri ve önbellek silindi)
- **Ölçüm:** OkHttp logcat süreleri. API süresi yanıtın başlıklarına kadar geçen zamandır; gövde indirme, parse ve çizim dahil değildir.
- **Gezinme:** adb ile otomatik (kaydırma ve dokunma).

## Özet: önceki testle karşılaştırma

[Önceki test](2026-12-13-before-backend.md): Cleveland müzenin API'sinden doğrudan, Met backend'den geliyordu. Yeni testte müze API'sine hiç istek gitmedi; bütün listeler `museumly.keremgobekcioglu.com/artwork-lists/...` adresinden geldi.

| API süresi (medyan) | Önce: Cleveland (doğrudan) | Önce: Met (backend) | Şimdi: backend (ikisi birlikte) |
|---|---|---|---|
| Tüm istekler | 474 ms (n=44) | 396 ms (n=13) | **38 ms** (n=60) |
| 20'lik sayfalar | 849 ms (n=11) | 396 ms (n=11) | **39 ms** (n=30) |
| En yavaş | 3303 ms | 2077 ms | **813 ms** |

| Ekran | Önce | Şimdi |
|---|---|---|
| Eras timeline'ın 15 isteğinin tamamlanması | yaklaşık 11 sn / 5 sn | **yaklaşık 0,9 sn** (iki koşuda da) |
| Medieval sayacı (20 kaydırma) | 17 | **21** |

Liste yanıtları artık müzeye göre ayrılamıyor (aynı adres), bu yüzden tek sütun var. Backend'in neden bu kadar hızlı yanıt verdiği (ör. önbellek) incelenmedi.

## Yorum: 38 ms neden bu kadar düşük

38 ms'lik medyanın tamamı kod değişikliğinden gelmiyor. Aynı gün, aynı kodla
yapılan daha önceki ölçümde backend medyanı 102–115 ms çıkmıştı. Kod aynı
olduğu halde süre yaklaşık üçte birine düştü. En olası iki sebep (ikisi de
ayrıca ölçülmedi):

- **Sunucu önbelleği ısındı.** Step 4 ölçümlerine göre bir listenin ilk
  okunuşu her eser için bir disk okuması yapıyor; aynı sayfa ikinci kez
  okunduğunda 1 ms'nin altına iniyor. Önceki koşular, bu testte okunan
  sayfaları Postgres'in belleğine almış olabilir.
- **Bağlantı tekrar kullanılıyor.** Artık bütün liste istekleri tek bir
  adrese gidiyor. TLS bağlantısı bir kez kuruluyor (ilk istek 793–813 ms),
  sonraki istekler aynı bağlantıyı kullanıyor. Önceki testte Cleveland ayrı
  bir host'tu.

Bu yüzden gerçek bir kullanıcının ilk açılışı 38 ms'den yavaş olur, ama yine
de önceki duruma göre çok daha hızlıdır. "10 kat hızlandı" gibi bir özet
yazılacaksa bu iki etken birlikte belirtilmeli.

## Gezilen yerler

**Galeri: 7 departmanın 7'si** (her birinde 20 kaydırma, hepsinde sayaç 21)

| Koşu | Departman |
|---|---|
| 1 | European, Egypt & Near East, Asia, Greek & Roman |
| 2 | Islamic, Medieval, Africa, Oceania & Americas |

**Eras: timeline'daki 15 çağın 6'sı**

| Koşu | Timeline'da görülen | "More from" sayfası açılan |
|---|---|---|
| 1 | BC 3000 öncesi | Prehistory |
| 2 | 1000 BC, AD 1, 1200, 1600s, 1900s | AD 1, 1900s |

Profile sekmesi gezilmedi.

## API süreleri (iki koşu)

| | Koşu 1 | Koşu 2 | Toplam |
|---|---|---|---|
| İstek sayısı (hepsi HTTP 200) | 28 | 32 | 60 |
| Ortalama | 70 ms | 65 ms | 67 ms |
| **Medyan** | **39 ms** | **36 ms** | **38 ms** |
| p90 | 64 ms | 62 ms | 64 ms |
| En hızlı / en yavaş | 28 / 813 ms | 27 / 793 ms | 27 / 813 ms |
| 20'lik sayfalar, medyan | 42 ms (n=13) | 38 ms (n=17) | 39 ms (n=30) |

En yavaş istek iki koşuda da ilk istek (`european?after=0&size=20`, 813 ve 793 ms). Muhtemelen bağlantı kurulumu dahil; ayrıca ölçülmedi.

## Görsel süreleri

| Kaynak | Koşu | Adet | Ortalama | Medyan | p90 | En yavaş | Ort. boyut |
|---|---|---|---|---|---|---|---|
| Cleveland CDN | 1 | 125 | 113 ms | 58 ms | 364 ms | 486 ms | 238 KB |
| Cleveland CDN | 2 | 196 | 247 ms | 227 ms | 462 ms | 804 ms | 286 KB |
| images.metmuseum.org | 1 | 97 | 105 ms | 63 ms | 198 ms | 599 ms | 64 KB |
| images.metmuseum.org | 2 | 104 | 78 ms | 58 ms | 155 ms | 504 ms | 76 KB |

Görseller hâlâ doğrudan müzelerin sunucularından geliyor. Bu yüzden görsel sürelerindeki fark backend değişikliğine bağlanamaz. Cleveland görselleri yaklaşık 4 kat büyük.

## Gözlemler
- **1900s "More from" sayfası:** hızlı kaydırmadan hemen sonra kutular boştu, yaklaşık 3 sn sonraki görüntüde görseller gelmişti.
- **Prehistory "More from" sayfası:** ilk görüntüde yalnızca sol sütun görünüyordu; sonraki görüntüde iki sütun da doluydu.
- **`Canceled` kayıtları:** koşu 1'de 5 (önce 19), koşu 2'de 64 (önce 14). Hepsi
  "More from" sayfalarındaki hızlı kaydırma sırasında ve hepsi Cleveland
  görselleri: liste isteklerinde iptal yok (koşu 1: 28/28, koşu 2: 32/32
  tamamlandı); Met görsellerinde de yok. Muhtemelen Cleveland görselleri
  yaklaşık 4 kat büyük olduğu için hızlı kaydırmada inişleri bitmeden kutu
  ekrandan çıkıyor. Sayım: her host için başlayan istekler eksi tamamlanan
  yanıtlar (koşu 1: 130 − 125 = 5, koşu 2: 260 − 196 = 64); fark, `Canceled`
  satırı sayısına eşit.
- Loglarda `FATAL` kaydı yok; iptaller dışında başarısız istek yok.

## Sınırlar
- Emülatör, tek ağ, iki kısa koşu.
- Kaydırma hızı ve zamanlaması önceki testle birebir aynı olmayabilir; görsel adetleri ve `Canceled` sayıları bundan etkilenir.
- Önceki testteki istekler farklı adres ve yanıt gövdelerine sahipti; karşılaştırma kullanıcı açısından aynı ekranlar üzerindendir.
