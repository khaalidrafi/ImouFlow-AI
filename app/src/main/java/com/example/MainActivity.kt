package com.example

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.guard.configureAppCheck
import com.example.ui.MainViewModel
import com.example.ui.components.StatusPillBadge
import com.example.ui.screens.AiGuardScreen
import com.example.ui.screens.LiveAndAutoScreen
import com.example.ui.screens.SdCardScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.ImouClipSyncTheme
import kotlinx.serialization.Serializable

@Serializable
sealed interface AppRoute {
    @Serializable data object LiveAndAuto : AppRoute
    @Serializable data object SdCard : AppRoute
    @Serializable data object AiGuard : AppRoute
    @Serializable data object Settings : AppRoute
}

private data class NavTabItem(
    val route: AppRoute,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
)

private val navTabs = listOf(
    NavTabItem(
        route = AppRoute.LiveAndAuto,
        label = "Live & Auto",
        selectedIcon = Icons.Filled.LiveTv,
        unselectedIcon = Icons.Outlined.LiveTv,
        tag = "tab_live_auto"
    ),
    NavTabItem(
        route = AppRoute.SdCard,
        label = "SD Card",
        selectedIcon = Icons.Filled.SdStorage,
        unselectedIcon = Icons.Outlined.SdStorage,
        tag = "tab_sd_card"
    ),
    NavTabItem(
        route = AppRoute.AiGuard,
        label = "AI Guard",
        selectedIcon = Icons.Filled.Security,
        unselectedIcon = Icons.Outlined.Security,
        tag = "tab_ai_guard"
    ),
    NavTabItem(
        route = AppRoute.Settings,
        label = "Settings",
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        tag = "tab_settings"
    )
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check synchronously with launch Intent before UI/ViewModels
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            ImouClipSyncTheme {
                ImouClipSyncRoot()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImouClipSyncRoot(viewModel: MainViewModel = viewModel()) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    val cameraSettings by viewModel.cameraSettings.collectAsStateWithLifecycle()
    val guardConfig by viewModel.guardConfig.collectAsStateWithLifecycle()
    val photosSyncConfig by viewModel.photosSyncConfig.collectAsStateWithLifecycle()
    val photosAuthorized by viewModel.photosAuthorized.collectAsStateWithLifecycle()
    val quotaState by viewModel.quotaAndAiState.collectAsStateWithLifecycle()
    val guardStatus by viewModel.guardRuntimeStatus.collectAsStateWithLifecycle()
    val clipHistory by viewModel.clipHistory.collectAsStateWithLifecycle()
    val captureFeedback by viewModel.captureFeedback.collectAsStateWithLifecycle()
    val sdQueryState by viewModel.sdQueryState.collectAsStateWithLifecycle()
    val sdDownloadUiState by viewModel.sdDownloadUiState.collectAsStateWithLifecycle()
    val sdAutoPullConfig by viewModel.sdAutoPullConfig.collectAsStateWithLifecycle()
    val sdAutoPullFeedback by viewModel.sdAutoPullFeedback.collectAsStateWithLifecycle()
    val settingsTestFeedback by viewModel.settingsTestFeedback.collectAsStateWithLifecycle()
    val rtspTestFeedback by viewModel.rtspTestFeedback.collectAsStateWithLifecycle()
    val photosFeedback by viewModel.photosFeedback.collectAsStateWithLifecycle()
    val livePreviewState by viewModel.livePreviewState.collectAsStateWithLifecycle()

    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = LocalContext.current as? Activity
    DisposableEffect(lifecycleOwner, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) {
                viewModel.pauseSdDownloadForBackground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val pendingPhotosConsentSender by viewModel.pendingPhotosConsentSender.collectAsStateWithLifecycle()
    val pendingLocalDeleteSender by viewModel.pendingLocalDeleteSender.collectAsStateWithLifecycle()

    val photosConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onPhotosConsentResult(
            resultCode = result.resultCode,
            data = result.data
        )
    }

    val localDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onLocalDeleteConfirmed(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(pendingPhotosConsentSender) {
        val sender = pendingPhotosConsentSender ?: return@LaunchedEffect
        viewModel.consumePhotosConsentSender()
        photosConsentLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    LaunchedEffect(pendingLocalDeleteSender) {
        val sender = pendingLocalDeleteSender ?: return@LaunchedEffect
        localDeleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    fun navigateToTab(route: AppRoute) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = R.drawable.img_launcher_fg),
                                contentDescription = "Imou AI Police logo",
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Imou AI Police",
                                style = MaterialTheme.typography.titleLarge
                            )
                        }
                    },
                    actions = {
                        if (guardConfig.armed) {
                            StatusPillBadge(
                                text = "GUARD ARMED",
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                dotColor = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.padding(end = 12.dp)
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        windowInsets = WindowInsets.navigationBars,
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        navTabs.forEach { tab ->
                            val selected = currentDestination?.hasRoute(tab.route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        navTabs.forEach { tab ->
                            val selected = currentDestination?.hasRoute(tab.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }

                Box(
                    contentAlignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize()
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = AppRoute.LiveAndAuto,
                        modifier = Modifier
                            .widthIn(max = 760.dp)
                            .fillMaxSize()
                    ) {
                        composable<AppRoute.LiveAndAuto> {
                            LiveAndAutoScreen(
                                cameraSettings = cameraSettings,
                                quotaState = quotaState,
                                captureFeedback = captureFeedback,
                                photosFeedback = photosFeedback,
                                livePreviewState = livePreviewState,
                                clipHistory = clipHistory,
                                onCaptureNow = viewModel::triggerCaptureNow,
                                onDurationChanged = viewModel::updateClipDuration,
                                onRoutingChanged = viewModel::updateRoutingMode,
                                onScheduleChanged = viewModel::updateSchedule,
                                onStartPreview = viewModel::startLivePreview,
                                onStopPreview = viewModel::stopLivePreview,
                                onUploadClipPhotos = { id, deleteLocal ->
                                    viewModel.uploadClipToPhotos(id, deleteLocal)
                                },
                                onDeleteLocalClip = viewModel::deleteLocalClipFile,
                                onDeleteClip = viewModel::deleteClipRecord
                            )
                        }
                        composable<AppRoute.SdCard> {
                            SdCardScreen(
                                sdQueryState = sdQueryState,
                                sdDownloadUiState = sdDownloadUiState,
                                sdAutoPullConfig = sdAutoPullConfig,
                                sdAutoPullFeedback = sdAutoPullFeedback,
                                onDownloadSegment = { date, sh, sm, eh, em ->
                                    viewModel.downloadSdSegment(date, sh, sm, eh, em)
                                },
                                onPauseDownload = { viewModel.pauseSdDownload() },
                                onResumeDownload = viewModel::resumeSdDownload,
                                onDiscardDownload = viewModel::discardSdDownload,
                                onDismissCompletedDownload = viewModel::dismissCompletedSdDownload,
                                onQueryCloudRecords = viewModel::queryCloudSdRecords,
                                onUpdateSdAutoPullConfig = viewModel::updateSdAutoPullConfig,
                                onRunSdAutoPullNow = viewModel::triggerSdAutoPullNow
                            )
                        }
                        composable<AppRoute.AiGuard> {
                            AiGuardScreen(
                                guardConfig = guardConfig,
                                guardStatus = guardStatus,
                                quotaState = quotaState,
                                onArmGuard = viewModel::armGuard,
                                onStopNow = viewModel::stopGuardNow,
                                onSilenceAlarm = viewModel::silenceAlarm,
                                onUpdateGuardConfig = viewModel::updateGuardConfig
                            )
                        }
                        composable<AppRoute.Settings> {
                            SettingsScreen(
                                cameraSettings = cameraSettings,
                                photosSyncConfig = photosSyncConfig,
                                photosAuthorized = photosAuthorized,
                                quotaState = quotaState,
                                feedbackState = settingsTestFeedback,
                                rtspTestFeedback = rtspTestFeedback,
                                photosFeedback = photosFeedback,
                                onSaveSettings = viewModel::saveCameraSettings,
                                onTestRtsp = viewModel::testRtspConnection,
                                onTestCloudAuth = viewModel::testCloudApiAuth,
                                onResetQuota = viewModel::resetMonthlyQuota,
                                onResetTier1Cooldown = viewModel::resetTier1Cooldown,
                                onAuthorizePhotos = viewModel::authorizeGooglePhotos,
                                onUpdatePhotosConfig = viewModel::updatePhotosSyncConfig
                            )
                        }
                    }
                }
            }
        }
    }
}
