package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.core.FocusBoxDuration
import com.example.core.ReaderSettings
import com.example.hardware.DeviceTelemetry
import com.example.hardware.HyperOsOptimizer
import com.example.hardware.SystemPermissionSnapshot
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusPill
import com.example.ui.components.ToggleSettingRow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceSetupTab(
    settings: ReaderSettings,
    permissions: SystemPermissionSnapshot,
    telemetry: DeviceTelemetry,
    onRefreshPermissions: () -> Unit,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. HyperOS 4 3-permission card
        item {
            SectionCard(
                title = "HyperOS 4 / POCO F9 Ultra İzinleri",
                subtitle = "Üç izin yeşil olduğunda tüm uygulamalar üzerinde sorunsuz çalışır.",
                icon = Icons.Rounded.Lock,
                accent = MaterialTheme.colorScheme.primary
            ) {
                DevicePermissionRow(
                    title = "Erişilebilirlik Servisi",
                    subtitle = if (permissions.accessibilityEnabled) "Açık — tek dokunuşlu okuma hazır" else "Ayarlar > Erişilebilirlik > DokunOku",
                    granted = permissions.accessibilityEnabled,
                    testTag = "perm_accessibility_row",
                    onClick = { HyperOsOptimizer.openAccessibilitySettings(context) }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                DevicePermissionRow(
                    title = "Diğer Uygulamaların Üzerinde Göster",
                    subtitle = if (permissions.overlayGranted) "Açık — yüzen düğme kullanılabilir" else "Tara ve Seç-Dinle düğmesi için gerekli",
                    granted = permissions.overlayGranted,
                    testTag = "perm_overlay_row",
                    onClick = { HyperOsOptimizer.openOverlayPermissionSettings(context) }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                DevicePermissionRow(
                    title = "Pil: Kısıtlama Yok",
                    subtitle = if (permissions.batteryUnrestricted) "Açık — arka planda kapanmaz" else "HyperOS pil tasarrufundan muaf tutun",
                    granted = permissions.batteryUnrestricted,
                    testTag = "perm_battery_row",
                    onClick = { HyperOsOptimizer.openBatterySettings(context) }
                )
                Spacer(modifier = Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = onRefreshPermissions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("refresh_permissions_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("İzinleri Yenile")
                }
            }
        }

        // 2. Focus box duration + reader fine-tuning
        item {
            SectionCard(
                title = "Okuma & Odak Kutusu Ayarları",
                subtitle = "Yeşil kutu süresi, liste sırası ve tekrar koruması.",
                icon = Icons.Rounded.Settings,
                accent = MaterialTheme.colorScheme.secondary
            ) {
                Text(
                    text = "Yeşil Kutu Görünme Süresi",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FocusBoxDuration.entries.forEach { option ->
                        FilterChip(
                            selected = settings.focusBoxDurationMs == option.durationMs,
                            onClick = {
                                onUpdateSettings { it.copy(focusBoxDurationMs = option.durationMs) }
                            },
                            label = { Text(option.labelTr) },
                            modifier = Modifier.testTag("focus_duration_${option.name.lowercase()}")
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Liste Sırası Duyurma",
                    description = "Örneğin '3/10' şeklinde öğe sırasını sona ekler.",
                    checked = settings.announceCollectionIndex,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(announceCollectionIndex = v) } },
                    testTag = "switch_collection_index"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Ana Ekrana Dönünce Sustur",
                    description = "Uygulamadan çıkınca yarım kalan uzun SMS okumasını durdurur.",
                    checked = settings.stopSpeechOnHomeReturn,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(stopSpeechOnHomeReturn = v) } },
                    testTag = "switch_stop_speech_home"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "URL ve Mersis Kısaltma",
                    description = "Uzun linkleri 'bağlantı', Mersis numaralarını 'Mersis' olarak kısaltır.",
                    checked = settings.shortenUrlsInTts,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(shortenUrlsInTts = v) } },
                    testTag = "switch_shorten_urls"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Kaydırma Konumunu Oku",
                    description = "Liste kaydırırken '14 ila 28 arası' duyurusu (varsayılan Kapalı).",
                    checked = settings.announceScrollPosition,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(announceScrollPosition = v) } },
                    testTag = "switch_scroll_announce"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Uzun Metinde Cümle Cümle Tara",
                    description = "Uzun Gemini/SMS yanıtlarında dokunulan cümleyi okur (varsayılan Açık).",
                    checked = settings.sentenceBySentenceLongText,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(sentenceBySentenceLongText = v) } },
                    testTag = "switch_sentence_by_sentence"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Uygulama geçişlerini seslendir",
                    description = "Kapalıyken '... Açıldı' anonsu ve alt yazı çıkmaz (varsayılan Kapalı).",
                    checked = settings.announceWindowTransitions,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(announceWindowTransitions = v) } },
                    testTag = "switch_window_transitions"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Titreşim Geri Bildirimi",
                    description = "Dokunuş ve taramada hafif titreşim verir.",
                    checked = settings.hapticsEnabled,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(hapticsEnabled = v) } },
                    testTag = "switch_haptics"
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Tekrar engelleme (Debounce)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "${settings.debounceWindowMs} ms",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = settings.debounceWindowMs.toFloat().coerceIn(300f, 1500f),
                    onValueChange = { v -> onUpdateSettings { it.copy(debounceWindowMs = v.toInt()) } },
                    valueRange = 300f..1500f,
                    modifier = Modifier.testTag("slider_debounce")
                )
            }
        }

        // 3. Device telemetry + shortcuts
        item {
            SectionCard(
                title = telemetry.modelLabel,
                subtitle = telemetry.androidVersionLabel,
                icon = Icons.Rounded.Phone,
                accent = MaterialTheme.colorScheme.primary
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPill(label = telemetry.primaryAbi, accent = MaterialTheme.colorScheme.primary)
                    StatusPill(
                        label = "${telemetry.currentRefreshRateHz}/${telemetry.maxRefreshRateHz} Hz",
                        accent = MaterialTheme.colorScheme.secondary
                    )
                    StatusPill(
                        label = if (telemetry.isBatteryUnrestricted) "Pil: Kısıtlama Yok" else "Pil: Kısıtlı",
                        accent = if (telemetry.isBatteryUnrestricted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShortcutButton("HyperOS Otomatik Başlatma", "shortcut_autostart") {
                        HyperOsOptimizer.openHyperOsAutoStart(context)
                    }
                    ShortcutButton("Uygulama Bilgileri", "shortcut_app_details") {
                        HyperOsOptimizer.openAppDetails(context)
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "DokunOku Lite v${BuildConfig.VERSION_NAME} • build ${BuildConfig.VERSION_CODE}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "185 Hz akıcı tarama • Cümle cümle okuma • Yerel & Çevrimdışı",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                )
            }
        }
    }
}

@Composable
private fun DevicePermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val tint = if (granted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = if (granted) "İzin verildi" else "İzin gerekli",
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = "Ayarlara git",
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ShortcutButton(
    label: String,
    testTag: String,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label)
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null
            )
        }
    }
}
