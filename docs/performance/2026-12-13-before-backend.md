# Performans testi: Cleveland API ve Met backend

- **Tarih:** 2026-12-14, iki koşu
  - Koşu 1: 01:26:17 – 01:27:47 (90 sn)
  - Koşu 2: 01:31:40 – 01:33:16 (96 sn)
- **Cihaz:** `emulator-5554` (1080x2400)
- **Sürüm:** emülatörde yüklü debug build (kurulum 14.12 01:24). Repo HEAD `899130e`. Test için yeniden derlenmedi.
- **Başlangıç durumu:** her koşudan önce `pm clear com.kg.museumly` (veri ve önbellek silindi)
- **Ölçüm:** OkHttp logcat süreleri. API süresi yanıtın başlıklarına kadar geçen zamandır; gövde indirme, parse ve çizim dahil değildir.

## Önemli: Cleveland backend'i bu testte ölçülmedi
Bu rapordaki "Cleveland" süreleri, uygulamanın müzenin API'sini (`openaccess-api.clevelandart.org`) **doğrudan** çağırmasına aittir. "Met" süreleri ise kendi backend'ine (`museumly.keremgobekcioglu.com`) aittir. Cleveland'ı backend'e taşıyan değişiklik test edilen sürümde yok; `git fetch` sonrası repodaki dallarda da böyle bir commit görülmedi. Aşağıdaki sayılar, geçiş **öncesi** durum için referans olarak kullanılabilir.

## Gezilen yerler

**Galeri: 7 departmanın 7'si** (her birinde 20 kaydırma)

| Koşu | Departman (ulaşılan sayaç) |
|---|---|
| 1 | European (21), Egypt & Near East (20), Asia (21), Greek & Roman (21) |
| 2 | Islamic (21), Medieval (17), Africa, Oceania & Americas (21) |

**Eras: timeline'daki 15 çağın 6'sı**

| Koşu | Timeline'da görülen | "More from" sayfası açılan |
|---|---|---|
| 1 | BC 3000 öncesi | Prehistory |
| 2 | 1000 BC, AD 1, 1200, 1600s, 1900s | AD 1, 1900s |

Profile sekmesi gezilmedi.

## API süreleri (iki koşu birlikte)

| | Cleveland | Met (senin backend'in) |
|---|---|---|
| İstek sayısı (hepsi HTTP 200) | 44 | 13 |
| Ortalama | 626 ms | 509 ms |
| **Medyan (tipik)** | **474 ms** | **396 ms** |
| En hızlı / en yavaş | 154 / 3303 ms | 133 / 2077 ms |

### 20'lik sayfalar (en adil karşılaştırma)

| | Cleveland (n=11) | Met (n=11) |
|---|---|---|
| Ortalama | 1145 ms | 530 ms |
| **Medyan** | **849 ms** | **396 ms** |
| En yavaş | 3303 ms (Medieval, ilk sayfa) | 2077 ms (department=11, ilk Met isteği) |

### Koşulara göre medyan

| | Cleveland | Met |
|---|---|---|
| Koşu 1, tüm istekler | 606 ms (n=23) | 418 ms (n=7) |
| Koşu 2, tüm istekler | 299 ms (n=21) | 355 ms (n=6) |
| Koşu 1, 20'lik sayfalar | 769 ms (n=6) | 452 ms (n=6) |
| Koşu 2, 20'lik sayfalar | 939 ms (n=5) | 333 ms (n=5) |

**Koşu 2'de tüm isteklerin medyanında Cleveland daha hızlı görünüyor.** Nedeni timeline'ın küçük (2–3 eserlik) Cleveland istekleri: koşu 1'de medyan 606 ms, koşu 2'de 294 ms. Bunlar koşu 1 ile aynı URL'ler, yani Cleveland tarafında önbellekten dönmüş olabilir (doğrulanmadı). 20'lik sayfalarda Met iki koşuda da hızlı.

## Görsel süreleri

| Kaynak | Koşu | Adet | Ortalama | Medyan | p90 | En yavaş | Ort. boyut |
|---|---|---|---|---|---|---|---|
| Cleveland CDN | 1 | 118 | 294 ms | 374 ms | 396 ms | 789 ms | 249 KB |
| Cleveland CDN | 2 | 170 | 289 ms | 304 ms | 580 ms | 1114 ms | 247 KB |
| images.metmuseum.org | 1 | 75 | 135 ms | 164 ms | 187 ms | 392 ms | 63 KB |
| images.metmuseum.org | 2 | 66 | 128 ms | 111 ms | 202 ms | 457 ms | 73 KB |

Görseller backend'inden değil, doğrudan müzelerin sunucularından geliyor. Cleveland görselleri yaklaşık 3–4 kat büyük.

## Gözlemler
- **Eras timeline** istekleri sırayla gidiyor. Tamamlanma süresi koşu 1'de yaklaşık 11 sn, koşu 2'de yaklaşık 5 sn. Neredeyse hepsi Cleveland.
- **Medieval:** ilk Cleveland sayfası 4,1 sn sürdü (repository ölçümü). Kaydırmalar sayfa gelmeden başladığı için sayaç 17'de kalmış olabilir.
- **Medieval, 17. eser:** ekran görüntüsünde başlık vardı ama görsel henüz yoktu.
- **AD 1 "More from" sayfası:** hızlı kaydırmadan hemen sonraki görüntüde kutular boştu. Sonradan dolup dolmadığına bakılmadı.
- Loglarda `FATAL` kaydı yok. `Canceled` istek sayısı: koşu 1'de 19, koşu 2'de 14 (hızlı kaydırmada beklenir).
- İçerik notu: European galerisinde Met'ten siyah-beyaz boş bir çerçeve ("Frame") göründü.

## Sınırlar
- Emülatör, tek ağ, iki kısa koşu. Met için örnek sayısı az (13).
- İki API farklı departman ve sorgular için çağrıldı; yanıt gövdeleri de aynı değil.
