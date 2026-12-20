package com.example.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Settings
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
import com.example.core.ReaderSettings
import com.example.hardware.DeviceTelemetry
import com.example.hardware.HyperOsOptimizer
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusPill
import com.example.ui.components.ToggleSettingRow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceSetupTab(
    settings: ReaderSettings,
    telemetry: DeviceTelemetry,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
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
            }
        }

        item {
            SectionCard(
                title = "Sistem Kısayolları",
                subtitle = "HyperOS 4 ve Android izin ekranlarına doğrudan gidin.",
                icon = Icons.Rounded.Build,
                accent = MaterialTheme.colorScheme.secondary
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShortcutButton("Erişilebilirlik Ayarları", "shortcut_accessibility") {
                        HyperOsOptimizer.openAccessibilitySettings(context)
                    }
                    ShortcutButton("Üstte Gösterme İzni", "shortcut_overlay") {
                        HyperOsOptimizer.openOverlayPermissionSettings(context)
                    }
                    ShortcutButton("Pil Optimizasyonu (Kısıtlama Yok)", "shortcut_battery") {
                        HyperOsOptimizer.openBatterySettings(context)
                    }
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
            SectionCard(
                title = "İnce Okuma Ayarları",
                subtitle = "Gereksiz tekrarları ve gürültüyü kontrol edin.",
                icon = Icons.Rounded.Settings,
                accent = MaterialTheme.colorScheme.primary
            ) {
                ToggleSettingRow(
                    title = "Liste Sırası Duyurma",
                    description = "Örneğin '3/10' şeklinde öğe sırasını sona ekler.",
                    checked = settings.announceCollectionIndex,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(announceCollectionIndex = v) } },
                    testTag = "switch_collection_index"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Pencere Geçişleri",
                    description = "Klavye ve araç çubukları filtrelenerek uygulama geçişleri duyurulur.",
                    checked = settings.announceWindowTransitions,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(announceWindowTransitions = v) } },
                    testTag = "switch_window_transitions"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Titreşim Geri Bildirimi",
                    description = "Dokunuş anında hafif titreşim verir.",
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
                    text = "Çift tıklamasız tek dokunuş mimarisi • Yerel & Çevrimdışı",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                )
            }
        }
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
