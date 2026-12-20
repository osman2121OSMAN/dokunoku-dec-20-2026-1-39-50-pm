package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.CompositionLocalProvider
import com.master.sandbox.SandboxApplication
import com.master.sandbox.ui.SandboxAppRoot
import com.master.sandbox.ui.SandboxAppsViewModel
import com.master.sandbox.ui.SandboxViewModel
import com.master.sandbox.ui.screens.sandbox.LocalSandboxCachePool

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as SandboxApplication).container

        setContent {
            val viewModel: SandboxViewModel = viewModel(
                factory = SandboxViewModel.Factory(
                    repository = container.repository,
                    preferencesRepository = container.preferencesRepository
                )
            )
            val appsViewModel: SandboxAppsViewModel = viewModel(
                factory = SandboxAppsViewModel.Factory(
                    appScanner = container.appScanner,
                    apkImporter = container.apkImporter,
                    slotManager = container.slotManager,
                    appRepository = container.appRepository,
                    netStatsTracker = container.netStatsTracker,
                    cachePool = container.cachePool
                )
            )
            CompositionLocalProvider(LocalSandboxCachePool provides container.cachePool) {
                SandboxAppRoot(
                    viewModel = viewModel,
                    appsViewModel = appsViewModel,
                    container = container
                )
            }
        }
    }
}
