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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.audio.TtsEngineInfo
import com.example.core.ReaderSettings
import com.example.hardware.HyperOsOptimizer
import com.example.ui.components.SectionCard
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TtsSettingsTab(
    settings: ReaderSettings,
    engines: List<TtsEngineInfo>,
    activeEngineLabel: String,
    ttsStatusMessage: String,
    onSelectEngine: (String) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onPreview: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val languages = listOf(
        "tr-TR" to "Türkçe",
        "en-US" to "English",
        "de-DE" to "Deutsch"
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SectionCard(
                title = "Metin Okuma Motoru",
                subtitle = "$activeEngineLabel • $ttsStatusMessage",
                icon = Icons.Rounded.Settings,
                accent = MaterialTheme.colorScheme.primary
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = settings.selectedTtsEngine.isBlank(),
                        onClick = { onSelectEngine("") },
                        label = { Text("Sistem Varsayılanı") },
                        modifier = Modifier.testTag("tts_engine_default_chip")
                    )
                    engines.forEach { eng ->
                        FilterChip(
                            selected = settings.selectedTtsEngine == eng.packageName,
                            onClick = { onSelectEngine(eng.packageName) },
                            label = { Text(eng.label) },
                            modifier = Modifier.testTag("tts_engine_${eng.packageName}")
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { HyperOsOptimizer.openTtsSettings(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_system_tts_button")
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Sistem TTS Ayarları")
                }
            }
        }

        item {
            SectionCard(
                title = "Dil",
                subtitle = "Türkçe varsayılan olarak seçilidir.",
                accent = MaterialTheme.colorScheme.secondary
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    languages.forEach { (tag, label) ->
                        FilterChip(
                            selected = settings.languageTag.equals(tag, ignoreCase = true),
                            onClick = { onSelectLanguage(tag) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("tts_lang_$tag")
                        )
                    }
                }
            }
        }

        item {
            SectionCard(
                title = "Konuşma Hızı ve Perde",
                subtitle = "Ayarlar anında kaydedilir ve tüm okumalarda kullanılır.",
                accent = MaterialTheme.colorScheme.primary
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Konuşma hızı", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = String.format(Locale.US, "%.2fx", settings.speechRate),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.speechRate,
                        onValueChange = { v -> onUpdateSettings { it.copy(speechRate = v) } },
                        valueRange = 0.5f..2.2f,
                        modifier = Modifier.testTag("slider_speech_rate")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Ses perdesi", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = String.format(Locale.US, "%.2fx", settings.speechPitch),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.speechPitch,
                        onValueChange = { v -> onUpdateSettings { it.copy(speechPitch = v) } },
                        valueRange = 0.6f..1.8f,
                        modifier = Modifier.testTag("slider_speech_pitch")
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onPreview,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("tts_play_button")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Çal")
                        }
                        OutlinedButton(
                            onClick = onReset,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("tts_reset_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sıfırla")
                        }
                    }
                }
            }
        }
    }
}
