package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.ReaderSettings
import com.example.hardware.SystemPermissionSnapshot
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusPill
import com.example.ui.components.ToggleSettingRow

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
    onOpenDeviceTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val allPermissionsOk = permissions.accessibilityEnabled &&
        permissions.overlayGranted &&
        permissions.batteryUnrestricted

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
        // 1. Primary 3-control card: DokunOku Lite + Yüzen Düğme + Tara / Seç ve Dinle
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
                                text = "Tek dokunuşlu okuma • Çift tıklama kapalı",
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

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                    )

                    ToggleSettingRow(
                        title = "Yüzen Düğme",
                        description = if (overlayRunning) "Aktif • Mavi: normal, Yeşil: Tara açık" else "Kapalı • Açıldığında tüm uygulamaların üstünde görünür",
                        checked = settings.floatingBubbleEnabled && overlayRunning,
                        onCheckedChange = onOverlayToggle,
                        testTag = "switch_floating_overlay"
                    )

                    Spacer(modifier = Modifier.height(12.dp))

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

        // Compact alert only when permissions are missing -> jumps to Cihaz tab
        if (!allPermissionsOk) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenDeviceTab)
                        .testTag("home_missing_permissions_banner"),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = "Eksik izin",
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "HyperOS 4 izinleri eksik",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Cihaz sekmesinden izinleri tamamlayın.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Cihaz sekmesine git",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 2. Last spoken preview + quick Read/Stop
        item {
            SectionCard(
                title = "Son Okunan",
                icon = Icons.Rounded.Info,
                accent = MaterialTheme.colorScheme.primary
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = lastSpokenText.ifBlank { "Hazır — Bir öğeye dokunun veya Tara'yı başlatın." },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onReadScreen,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("read_screen_button")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Ekranı Oku")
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

        // 3. Minimal core toggles
        item {
            SectionCard(
                title = "Hızlı Görünüm & Ses",
                icon = Icons.Rounded.Settings,
                accent = MaterialTheme.colorScheme.secondary
            ) {
                ToggleSettingRow(
                    title = "Canlı Alt Yazı Çubuğu",
                    description = "Okunan metin ekranın altında dokunmayı engellemeden görünür.",
                    checked = settings.liveCaptionEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(liveCaptionEnabled = checked) } },
                    testTag = "switch_live_caption"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Yeşil Odak Kutusu",
                    description = "Taranan veya dokunulan öğeyi yeşil çerçeveyle gösterir.",
                    checked = settings.greenFocusBoxEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(greenFocusBoxEnabled = checked) } },
                    testTag = "switch_green_focus_box"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                ToggleSettingRow(
                    title = "Kısa \"Tık\" Sesi",
                    description = "Dokunuş ve taramada kısa sesli onay verir.",
                    checked = settings.clickSoundEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(clickSoundEnabled = checked) } },
                    testTag = "switch_click_sound"
                )
            }
        }
    }
}
