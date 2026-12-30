// Compose 1.7.6 未提供 LocalResources；本文件命中点均为 Toast / 回调等一次性提示。
@file:Suppress("LocalContextGetResourceValueCall")

package org.localsend.miuix.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.menu.ProvideCouiMenuBackdrop
import com.itos.coui.navigation.CouiNavigationItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.localsend.miuix.R
import org.localsend.miuix.manager.LocalSendManager
import org.localsend.miuix.manager.UpdateCheckResult
import org.localsend.miuix.manager.UpdateManager
import org.localsend.miuix.model.BottomBarStyle
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.MainTabs
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.model.UiSkin
import org.localsend.miuix.ui.component.AddContentBottomSheet
import org.localsend.miuix.ui.component.AppIcons
import org.localsend.miuix.ui.component.AppPickerBottomSheet
import org.localsend.miuix.ui.component.IncomingTransferDialog
import org.localsend.miuix.ui.component.IosLiquidGlassNavigationBar
import org.localsend.miuix.ui.component.MiuixDockedNavigationBar
import org.localsend.miuix.ui.component.PortDialog
import org.localsend.miuix.ui.component.RenameDeviceDialog
import org.localsend.miuix.ui.component.SendTextDialog
import org.localsend.miuix.ui.component.UpdateDialogHost
import org.localsend.miuix.ui.coui.component.CouiDockedNavigationBar
import org.localsend.miuix.ui.coui.component.CouiSkinNavigationBar
import org.localsend.miuix.ui.coui.dialog.CouiAddContentDialog
import org.localsend.miuix.ui.coui.dialog.CouiAppPickerDialog
import org.localsend.miuix.ui.coui.dialog.CouiIncomingTransferDialog
import org.localsend.miuix.ui.coui.dialog.CouiInputDialog
import org.localsend.miuix.ui.coui.dialog.CouiManualIpDialog
import org.localsend.miuix.ui.coui.dialog.CouiPortDialog
import org.localsend.miuix.ui.coui.dialog.CouiSendTextDialog
import org.localsend.miuix.ui.coui.dialog.CouiTargetDevicePinDialog
import org.localsend.miuix.ui.coui.dialog.CouiUpdateDialogHost
import org.localsend.miuix.ui.coui.dialog.CouiWebShareDialog
import org.localsend.miuix.ui.coui.dialog.LocalCouiWindowBackdropAvailable
import org.localsend.miuix.ui.coui.page.CouiHistoryScreen
import org.localsend.miuix.ui.coui.page.CouiHomeScreen
import org.localsend.miuix.ui.coui.page.CouiSettingsScreen
import org.localsend.miuix.ui.coui.page.CouiUpdateScreen
import org.localsend.miuix.ui.coui.theme.CouiSkinTheme
import org.localsend.miuix.ui.navigation.AppRoute
import org.localsend.miuix.ui.navigation.LocalTabGesturePosition
import org.localsend.miuix.ui.screen.HistoryScreen
import org.localsend.miuix.ui.screen.HomeActions
import org.localsend.miuix.ui.screen.HomeScreen
import org.localsend.miuix.ui.screen.SettingsScreen
import org.localsend.miuix.ui.screen.UpdateScreen
import org.localsend.miuix.updates.UpdatePrompt
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

@Composable
fun App(manager: LocalSendManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by manager.settings.collectAsStateWithLifecycle()
    val pendingIncomingSession by manager.pendingIncomingSession.collectAsStateWithLifecycle()
    val activeSessions by manager.activeSessions.collectAsStateWithLifecycle()
    val sessionMessage by manager.sessionMessage.collectAsStateWithLifecycle()
    val requestedTabIndex by manager.requestedTabIndex.collectAsStateWithLifecycle()
    val recentManualIps by manager.recentManualIps.collectAsStateWithLifecycle()
    val pendingTargetPinPrompt by manager.pendingTargetPinPrompt.collectAsStateWithLifecycle()

    val incomingTaskCount =
        remember(pendingIncomingSession, activeSessions) {
            val activeIncoming =
                activeSessions.filter {
                    it.isIncoming &&
                        (it.status == TransferStatus.WaitingApproval || it.status == TransferStatus.InProgress)
                }
            val pendingId = pendingIncomingSession?.sessionId
            val hasPending = pendingIncomingSession != null && activeIncoming.none { it.sessionId == pendingId }
            activeIncoming.size + (if (hasPending) 1 else 0)
        }

    // 传输提示（如"对方拒绝接收"）以 Toast 呈现，显示后即消费
    LaunchedEffect(sessionMessage) {
        val msg = sessionMessage ?: return@LaunchedEffect
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        manager.consumeSessionMessage()
    }

    // 1. Theme Configuration
    val colorSchemeMode =
        remember(settings.themeModeIndex) {
            when (settings.themeModeIndex) {
                1 -> ColorSchemeMode.Light
                2 -> ColorSchemeMode.Dark
                3 -> ColorSchemeMode.MonetSystem
                4 -> ColorSchemeMode.MonetLight
                5 -> ColorSchemeMode.MonetDark
                else -> ColorSchemeMode.System
            }
        }
    val themeController = remember(colorSchemeMode) { ThemeController(colorSchemeMode) }
    val uiSkin = remember(settings.uiSkinIndex) { UiSkin.fromIndex(settings.uiSkinIndex) }
    val bottomBarStyle = remember(settings.bottomBarStyleIndex) { BottomBarStyle.fromIndex(settings.bottomBarStyleIndex) }
    // 非悬浮不创建背景采样层，避免全屏采样空转。
    val dockedBottomBar = bottomBarStyle == BottomBarStyle.DOCKED

    // 2. Horizontal Pager State（支持进程重建时恢复离开时的页面）
    val pagerState =
        rememberPagerState(
            initialPage = settings.lastSelectedTabIndex.coerceIn(0, 2),
            pageCount = { 3 },
        )
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != settings.lastSelectedTabIndex) {
            manager.updateSettings { it.copy(lastSelectedTabIndex = pagerState.currentPage) }
        }
    }

    // 点击驱动的滚动期间不回传手势位置，底栏滑块保持 spring 动画手感
    var programmaticScroll by remember { mutableStateOf(false) }
    val tabGesturePosition = remember { mutableStateOf<Float?>(null) }

    // 手势翻页全程回传连续位置：底栏滑块逐帧跟手（松手落位后回写 null，滑块切回 spring 值）
    LaunchedEffect(pagerState) {
        snapshotFlow {
            if (pagerState.isScrollInProgress && !programmaticScroll) {
                pagerState.currentPage + pagerState.currentPageOffsetFraction
            } else {
                null
            }
        }.collect { position -> tabGesturePosition.value = position }
    }

    // 底栏与侧栏点击统一走程序化滚动，避免手势位置回传打断滑块 spring 动画
    val selectTab: (Int) -> Unit = { index ->
        scope.launch {
            programmaticScroll = true
            try {
                if (kotlin.math.abs(pagerState.currentPage - index) > 1) {
                    pagerState.scrollToPage(index)
                } else {
                    pagerState.animateScrollToPage(index)
                }
            } finally {
                programmaticScroll = false
            }
        }
    }

    // 3. Navigation Items（首页在第 0 页，传输历史在第 1 页，设置在第 2 页）
    val tabHome = stringResource(R.string.nav_tab_home)
    val tabHistory = stringResource(R.string.nav_tab_history)
    val tabSettings = stringResource(R.string.nav_tab_settings)
    val selectedTab = pagerState.currentPage
    val navigationItems =
        remember(tabHome, tabHistory, tabSettings, selectedTab) {
            listOf(
                NavigationItem(tabHome, if (selectedTab == 0) AppIcons.HomeSelected else AppIcons.Home),
                NavigationItem(tabHistory, if (selectedTab == 1) AppIcons.HistorySelected else AppIcons.History),
                NavigationItem(tabSettings, if (selectedTab == 2) AppIcons.SettingsSelected else AppIcons.Settings),
            )
        }

    // 4. Dialog Visibility States
    var showRenameDialog by remember { mutableStateOf(false) }
    // 被用户关闭弹窗（返回键/点击外部）的接收请求：关闭不等于拒绝，请求仍在等待处理，
    // 因此只记住这个会话不再弹窗，接收页卡片与通知栏仍可完成接收或拒绝
    var dismissedIncomingSessionId by remember { mutableStateOf<String?>(null) }
    var showSendTextDialog by remember { mutableStateOf(false) }
    var showAddContentSheet by remember { mutableStateOf(false) }
    var showPortDialog by remember { mutableStateOf(false) }
    var showAppPickerSheet by remember { mutableStateOf(false) }
    var showWebShareDialog by remember { mutableStateOf(false) }
    var showManualIpDialog by remember { mutableStateOf(false) }

    // 5. Version Update Check State
    val updateManager = remember { UpdateManager(context) }
    var availableUpdate by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!settings.autoCheckUpdate) return@LaunchedEffect
        scope.launch(Dispatchers.IO) {
            val result = updateManager.checkForUpdate()
            result.onSuccess { info ->
                // 同一版本只在本次进程内提示一次；「稍后」不落盘，忽略过的版本不再提示
                val shouldPrompt =
                    UpdatePrompt.shouldNotify(
                        latestVersion = info.latestVersion,
                        ignoredVersion = settings.ignoredVersion,
                        promptedVersion = manager.updates.promptedVersion,
                    )
                if (info.hasUpdate && shouldPrompt) {
                    manager.updates.promptedVersion = info.latestVersion
                    availableUpdate = info
                    showUpdateDialog = true
                }
            }
        }
    }

    // 6. Activity Result Launchers
    val filePickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris: List<Uri>? ->
            if (!uris.isNullOrEmpty()) {
                val items =
                    uris.map { uri ->
                        var name = "file_${System.currentTimeMillis()}"
                        var size = 0L
                        try {
                            try {
                                context.contentResolver.takePersistableUriPermission(
                                    uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                )
                            } catch (ignored: Exception) {
                            }

                            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (cursor.moveToFirst()) {
                                    if (nameIndex != -1 && !cursor.isNull(nameIndex)) {
                                        name = cursor.getString(nameIndex) ?: name
                                    }
                                    if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                                        size = cursor.getLong(sizeIndex)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            name = uri.lastPathSegment ?: name
                        }
                        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
                        FileItem(name = name, size = size, uri = uri, mimeType = mime)
                    }
                manager.addFiles(items)
                Toast.makeText(context, context.getString(R.string.toast_files_added, items.size), Toast.LENGTH_SHORT).show()
            }
        }

    val folderPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { uri: Uri? ->
            if (uri != null) {
                scope.launch {
                    manager.addFolder(uri)
                }
            }
        }

    val mediaPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickMultipleVisualMedia(),
        ) { uris: List<Uri>? ->
            if (!uris.isNullOrEmpty()) {
                val items =
                    uris.map { uri ->
                        var name = "media_${System.currentTimeMillis()}.jpg"
                        var size = 0L
                        try {
                            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (cursor.moveToFirst()) {
                                    if (nameIndex != -1 && !cursor.isNull(nameIndex)) {
                                        name = cursor.getString(nameIndex) ?: name
                                    }
                                    if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                                        size = cursor.getLong(sizeIndex)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            name = uri.lastPathSegment ?: name
                        }
                        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                        FileItem(name = name, size = size, uri = uri, mimeType = mime)
                    }
                manager.addFiles(items)
                Toast.makeText(context, context.getString(R.string.toast_media_added, items.size), Toast.LENGTH_SHORT).show()
            }
        }

    val directoryPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { uri: Uri? ->
            if (uri != null) {
                val defaultFolder = context.getString(R.string.settings_custom_folder)
                val display =
                    try {
                        DocumentFile.fromTreeUri(context, uri)?.name
                            ?: uri.lastPathSegment
                            ?: defaultFolder
                    } catch (e: Exception) {
                        uri.lastPathSegment ?: defaultFolder
                    }
                manager.setDownloadTree(uri, display)
                Toast.makeText(context, context.getString(R.string.toast_save_path_updated, display), Toast.LENGTH_SHORT).show()
            }
        }

    val pickClipboard = {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            if (clipboard.hasPrimaryClip()) {
                val clipText =
                    clipboard.primaryClip
                        ?.getItemAt(0)
                        ?.text
                        ?.toString()
                if (!clipText.isNullOrEmpty()) {
                    val bytes = clipText.toByteArray(Charsets.UTF_8)
                    val item =
                        FileItem(
                            name = "clipboard_${System.currentTimeMillis()}.txt",
                            size = bytes.size.toLong(),
                            textContent = clipText,
                            mimeType = "text/plain",
                        )
                    manager.addFiles(listOf(item))
                    Toast.makeText(context, context.getString(R.string.toast_clipboard_extracted), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, context.getString(R.string.toast_clipboard_empty), Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(context, context.getString(R.string.toast_clipboard_no_content), Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(context, context.getString(R.string.toast_clipboard_error, e.message ?: ""), Toast.LENGTH_SHORT).show()
        }
    }

    val homeActions =
        remember {
            HomeActions(
                onOpenRenameDialog = { showRenameDialog = true },
                onOpenAddSheet = { showAddContentSheet = true },
                onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                onPickFolder = { folderPickerLauncher.launch(null) },
                onPickMedia = {
                    mediaPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                    )
                },
                onPickApps = { showAppPickerSheet = true },
                onSendText = { showSendTextDialog = true },
                onPasteClipboard = pickClipboard,
                onOpenWebShare = { showWebShareDialog = true },
                onManualIp = { showManualIpDialog = true },
            )
        }

    MiuixTheme(controller = themeController) {
        val surfaceColor = MiuixTheme.colorScheme.surface
        val backdrop =
            if (uiSkin != UiSkin.COLOROS &&
                !dockedBottomBar &&
                org.localsend.miuix.ui.effect
                    .isRuntimeShaderSupported()
            ) {
                rememberLayerBackdrop(backgroundColor = surfaceColor)
            } else {
                null
            }

        val navBarBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

        // coUI 菜单与材质弹窗依赖窗口级采样源（menu/CouiMenuBackdrop.kt:16-20）：菜单材质靠它取
        // 模糊与边缘光，缺源时会静默退回不透明填色（menu/Menu.kt:175-196）。HyperOS 分支不进这层包装。
        val appWindowContent: @Composable () -> Unit = {
            // 6. miuix-nav 根导航栈管理
            val backStack = rememberNavBackStack<AppRoute>(AppRoute.Main)

            // 外部意图（分享/查看文件）驱动的页面自动跳转
            LaunchedEffect(requestedTabIndex) {
                val targetTab = requestedTabIndex ?: return@LaunchedEffect
                while (backStack.size > 1) {
                    backStack.removeLastOrNull()
                }
                if (pagerState.currentPage != targetTab) {
                    pagerState.scrollToPage(targetTab)
                }
                manager.consumeRequestedTab()
            }

            // 二级页面返回手势及预测返回由 NavDisplay(onBack) 原生接管驱动
            NavDisplay(
                backStack = backStack,
                onBack = { backStack.removeLastOrNull() },
                transition = NavTransitions.MiuixDefault,
            ) {
                entry<AppRoute.Main> {
                    // 采样层自带不透明底色：页签转场期只录正文会让底栏回填区域露出透明像素
                    val couiPageBackground =
                        if (uiSkin == UiSkin.COLOROS) {
                            com.itos.coui.theme.CouiTheme.colorScheme.background
                        } else {
                            MiuixTheme.colorScheme.background
                        }
                    val couiBackdrop =
                        if (uiSkin == UiSkin.COLOROS && (!dockedBottomBar || Build.VERSION.SDK_INT >= 34)) {
                            key(couiPageBackground) {
                                rememberCouiBackdrop(
                                    diagnosticName = "localsend-main",
                                    drawSource = {
                                        drawRect(couiPageBackground)
                                        drawContent()
                                    },
                                )
                            }
                        } else {
                            null
                        }
                    val couiNavItems =
                        remember(tabHome, tabHistory, tabSettings) {
                            listOf(
                                CouiNavigationItem(title = tabHome, icon = AppIcons.Home, selectedIcon = AppIcons.HomeSelected),
                                CouiNavigationItem(title = tabHistory, icon = AppIcons.History, selectedIcon = AppIcons.HistorySelected),
                                CouiNavigationItem(title = tabSettings, icon = AppIcons.Settings, selectedIcon = AppIcons.SettingsSelected),
                            )
                        }
                    val mainEntry: @Composable () -> Unit = {
                        Scaffold(
                            bottomBar = {
                                CompositionLocalProvider(
                                    LocalTabGesturePosition provides tabGesturePosition,
                                ) {
                                    if (dockedBottomBar) {
                                        // 非悬浮底栏自行承担系统栏 inset 与全宽背景，外层不再追加外边距
                                        if (uiSkin == UiSkin.COLOROS) {
                                            CouiDockedNavigationBar(
                                                items = couiNavItems,
                                                selectedIndex = pagerState.currentPage,
                                                onSelect = selectTab,
                                                backdrop = couiBackdrop,
                                            )
                                        } else {
                                            MiuixDockedNavigationBar(
                                                items = navigationItems,
                                                selectedIndex = pagerState.currentPage,
                                                onItemClick = selectTab,
                                                badge = { index ->
                                                    if (index == MainTabs.HOME && incomingTaskCount > 0) {
                                                        { Badge { Text(incomingTaskCount.toString()) } }
                                                    } else {
                                                        null
                                                    }
                                                },
                                            )
                                        }
                                    } else {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        bottom =
                                                            if (navBarBottomPadding != 0.dp) {
                                                                8.dp + navBarBottomPadding
                                                            } else {
                                                                20.dp
                                                            },
                                                    ),
                                            contentAlignment = Alignment.BottomCenter,
                                        ) {
                                            if (couiBackdrop != null) {
                                                CouiSkinNavigationBar(
                                                    items = couiNavItems,
                                                    selectedIndex = pagerState.currentPage,
                                                    onSelect = selectTab,
                                                    backdrop = couiBackdrop,
                                                )
                                            } else {
                                                IosLiquidGlassNavigationBar(
                                                    items = navigationItems,
                                                    selectedIndex = pagerState.currentPage,
                                                    onItemClick = selectTab,
                                                    backdrop = backdrop,
                                                    badge = { index ->
                                                        if (index == MainTabs.HOME && incomingTaskCount > 0) {
                                                            { Badge { Text(incomingTaskCount.toString()) } }
                                                        } else {
                                                            null
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                        ) { innerPadding ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        // 两套皮肤各用一套采样源：coUI 底栏采本层像素，HyperOS 玻璃底栏采样层互斥挂载，避免双份全屏采样
                                        .then(
                                            when {
                                                couiBackdrop != null -> Modifier.couiBackdrop(couiBackdrop)
                                                backdrop != null -> Modifier.layerBackdrop(backdrop)
                                                else -> Modifier
                                            },
                                        ),
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .weight(1f)
                                            .fillMaxHeight(),
                                ) {
                                    HorizontalPager(
                                        state = pagerState,
                                        beyondViewportPageCount = 2,
                                        modifier = Modifier.fillMaxSize(),
                                    ) { page ->
                                        val pagePadding =
                                            PaddingValues(
                                                top = innerPadding.calculateTopPadding(),
                                                bottom = innerPadding.calculateBottomPadding(),
                                            )
                                        when (page) {
                                            MainTabs.HOME ->
                                                if (uiSkin == UiSkin.COLOROS) {
                                                    CouiHomeScreen(
                                                        manager = manager,
                                                        contentPadding = pagePadding,
                                                        actions = homeActions,
                                                        incomingTaskCount = incomingTaskCount,
                                                        onOpenIncoming = { dismissedIncomingSessionId = null },
                                                    )
                                                } else {
                                                    HomeScreen(
                                                        manager = manager,
                                                        contentPadding = pagePadding,
                                                        actions = homeActions,
                                                    )
                                                }
                                            MainTabs.HISTORY ->
                                                if (uiSkin == UiSkin.COLOROS) {
                                                    CouiHistoryScreen(
                                                        manager = manager,
                                                        contentPadding = pagePadding,
                                                        onOpenHome = { selectTab(MainTabs.HOME) },
                                                        incomingTaskCount = incomingTaskCount,
                                                        onOpenIncoming = {
                                                            dismissedIncomingSessionId = null
                                                            selectTab(MainTabs.HOME)
                                                        },
                                                        isActive = pagerState.settledPage == MainTabs.HISTORY,
                                                    )
                                                } else {
                                                    HistoryScreen(
                                                        manager = manager,
                                                        contentPadding = pagePadding,
                                                        onOpenHome = { selectTab(MainTabs.HOME) },
                                                        isActive = pagerState.settledPage == MainTabs.HISTORY,
                                                    )
                                                }
                                            MainTabs.SETTINGS ->
                                                if (uiSkin == UiSkin.COLOROS) {
                                                    CouiSettingsScreen(
                                                        manager = manager,
                                                        contentPadding = pagePadding,
                                                        onOpenRenameDialog = { showRenameDialog = true },
                                                        onOpenPortDialog = { showPortDialog = true },
                                                        onPickDirectory = { directoryPickerLauncher.launch(null) },
                                                        onNavigateToUpdate = { backStack.add(AppRoute.Update) },
                                                        incomingTaskCount = incomingTaskCount,
                                                        onOpenHome = {
                                                            dismissedIncomingSessionId = null
                                                            selectTab(MainTabs.HOME)
                                                        },
                                                    )
                                                } else {
                                                    SettingsScreen(
                                                        manager = manager,
                                                        contentPadding = pagePadding,
                                                        onOpenRenameDialog = { showRenameDialog = true },
                                                        onOpenPortDialog = { showPortDialog = true },
                                                        onPickDirectory = { directoryPickerLauncher.launch(null) },
                                                        onNavigateToUpdate = { backStack.add(AppRoute.Update) },
                                                    )
                                                }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    mainEntry()
                }

                // 独立软件更新页（通过 miuix-nav 连续深度推进展示，支持左滑边缘返回手势）
                entry<AppRoute.Update>(
                    swipeDismiss = NavSwipeDirection.LeftToRight,
                ) {
                    if (uiSkin == UiSkin.COLOROS) {
                        CouiUpdateScreen(
                            manager = manager,
                            onBack = { backStack.removeLastOrNull() },
                        )
                    } else {
                        UpdateScreen(
                            manager = manager,
                            onBack = { backStack.removeLastOrNull() },
                        )
                    }
                }
            }

            // Global Overlay Dialogs & BottomSheets
            if (uiSkin == UiSkin.COLOROS) {
                // coUI Dialog 的 content 槽能承载多选列表与文本预览，标题与来源设备仍走 title/message 两槽，
                // 确认/拒绝动作与原实现逐项对应，故 ColorOS 走 coUI 版；CouiSkinTheme 已在窗口根覆盖全路由与弹窗。
                CouiIncomingTransferDialog(
                    session = pendingIncomingSession?.takeIf { it.sessionId != dismissedIncomingSessionId },
                    onAccept = { selectedIds ->
                        pendingIncomingSession?.let { session ->
                            // 弹窗以 null 表示“不限定文件”（打开链接后全部接收），此处换成语义明确的全部接收入口
                            if (selectedIds == null) {
                                manager.acceptAllIncomingTransfer(session.sessionId)
                            } else {
                                manager.acceptIncomingTransfer(session.sessionId, selectedIds)
                            }
                        }
                    },
                    onAcceptAndCopy = {
                        pendingIncomingSession?.let { session ->
                            val text = session.singleTextMessageContent ?: session.files.firstOrNull()?.textContent
                            if (!text.isNullOrEmpty()) {
                                manager.copyTextToClipboard(text)
                                Toast.makeText(context, context.getString(R.string.toast_copied_to_clipboard), Toast.LENGTH_SHORT).show()
                            }
                            manager.acceptAllIncomingTransfer(session.sessionId)
                        }
                    },
                    onDecline = {
                        pendingIncomingSession?.let { manager.declineIncomingTransfer(it.sessionId) }
                    },
                    onDismiss = {
                        dismissedIncomingSessionId = pendingIncomingSession?.sessionId
                    },
                )
            } else {
                // HyperOS 皮肤保持原有 Miuix 实现，零行为变化。
                IncomingTransferDialog(
                    session = pendingIncomingSession?.takeIf { it.sessionId != dismissedIncomingSessionId },
                    onAccept = { selectedIds ->
                        pendingIncomingSession?.let { session ->
                            // 弹窗以 null 表示“不限定文件”（打开链接后全部接收），此处换成语义明确的全部接收入口
                            if (selectedIds == null) {
                                manager.acceptAllIncomingTransfer(session.sessionId)
                            } else {
                                manager.acceptIncomingTransfer(session.sessionId, selectedIds)
                            }
                        }
                    },
                    onAcceptAndCopy = {
                        pendingIncomingSession?.let { session ->
                            val text = session.singleTextMessageContent ?: session.files.firstOrNull()?.textContent
                            if (!text.isNullOrEmpty()) {
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("LocalSend Text", text))
                                Toast.makeText(context, context.getString(R.string.toast_copied_to_clipboard), Toast.LENGTH_SHORT).show()
                            }
                            manager.acceptAllIncomingTransfer(session.sessionId)
                        }
                    },
                    onDecline = {
                        pendingIncomingSession?.let { manager.declineIncomingTransfer(it.sessionId) }
                    },
                    onDismiss = {
                        dismissedIncomingSessionId = pendingIncomingSession?.sessionId
                    },
                )
            }

            if (uiSkin == UiSkin.COLOROS) {
                // 单行文本 + 非空校验都能用库 InputDialog 真实表达（confirmEnabled 映射禁用的确认按钮），故走 coUI 版；
                // 库必填的 clearContentDescription 复用已有串 btn_clear（“清空”/Clear），不新增资源。
                // CouiSkinTheme 已在窗口根覆盖全路由与弹窗，无需在此重复包裹。
                val renameValue = remember(showRenameDialog, settings.alias) { TextFieldState(settings.alias, TextRange.Zero) }
                CouiInputDialog(
                    show = showRenameDialog,
                    title = stringResource(R.string.dialog_rename_title),
                    state = renameValue,
                    onConfirm = {
                        val newAlias = renameValue.text.toString().trim()
                        manager.updateSettings { it.copy(alias = newAlias) }
                        Toast.makeText(context, context.getString(R.string.toast_device_renamed, newAlias), Toast.LENGTH_SHORT).show()
                        showRenameDialog = false
                    },
                    onDismissRequest = { showRenameDialog = false },
                    confirmText = stringResource(R.string.btn_confirm),
                    clearContentDescription = stringResource(R.string.btn_clear),
                    message = stringResource(R.string.dialog_rename_label),
                    confirmEnabled = renameValue.text.isNotBlank(),
                )
            } else {
                RenameDeviceDialog(
                    show = showRenameDialog,
                    initialName = settings.alias,
                    onDismissRequest = { showRenameDialog = false },
                    onConfirm = { newAlias ->
                        manager.updateSettings { it.copy(alias = newAlias) }
                        Toast.makeText(context, context.getString(R.string.toast_device_renamed, newAlias), Toast.LENGTH_SHORT).show()
                    },
                )
            }

            val onConfirmPort: (Int) -> Unit = { newPort ->
                // 重启是异步的且端口可能顺延，更新结果由 manager 依据真实监听端口统一提示，避免这里先报出未生效的请求端口
                manager.applyPortChange(newPort)
            }
            val onConfirmSendText: (String) -> Unit = { text ->
                val bytes = text.toByteArray(Charsets.UTF_8)
                val item =
                    FileItem(
                        name = "text_${System.currentTimeMillis()}.txt",
                        size = bytes.size.toLong(),
                        textContent = text,
                        mimeType = "text/plain",
                    )
                manager.addFiles(listOf(item))
                Toast.makeText(context, context.getString(R.string.toast_text_added), Toast.LENGTH_SHORT).show()
            }
            val onPickFilesAction: () -> Unit = { filePickerLauncher.launch(arrayOf("*/*")) }
            val onPickFolderAction: () -> Unit = { folderPickerLauncher.launch(null) }
            val onPickMediaAction: () -> Unit = {
                mediaPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                )
            }
            val onSendManualIp: (String, Int) -> Unit = { ip, port ->
                manager.sendToIp(ip, port)
                Toast.makeText(context, context.getString(R.string.toast_connecting_ip, ip, port), Toast.LENGTH_SHORT).show()
            }

            if (uiSkin == UiSkin.COLOROS) {
                CouiPortDialog(
                    show = showPortDialog,
                    initialPort = settings.port,
                    onDismissRequest = { showPortDialog = false },
                    onConfirm = onConfirmPort,
                )

                CouiSendTextDialog(
                    show = showSendTextDialog,
                    onDismissRequest = { showSendTextDialog = false },
                    onConfirm = onConfirmSendText,
                )

                CouiAddContentDialog(
                    show = showAddContentSheet,
                    onDismissRequest = { showAddContentSheet = false },
                    onPickFiles = onPickFilesAction,
                    onPickFolder = onPickFolderAction,
                    onPickMedia = onPickMediaAction,
                    onPickApps = { showAppPickerSheet = true },
                    onSendText = { showSendTextDialog = true },
                    onPasteClipboard = pickClipboard,
                )

                CouiAppPickerDialog(
                    show = showAppPickerSheet,
                    onDismissRequest = { showAppPickerSheet = false },
                    manager = manager,
                )

                CouiWebShareDialog(
                    show = showWebShareDialog,
                    onDismissRequest = { showWebShareDialog = false },
                    manager = manager,
                )

                CouiManualIpDialog(
                    show = showManualIpDialog,
                    recentIps = recentManualIps,
                    onDismissRequest = { showManualIpDialog = false },
                    onSend = onSendManualIp,
                )

                var lastTargetPinPrompt by remember { mutableStateOf(pendingTargetPinPrompt) }
                if (pendingTargetPinPrompt != null) {
                    lastTargetPinPrompt = pendingTargetPinPrompt
                }
                CouiTargetDevicePinDialog(
                    show = pendingTargetPinPrompt != null,
                    sessionId = lastTargetPinPrompt?.sessionId ?: "",
                    targetAlias = lastTargetPinPrompt?.device?.alias ?: "",
                    onDismissRequest = { pendingTargetPinPrompt?.onDismiss?.invoke() },
                    onConfirm = { pin -> pendingTargetPinPrompt?.onPinEntered?.invoke(pin) },
                )

                CouiUpdateDialogHost(
                    show = showUpdateDialog,
                    manager = manager,
                    releaseInfo = availableUpdate,
                    onDismiss = { showUpdateDialog = false },
                )
            } else {
                PortDialog(
                    show = showPortDialog,
                    initialPort = settings.port,
                    onDismissRequest = { showPortDialog = false },
                    onConfirm = onConfirmPort,
                )

                SendTextDialog(
                    show = showSendTextDialog,
                    onDismissRequest = { showSendTextDialog = false },
                    onConfirm = onConfirmSendText,
                )

                AddContentBottomSheet(
                    show = showAddContentSheet,
                    onDismissRequest = { showAddContentSheet = false },
                    onPickFiles = onPickFilesAction,
                    onPickFolder = onPickFolderAction,
                    onPickMedia = onPickMediaAction,
                    onPickApps = { showAppPickerSheet = true },
                    onSendText = { showSendTextDialog = true },
                    onPasteClipboard = pickClipboard,
                )

                AppPickerBottomSheet(
                    show = showAppPickerSheet,
                    onDismissRequest = { showAppPickerSheet = false },
                    manager = manager,
                )

                org.localsend.miuix.ui.component.WebShareDialog(
                    show = showWebShareDialog,
                    onDismissRequest = { showWebShareDialog = false },
                    manager = manager,
                )

                org.localsend.miuix.ui.component.ManualIpDialog(
                    show = showManualIpDialog,
                    recentIps = recentManualIps,
                    onDismissRequest = { showManualIpDialog = false },
                    onSend = onSendManualIp,
                )

                val targetPinPrompt = pendingTargetPinPrompt
                if (targetPinPrompt != null) {
                    org.localsend.miuix.ui.component.TargetDevicePinDialog(
                        show = true,
                        sessionId = targetPinPrompt.sessionId,
                        targetAlias = targetPinPrompt.device.alias,
                        onDismissRequest = { targetPinPrompt.onDismiss() },
                        onConfirm = targetPinPrompt.onPinEntered,
                    )
                }

                UpdateDialogHost(
                    show = showUpdateDialog,
                    manager = manager,
                    releaseInfo = availableUpdate,
                    onDismiss = { showUpdateDialog = false },
                )
            }
        }
        if (uiSkin == UiSkin.COLOROS) {
            ProvideCouiMenuBackdrop { windowModifier ->
                CompositionLocalProvider(LocalCouiWindowBackdropAvailable provides true) {
                    Box(modifier = Modifier.fillMaxSize().then(windowModifier)) {
                        CouiSkinTheme { appWindowContent() }
                    }
                }
            }
        } else {
            appWindowContent()
        }
    }
}
