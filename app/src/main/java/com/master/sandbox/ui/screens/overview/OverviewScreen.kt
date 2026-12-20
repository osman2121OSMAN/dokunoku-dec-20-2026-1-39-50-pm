package com.master.sandbox.ui.screens.overview

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.master.sandbox.domain.model.NativeSelfCheckItem
import com.master.sandbox.domain.model.RuntimeSnapshot
import com.master.sandbox.ui.SandboxUiState
import com.master.sandbox.ui.components.MetricTile
import com.master.sandbox.ui.components.SectionHeader
import com.master.sandbox.ui.components.StatusPill

@Composable
fun OverviewScreen(
    uiState: SandboxUiState,
    onRefreshRuntime: () -> Unit,
    onRunSelfChecks: () -> Unit,
    onOpenNativeLab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val runtime = uiState.runtime

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                RuntimeHeroCard(
                    runtime = runtime,
                    isRefreshing = uiState.isRefreshingRuntime,
                    onRefresh = onRefreshRuntime
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onRunSelfChecks,
                        enabled = !uiState.isRunningSelfCheck,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("run_self_check_button")
                    ) {
                        if (uiState.isRunningSelfCheck) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.action_run_self_check))
                    }

                    FilledTonalButton(
                        onClick = onOpenNativeLab,
                        modifier = Modifier
                            .height(50.dp)
                            .testTag("open_native_lab_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(text = stringResource(R.string.nav_native_lab))
                    }
                }
            }

            item {
                SectionHeader(
                    title = "Runtime Telemetry",
                    subtitle = "Live ARM64 / NDK / Room snapshot"
                )
            }

            item {
                TelemetryGrid(
                    runtime = runtime,
                    logCount = uiState.totalLogCount,
                    benchmarkCount = uiState.totalBenchmarkCount
                )
            }

            item {
                SectionHeader(
                    title = "Native Self-Check Matrix",
                    subtitle = if (uiState.selfChecks.isEmpty()) {
                        "Run checks to verify ABI, 16 KB page alignment, atomics & threads"
                    } else {
                        "${uiState.selfChecks.count { it.passed }} / ${uiState.selfChecks.size} checks passed"
                    }
                )
            }

            if (uiState.selfChecks.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                shape = MaterialTheme.shapes.medium
                            ),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                            Column {
                                Text(
                                    text = "Ready to verify native engine",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Tap Run Self-Check to validate C++20 JNI runtime invariants and log results to Room.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            } else {
                items(uiState.selfChecks, key = { it.id }) { check ->
                    AnimatedVisibility(visible = true) {
                        SelfCheckRow(check = check)
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun RuntimeHeroCard(
    runtime: RuntimeSnapshot?,
    isRefreshing: Boolean,
    onRefresh: () -> Unit
) {
    val isNativeActive = runtime?.nativeLoaded == true
    val gradient = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
            MaterialTheme.colorScheme.surfaceContainerLow
        )
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                shape = MaterialTheme.shapes.large
            ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(gradient)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_sandbox_launcher_1797782803403),
                        contentDescription = stringResource(R.string.desc_app_logo),
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = BuildConfig.APPLICATION_ID,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_runtime_button")
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.desc_refresh_telemetry),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusPill(
                    label = if (isNativeActive) "JNI ACTIVE" else "JNI OFFLINE",
                    active = isNativeActive
                )
                StatusPill(
                    label = if (runtime?.page16KbAligned == true) "16KB READY" else "PAGE CHECK",
                    active = runtime?.page16KbAligned == true,
                    activeColor = MaterialTheme.colorScheme.primary
                )
                StatusPill(
                    label = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    active = true,
                    activeColor = MaterialTheme.colorScheme.tertiary
                )
            }

            Text(
                text = if (isNativeActive) {
                    "${runtime?.architecture} · ${runtime?.cppStandard} · ${runtime?.compiler} · Kernel ${runtime?.kernelRelease}"
                } else {
                    runtime?.errorMessage
                        ?: "Native library libmaster_sandbox_native.so is loaded on ARM64 Android devices."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TelemetryGrid(
    runtime: RuntimeSnapshot?,
    logCount: Int,
    benchmarkCount: Int
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricTile(
                label = "Target ABI",
                value = runtime?.abi ?: "arm64-v8a",
                icon = Icons.Rounded.Memory,
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = "Android API",
                value = "API ${runtime?.androidApiLevel ?: android.os.Build.VERSION.SDK_INT}",
                icon = Icons.Rounded.DeveloperBoard,
                accentColor = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricTile(
                label = "CPU / NEON",
                value = "${runtime?.cpuCores ?: Runtime.getRuntime().availableProcessors()} Cores · ${if (runtime?.neonSupported == true) "ASIMD" else "STD"}",
                icon = Icons.Rounded.Speed,
                accentColor = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = "Page Size",
                value = if ((runtime?.pageSizeBytes ?: 0L) > 0L) "${runtime?.pageSizeBytes} B" else "16 KB ELF",
                icon = Icons.Rounded.Shield,
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricTile(
                label = "RSS Memory",
                value = if ((runtime?.rssMemoryKb ?: -1L) > 0L) {
                    "${String.format("%.1f", (runtime?.rssMemoryKb ?: 0L) / 1024.0)} MB"
                } else {
                    "Pending JNI"
                },
                icon = Icons.Rounded.Memory,
                accentColor = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = "Room Records",
                value = "$logCount Logs · $benchmarkCount Bench",
                icon = Icons.Rounded.Storage,
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SelfCheckRow(check: NativeSelfCheckItem) {
    val accent = if (check.passed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = accent.copy(alpha = 0.25f),
                shape = MaterialTheme.shapes.medium
            ),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (check.passed) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = if (check.passed) "Passed" else "Failed",
                tint = accent,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = check.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = check.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = if (check.passed) "PASS" else "FAIL",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = accent
            )
        }
    }
}
