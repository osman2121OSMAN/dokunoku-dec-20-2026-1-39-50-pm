package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.FocusBoxDuration
import com.example.core.ReaderSettings
import com.example.hardware.HyperOsOptimizer
import com.example.hardware.SystemPermissionSnapshot
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusPill
import com.example.ui.components.ToggleSettingRow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeTab(
    settings: ReaderSettings,
    permissions: SystemPermissionSnapshot,
    accessibilityConnected: Boolean,
    overlayRunning: Boolean,
    lastSpokenText: String,
    isSpeaking: Boolean,
    onMasterToggle: (Boolean) -> Unit,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onOverlayToggle: (Boolean) -> Unit,
    onStartSelectToSpeak: () -> Unit,
    onStartFingerScan: () -> Unit,
    onReadScreen: () -> Unit,
    onStopSpeech: () -> Unit,
    onRefreshPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activeAccent = if (settings.engineEnabled && accessibilityConnected) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.tertiary
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Master control card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    width = 1.5.dp,
                    color = activeAccent.copy(alpha = 0.55f)
                )
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "DokunOku Lite",
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                StatusPill(
                                    label = when {
                                        !settings.engineEnabled -> "Kapalı"
                                        accessibilityConnected -> "Aktif"
                                        else -> "İzin Bekliyor"
                                    },
                                    accent = activeAccent
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Tek dokunuşlu okuma • Çift tıklama yok",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.engineEnabled,
                            onCheckedChange = onMasterToggle,
                            modifier = Modifier.testTag("master_engine_switch"),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                                checkedTrackColor = MaterialTheme.colorScheme.secondary
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Last spoken preview
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = lastSpokenText.ifBlank { "Hazır — Bir öğeye dokunun." },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onReadScreen,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("read_screen_button")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Oku")
                        }
                        OutlinedButton(
                            onClick = onStopSpeech,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("stop_speech_button"),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = if (isSpeaking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sustur")
                        }
                    }
                }
            }
        }

        // 3-permission HyperOS 4 / POCO F9 Ultra status card
        item {
            SectionCard(
                title = "HyperOS 4 / POCO F9 Ultra İzinleri",
                subtitle = "Üç izin yeşil olduğunda tüm uygulamalar üzerinde sorunsuz çalışır.",
                icon = Icons.Rounded.Lock,
                accent = MaterialTheme.colorScheme.primary
            ) {
                PermissionRow(
                    title = "Erişilebilirlik Servisi",
                    subtitle = if (permissions.accessibilityEnabled) "Açık — tek dokunuşlu okuma hazır" else "Ayarlar > Erişilebilirlik > DokunOku",
                    granted = permissions.accessibilityEnabled,
                    testTag = "perm_accessibility_row",
                    onClick = { HyperOsOptimizer.openAccessibilitySettings(context) }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                PermissionRow(
                    title = "Diğer Uygulamaların Üzerinde Göster",
                    subtitle = if (permissions.overlayGranted) "Açık — yüzen düğme kullanılabilir" else "Yüzen Seç ve Dinle düğmesi için gerekli",
                    granted = permissions.overlayGranted,
                    testTag = "perm_overlay_row",
                    onClick = { HyperOsOptimizer.openOverlayPermissionSettings(context) }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                PermissionRow(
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

        // Core Lite switches
        item {
            SectionCard(
                title = "Çekirdek Okuma & Gürültü Filtresi",
                subtitle = "Klavye, araç çubuğu ve gereksiz kaydırma anonsları bastırılır.",
                icon = Icons.Rounded.Settings,
                accent = MaterialTheme.colorScheme.secondary
            ) {
                ToggleSettingRow(
                    title = "Canlı Alt Yazı Çubuğu",
                    description = "Okunan metin ekranın altında dokunmayı engellemeden görünür (varsayılan Açık).",
                    checked = settings.liveCaptionEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(liveCaptionEnabled = checked) } },
                    testTag = "switch_live_caption"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Yeşil Odak Kutusu",
                    description = "Yalnızca gerçek dokunuşta taze koordinatlarla çerçeve çizer.",
                    checked = settings.greenFocusBoxEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(greenFocusBoxEnabled = checked) } },
                    testTag = "switch_green_focus_box"
                )
                if (settings.greenFocusBoxEnabled) {
                    Spacer(modifier = Modifier.height(6.dp))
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
                    Spacer(modifier = Modifier.height(8.dp))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Kısa \"Tık\" Sesi",
                    description = "Dokunuşta kısa sesli onay verir.",
                    checked = settings.clickSoundEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(clickSoundEnabled = checked) } },
                    testTag = "switch_click_sound"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Kaydırma Konumunu Oku",
                    description = "Liste kaydırırken \"14 ila 28 arası\" duyurusu (varsayılan Kapalı).",
                    checked = settings.announceScrollPosition,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(announceScrollPosition = checked) } },
                    testTag = "switch_scroll_announce"
                )
            }
        }

        // Floating button / Select to Speak + Finger Scan card
        item {
            SectionCard(
                title = "Yüzen Düğme (Tara & Seç ve Dinle)",
                subtitle = if (overlayRunning) "Tüm uygulamaların üzerinde aktif." else "Kapalı — açtığınızda küçük mavi düğme görünür.",
                icon = Icons.Rounded.Star,
                accent = MaterialTheme.colorScheme.primary
            ) {
                ToggleSettingRow(
                    title = "Yüzen Düğmeyi Göster",
                    description = "Sürüklenebilir düğme (Tara / Oynat / Menü / Kapat).",
                    checked = settings.floatingBubbleEnabled && overlayRunning,
                    onCheckedChange = onOverlayToggle,
                    testTag = "switch_floating_overlay"
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onStartFingerScan,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("start_finger_scan_button")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Parmakla Tara")
                    }
                    FilledTonalButton(
                        onClick = onStartSelectToSpeak,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("start_select_to_speak_button")
                    ) {
                        Text("Seç ve Dinle")
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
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
