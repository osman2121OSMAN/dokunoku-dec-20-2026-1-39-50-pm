# Master Sandbox — Aşamalı Doğrulama ve Test Planı (Madde 36)

Bu belge, **Master Sandbox** (`com.master.sandbox`) mimarisinin tüm katmanlarını (Faz 1, Faz 2, ağ/reklam engelleme, performans, kurtarma, güvenlik ve arayüz) kapsayan aşamalı test planını tanımlar. Tüm birim ve Robolectric testleri **VpnService olmadan** çalışır ve fiziksel cihaz gerektiren kontroller ayrı başlık altında listelenir.

---

## Faz A — Birim ve Robolectric Doğrulama (Otomatik — `PASS` / `FAIL`)

| Aşama | Hedef Senaryo | Kapsanan Modüller | Test Sınıfı |
| --- | --- | --- | --- |
| A1 | **Basit APK (Standart Uygulama)** | `SandboxClassLoader`, `SlotManager`, `StorageIsolator`, `IoRedirectBridge`, `ProcessManager`, `SnapshotBackupManager`, `PermissionSandboxManager`, `ApiCompatGuard` | `SandboxEndToEndTest.simpleApkScenario_*` |
| A2 | **Reklamlı Uygulama** | `BlocklistEngine`, `InProcessNetInterceptor`, `AdBlockWebViewInterceptor` (HTTP 204 boş yanıt), `GmsBlockerProxy`, `GmsCompatibilityStub`, `NetStatsTracker` | `SandboxEndToEndTest.adSupportedAppScenario_*` |
| A3 | **Ağır Oyun (Unity / Unreal)** | `NativeLibLoader` (ARM64 + 16 KB ELF), `GameModeController`, `ResourceMonitor`, `ThermalPowerMonitor`, `DisplayProfileManager` (120Hz/144Hz + immersive + landscape), `SandboxCachePool`, `IsolatedCrashHandler`, `RecoveryManager` (Safe Mode) | `SandboxEndToEndTest.heavyUnityUnrealGameScenario_*` |
| A4 | **Çökme Kurtarma & Güvenli Mod** | `IsolatedCrashHandler` -> `RecoveryManager` rapor üretimi, ek hook kapatma, Safe Mode aktivasyonu ve çıkış | `RecoveryManagerTest` |
| A5 | **Kasa Kilidi (Vault Security)** | `VaultManager` (tuzlu PBKDF2 + AES-GCM, 5 başarısız deneme sonrası 30 sn kilitlenme, biyometri bayrağı, temizleme) | `VaultManagerTest` |
| A6 | **UI & Konsol Doğrulama** | `DebugConsoleScreen` (sekmeler, seviye filtresi, arama, dışa aktarma), `SecurityLockScreen` (PIN tuş takımı, hata metni, biyometri), `SlotDetailsSheet` (tüm kontrol panelleri) | `DebugConsoleAndLockUiTest` |

---

## Faz B — Statik Güvenlik ve Uyumluluk Kapısı

1. **VpnService Yasağı**: `app/src` ve derlenmiş `AndroidManifest.xml` / `classes*.dex` içinde `VpnService` veya `BIND_VPN_SERVICE` bulunmamalıdır.
2. **Gizli Anahtar Taraması**: Kaynak kod ve APK içinde hardcoded API anahtarı, token veya özel anahtar bulunmamalıdır.
3. **Android 14–16 Uyumluluk**:
   - Slot APK / DEX dosyaları yükleme öncesi salt-okunur (`0444` / `setReadOnly()`) olmalıdır.
   - Native `.so` kütüphaneleri `arm64-v8a` öncelikli ve `16 KB` (`-Wl,-z,max-page-size=16384`) hizalı olmalıdır.
   - `StubRegistry` bileşenlerinin tamamı `android:exported="false"` olmalıdır.
4. **Kod Temizliği**: `app/src` altında `TODO` veya `FIXME` bırakılmamalıdır.

---

## Faz C — Fiziksel Android Cihazda Doğrulanacaklar (`NOT TESTABLE` — Emülatörsüz Ortam)

| # | Test Maddesi | Önerilen Cihaz / Android Sürümü | Beklenen Sonuç |
| --- | --- | --- | --- |
| C1 | APK kurulumu ve veri kayıpsız üstüne güncelleme (`v1.15.0 -> v1.16.0`) | Android 14 / 15 / 16 (ARM64) | Mevcut slotlar, ayarlar ve Room logları korunarak açılır |
| C2 | Gerçek `AndroidKeyStore` donanım destekli PIN şifreleme | Güçlü kilit ekranlı cihaz | `usesKeystoreEncryption == true`, yeniden başlatma sonrası PIN doğrulanır |
| C3 | Sistem `BiometricPrompt` (parmak izi / yüz) | Biyometrik sensörlü cihaz (API 28+) | Başarılı doğrulamada kilit açılır, iptalde PIN tuş takımına döner |
| C4 | 120Hz / 144Hz yenileme hızı ve tam ekran çentik davranışı | Yüksek Hz ekranlı cihaz | Seçilen Hz `window.attributes` ile uygulanır, immersive sticky çalışır |
| C5 | Gerçek `ActivityThread.mInstrumentation` & `Binder` IPC proxy davranışı | Android 14–16 | Hidden API kısıtlamasında çökmeden güvenli fallback logu üretilir |
| C6 | Gerçek `PowerManager.getCurrentThermalStatus()` & PSS/RSS okuması | Snapdragon / ARM64 cihaz | Uzun oyun oturumunda termal seviyeye göre güç profili önerilir |
| C7 | Ağır Unity/Unreal APK gerçek başlatma, ses, kontrol ve tam ekran dönüşü | Android 14–16, 16 KB page-size çekirdek | Çökme olursa `IsolatedCrashHandler` ana uygulamayı ayakta tutar ve Safe Mode sunar |
| C8 | `DebugConsoleScreen` dışa aktarma paylaşım sayfası (`ACTION_SEND`) | Android 14–16 | Rapor panoya kopyalanır, cache dosyasına yazılır ve paylaşım menüsü açılır |
