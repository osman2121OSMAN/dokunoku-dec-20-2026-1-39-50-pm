# DokunOku Lite v1.6.0 — Evrensel Parmakla Tara, Kısa Tıklamayla Açma ve Mesajlar Alan Seçimi Planı

Gerçek **POCO F9 Ultra (HyperOS 4.0.4.0, Android 17)** testinde çalışan ana ekran deneyimi ve hafif 3 sekmeli yapı korunarak; `Parmakla Tara` modunun Mesajlar (Akbank SMS) ve Ayarlar (`Wi-Fi`, `Bluetooth`, `Mobil ağlar`) dahil tüm uygulamalarda çalışması, kısa dokunuşla öğe açılabilmesi ve `Seç ve Dinle` dikdörtgen seçiminin Mesajlar ekranında metni eksiksiz okuması sağlanır.

## Kullanıcı Onayları ve Kritik Kararlar

> [!IMPORTANT]
> Önceki aşamada netleştirilen her iki kullanım tercihi doğrudan mimariye uygulanacaktır.

- **Onaylanan Karar 1:** `Parmakla Tara` açıkken kısa tıklamayla bir uygulama veya ayar açıldığında **`Tara` modu açık kalır** (dokunuş geçici olarak alt katmana iletilip tarama hemen yeniden aktif olur).
- **Onaylanan Karar 2:** Mesajlar ekranında `Seç ve Dinle` ile dikdörtgen çizildiğinde **yalnızca kutuya değen (`Rect.intersects`) metinler** yukarıdan aşağıya sırayla okunur; kutuya değmeyen başlık veya saat bilgisi eklenmez.

## 1. Genel Bakış ve Hedef

- **Ne Yapar:** Ana ekranda sorunsuz çalışan `Parmakla Tara` ve `Seç ve Dinle` özelliklerini tüm uygulamalara (Ayarlar, Mesajlar, diyaloglar ve açılır pencereler) taşır; tarama sırasında parmağı kaydırarak okuma ile kısa dokunuşla öğeyi açma davranışını tek akışta birleştirir.
- **Hedef Cihaz:** POCO F9 Ultra (`26077PC53G`, HyperOS 4.0.4.0, Android 17, `arm64-v8a`), çift tıklamasız tek dokunuş mimarisi (`FLAG_REQUEST_TOUCH_EXPLORATION_MODE` kesinlikle kapalı).
- **Temel Değer:** Ek izin, AI, Firebase veya OCR eklemeden (`~12,6 MB` Lite yapı korunarak) tüm telefon genelinde güvenilir tarama ve okuma.

## 2. Kullanıcı Deneyimi ve Etkileşim Akışı

- **Ana Ekran ve Uygulama İçi Tarama:** Kullanıcı yüzen düğmeden veya Ana Sayfa'dan `Tara` modunu açar. Parmağını `Getir`, `Brave`, `Wi-Fi`, `Bluetooth`, `Mobil ağlar` veya Akbank SMS balonlarının üzerinde gezdirdikçe anında yeşil odak kutusu, kısa `"tık"` sesi, canlı alt yazı çubuğu ve sesli okuma tetiklenir; aynı öğenin üstünde durdukça tekrar etmez.
- **Kısa Dokunuşla Açma (Tara Modu Açık Kalarak):** Kullanıcı parmağını kaydırmadan tek bir noktaya kısa dokunduğunda (küçük hareket ve kısa süre eşiği içinde), şeffaf tarama katmanı dokunmayı geçici olarak altındaki uygulamaya/simgeye geçirir, sistem düzeyinde gerçek bir dokunuş gönderir ve ardından **`Tara` modunu açık tutarak** hemen yeniden dinlemeye geçer.
- **Mesajlar `Seç ve Dinle` Alan Okuma:** Kullanıcı dikdörtgen çizip bıraktığında geçici seçim katmanı kaldırılır, ekran ağacı tazelenir ve yalnızca çizilen kutuyla kesişen metinler yukarıdan aşağıya sırayla okunup canlı alt yazı çubuğunda gösterilir.
- **Görsel ve Yapısal Tutarlılık:** Mevcut koyu AMOLED 3 sekmeli Lite arayüz (`Ana Sayfa`, `Ses`, `Cihaz`), `NoiseFilter`, 3'lü HyperOS izin kartı ve `Yeşil Kutu Görünme Süresi` (`1 sn / 2 sn / 4 sn / Bir sonraki tıklamaya kadar`) aynen korunur.

## 3. Temel Ürün Kararları ve Ödünleşimler

- **Karar 1: Çoklu Pencere Önceliği ve Görünürlük Davranışı**
  - *Seçilen Yaklaşım:* Erişilebilirlik pencere listesi (`windows`) `layer` değerine göre yukarıdan aşağıya taranır; kendi paketimiz (`com.aistudio.dokunoku.pfrxkt`), erişilebilirlik overlay'leri (`TYPE_ACCESSIBILITY_OVERLAY`) ve klavye (`TYPE_INPUT_METHOD`) pencereleri tamamen atlanır. En üstteki gerçek `TYPE_APPLICATION` penceresi (ve varsa üstündeki diyalog/açılır pencere) seçilip özyinelemeli olarak (`depth <= 40`) taranır. HyperOS'ta tam ekran şeffaf katman varken alt düğümlerin geçici olarak görünmez raporlanabilmesi nedeniyle alt ağaç taraması erken kesilmez.
  - *Neden:* Ana ekranda çalışıp Ayarlar ve Mesajlar içinde sessiz kalmanın temel nedeni kendi overlay penceresinin veya sistem katmanının öne geçmesi ve katmanlı görünüm ağacında erken çıkış yapılmasıdır.
- **Karar 2: Ham Ekran Koordinatı ve En Küçük Düğüm Eşleşmesi**
  - *Seçilen Yaklaşım:* Overlay dokunma olaylarından her zaman `rawX / rawY` kullanılır ve `getBoundsInScreen` ile doğrudan karşılaştırılır. `(x, y)` noktasını kapsayan ve boş olmayan (`text`, `contentDescription`, `stateDescription`) en küçük alanlı düğüm seçilir; doğrudan metni boş bir satır/anahtar konteyneri yakalanırsa yalnızca o satır içindeki etiketli çocuk/kardeş metinler birleştirilir.
  - *Neden:* Ayarlar satırları ve SMS balonlarında ikon/anahtar ile metin ayrı düğümlerde yer alabildiği için yüksek doğruluk sağlar.
- **Karar 3: Geçici Dokunuş İletimi (`dispatchGesture`) ile `Tara` Modunu Açık Tutma**
  - *Seçilen Yaklaşım:* Kısa dokunuş algılandığında tarama katmanına geçici olarak `FLAG_NOT_TOUCHABLE` eklenir, kısa bekleme sonrası tam `(rawX, rawY)` noktasına gerçek dokunuş hareketi gönderilir; hareket tamamlandığında (veya emniyet zaman aşımında) bayrak kaldırılır ve `Tara` modu aktif kalır.
  - *Neden:* Dokunmatik kilidi riski olmadan hem tarama hem açma tek modda kesintisiz çalışır.
- **Karar 4: Dikdörtgen Seçimde Katman Kaldırma Sonrası Taze Tarama**
  - *Seçilen Yaklaşım:* `Seç ve Dinle` dikdörtgeni bırakıldığında seçim katmanı kaldırılır, pencere yöneticisinin güncellemesi için kısa bir kare beklenir ve gerçek `TYPE_APPLICATION` penceresinin kök düğümü `Rect.intersects` ile taranır. Yalnızca kesişen düğümler `rect.top` (ardından `rect.left`) sırasıyla birleştirilir.
  - *Neden:* Akbank SMS ekranı gibi katmanlı sohbet görünümlerinde `"Seçilen alanda metin yok"` hatasını ve bayat düğüm okumasını önler.

## 4. Teknik Mimari ve Veri Akışı

```text
┌────────────────────────────────────────────────────────────────────┐
│                    DokunOku Lite v1.6.0 (build 7)                  │
├────────────────────────────────────────────────────────────────────┤
│                                                                    │
│  [Yüzen Katman — Parmakla Tara / Seç ve Dinle]                     │
│     │                                                              │
│     ├── Kaydırma (ACTION_MOVE, rawX/rawY)                          │
│     │      └──► Pencere Seçici (windows, layer ↓)                  │
│     │             • Atla: kendi paket, ACCESSIBILITY_OVERLAY, IME  │
│     │             • Seç : en üst TYPE_APPLICATION (+ dialog/popup) │
│     │             • Tara: recursive (depth ≤ 40) + min-area hit    │
│     │             └──► Yeşil Kutu + "Tık" + Canlı Alt Yazı + TTS   │
│     │                                                              │
│     ├── Kısa Tık (< 18 px, < 250 ms)                               │
│     │      └──► Katmana geçici FLAG_NOT_TOUCHABLE                  │
│     │             └──► dispatchGesture(rawX, rawY)                 │
│     │                    └──► Bitiş / Zaman aşımı: Tara açık kalır │
│     │                                                              │
│     └── Dikdörtgen Seçim (Seç ve Dinle)                            │
│            └──► Seçim katmanını kaldır + kısa tazeleme             │
│                   └──► Rect.intersects (yalnız kesişen metinler)   │
│                          └──► rect.top sırası → Alt Yazı + TTS     │
│                                                                    │
├────────────────────────────────────────────────────────────────────┤
│  Erişilebilirlik Ayarı: canPerformGestures=true                    │
│                         flagRetrieveInteractiveWindows             │
│                         FLAG_REQUEST_TOUCH_EXPLORATION_MODE KAPALI │
└────────────────────────────────────────────────────────────────────┘
```

- **Durum ve Sürüm Stratejisi:** Mevcut `ReaderSettings` ve DataStore yapısı korunur; `versionCode = 7`, `versionName = "1.6.0"` olarak artırılır (`applicationId = "com.aistudio.dokunoku.pfrxkt"` ve imzalama anahtarı değişmez, böylece `v1.5.0` üzerine veri kaybı olmadan kurulur).
- **Doğrulama Planı:**
  - Birim testleri: pencere filtreleme/öncelik kuralları, kısa dokunuş eşiği sınıflandırıcısı, dikdörtgen kesişim sıralaması ve mevcut tüm çekirdek testler.
  - Derleme & güvenlik: tam `compile_applet`, `:app:testDebugUnitTest`, gizli anahtar taraması, `accessibility_service_config.xml` bayrak doğrulaması, boyut ve SHA-256 ölçümü (`DokunOku-Lite-v1.6.0.apk`).
