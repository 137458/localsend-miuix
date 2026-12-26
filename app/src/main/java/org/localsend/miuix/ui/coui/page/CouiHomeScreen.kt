@file:Suppress("LocalContextGetResourceValueCall")

package org.localsend.miuix.ui.coui.page

import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Item
import com.itos.coui.layout.Scaffold
import com.itos.coui.scroll.rememberCouiOverscrollEffect
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import org.localsend.miuix.R
import org.localsend.miuix.manager.LocalSendManager
import org.localsend.miuix.model.Device
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.TransferSession
import org.localsend.miuix.model.countCategories
import org.localsend.miuix.ui.component.AppIcons
import org.localsend.miuix.ui.component.FileThumbnail
import org.localsend.miuix.ui.component.InlineTransferProgress
import org.localsend.miuix.ui.coui.component.CouiIconAction
import org.localsend.miuix.ui.coui.component.CouiIncomingBadgeAction
import org.localsend.miuix.ui.coui.component.CouiRowSummary
import org.localsend.miuix.ui.coui.component.CouiRowTitle
import org.localsend.miuix.ui.coui.component.CouiScreenLargeTopAppBar
import org.localsend.miuix.ui.coui.component.CouiTopBarActionGroup
import org.localsend.miuix.ui.coui.component.CouiTopBarIconAction
import org.localsend.miuix.ui.coui.component.couiClick
import org.localsend.miuix.ui.coui.component.couiMinTouchTarget
import org.localsend.miuix.ui.coui.component.couiSpotlight
import org.localsend.miuix.ui.coui.dialog.CouiFilePreviewDialog
import org.localsend.miuix.ui.coui.dialog.CouiIndeterminateProgressBar
import org.localsend.miuix.ui.coui.theme.couiDangerColor
import org.localsend.miuix.ui.coui.theme.couiSuccessColor
import org.localsend.miuix.ui.screen.HomeActions
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.AddFolder
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.ExpandLess
import top.yukonga.miuix.kmp.icon.extended.ExpandMore
import top.yukonga.miuix.kmp.icon.extended.Folder
import top.yukonga.miuix.kmp.icon.extended.Image

// 首页列表前两项结构固定：0 是本机状态分区，1 是接收分区标题（无接收任务时该分区整体不渲染）。
// 顶栏接收中胶囊据此定位，避免此前写死索引 1 而在列表结构变化后滚错位置。
private const val HOME_LOCAL_STATUS_ITEM_INDEX = 0
private const val HOME_INCOMING_SECTION_ITEM_INDEX = HOME_LOCAL_STATUS_ITEM_INDEX + 1

// 接收分区高亮脉冲：两拍各 150ms，合计约 300ms 淡入再淡出
private const val INCOMING_PULSE_PEAK_ALPHA = 0.18f
private const val INCOMING_PULSE_STEP_MS = 150

/**
 * 首页（ColorOS 皮肤）：本机状态、正在接收的传输、待发送队列、快速选择与附近设备。
 *
 * 页面骨架走库 `layout.Scaffold` + `topappbar.LargeTopAppBar`：横向安全区由外层宿主的 Miuix Scaffold
 * 与列表内容留白承担，内层显式关闭重复系统栏消费并保留顶栏高度经 `state.contentPadding` 注入；大标题
 * 随列表滚动收成紧凑标题，折叠位移与栏高经 `state.contentPadding` 注入列表内侧，滚动内容从栏下
 * 穿过时由库的渐变遮罩与渐进模糊收边；行、分隔线与行内按压/点击反馈走库 `layout.Item`、
 * `layout.Divider` 与 `couiButtonFeedback`。
 *
 * 顶栏使用共享的 `CouiTopBarIconAction`，Android 14 以下回退至 `CouiIconAction`。
 */
@Composable
fun CouiHomeScreen(
    manager: LocalSendManager,
    contentPadding: PaddingValues,
    actions: HomeActions,
    incomingTaskCount: Int = 0,
    onOpenIncoming: () -> Unit = {},
) {
    val context = LocalContext.current
    val settings by manager.settings.collectAsStateWithLifecycle()
    val selectedFiles by manager.selectedFiles.collectAsStateWithLifecycle()
    val nearbyDevices by manager.nearbyDevices.collectAsStateWithLifecycle()
    val favoriteDevices by manager.favoriteDevices.collectAsStateWithLifecycle()
    val targetResendDevice by manager.targetResendDevice.collectAsStateWithLifecycle()
    val isScanning by manager.isScanning.collectAsStateWithLifecycle()
    val activeSessions by manager.activeSessions.collectAsStateWithLifecycle()
    val shares by manager.shares.collectAsStateWithLifecycle()

    // 收藏设备优先用扫描到的实时对象（其地址与端口才是当前可达的），扫描不到才回落持久化记录
    val favoriteDeviceList =
        remember(favoriteDevices, nearbyDevices, targetResendDevice) {
            val list =
                favoriteDevices.map { fav ->
                    nearbyDevices.firstOrNull { nearby -> fav.matches(nearby) } ?: fav.toDevice()
                }
            val resend = targetResendDevice
            if (resend != null) list.filterNot { it.matches(resend) } else list
        }
    val nonFavoriteNearbyDevices =
        remember(favoriteDevices, nearbyDevices, targetResendDevice) {
            val list =
                nearbyDevices.filterNot { nearby ->
                    favoriteDevices.any { fav -> fav.matches(nearby) }
                }
            val resend = targetResendDevice
            if (resend != null) list.filterNot { it.matches(resend) } else list
        }
    val incomingSessions = remember(activeSessions) { activeSessions.filter { it.isIncoming } }
    val outgoingSessions = remember(activeSessions) { activeSessions.filter { !it.isIncoming } }
    val nonNearbySessions =
        remember(outgoingSessions, nearbyDevices, favoriteDeviceList) {
            val allKnown = favoriteDeviceList + nearbyDevices
            outgoingSessions.filter { session ->
                allKnown.none { it.matches(session.device) }
            }
        }

    val localIps by manager.localIpAddresses.collectAsStateWithLifecycle()
    val primaryIp = localIps.firstOrNull() ?: "127.0.0.1"
    val boundPort by manager.serverPort.collectAsStateWithLifecycle()
    val displayPort = if (boundPort > 0) boundPort else settings.port

    val totalSelectedSize = remember(selectedFiles) { selectedFiles.sumOf { it.size } }
    val categoryCounts = remember(selectedFiles) { selectedFiles.countCategories() }
    val imagesLabel = stringResource(R.string.send_cat_images_count, categoryCounts.images)
    val videosLabel = stringResource(R.string.send_cat_videos_count, categoryCounts.videos)
    val audiosLabel = stringResource(R.string.send_cat_audios_count, categoryCounts.audios)
    val textsLabel = stringResource(R.string.send_cat_texts_count, categoryCounts.texts)
    val apksLabel = stringResource(R.string.send_cat_apks_count, categoryCounts.apks)
    val othersLabel = stringResource(R.string.send_cat_others_count, categoryCounts.others)
    val categoryBreakdown =
        remember(categoryCounts, imagesLabel, videosLabel, audiosLabel, textsLabel, apksLabel, othersLabel) {
            buildList {
                if (categoryCounts.images > 0) add(imagesLabel)
                if (categoryCounts.videos > 0) add(videosLabel)
                if (categoryCounts.audios > 0) add(audiosLabel)
                if (categoryCounts.texts > 0) add(textsLabel)
                if (categoryCounts.apks > 0) add(apksLabel)
                if (categoryCounts.others > 0) add(othersLabel)
            }
        }

    var isRefreshing by remember { mutableStateOf(false) }
    var refreshRequest by remember { mutableIntStateOf(0) }
    var previewingIndex by remember { mutableIntStateOf(-1) }
    var isFileListExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(refreshRequest) {
        if (refreshRequest == 0) return@LaunchedEffect
        manager.refreshDevicesAwait()
        isRefreshing = false
    }

    val sendTo: (Device) -> Unit = { device ->
        if (selectedFiles.isEmpty()) {
            Toast.makeText(context, context.getString(R.string.toast_empty_selection_warn), Toast.LENGTH_SHORT).show()
        } else {
            manager.sendFilesTo(device)
            Toast.makeText(context, context.getString(R.string.toast_initiating_transfer, device.alias), Toast.LENGTH_SHORT).show()
        }
    }

    val maybeOnRefresh: () -> Unit = {
        if (!isRefreshing) {
            isRefreshing = true
            refreshRequest++
        }
    }

    // 大标题折叠：canScrollBackward 决定正文到顶后才展开标题，回弹期间不提前弹开。
    // derivedStateOf 把滚动状态读取收进派生快照，避免每帧重组整页。
    val listState = rememberLazyListState()
    val canScrollBackward = remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val scrollBehavior =
        CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior(canScroll = { canScrollBackward.value })
    val density = LocalDensity.current

    // 顶栏接收中胶囊的点击反馈：滚到接收分区后让分区底色做一次 alpha 脉冲，
    // 即使分区已在可见区也有明确响应；脉冲值来自 Animatable，避免每次点击新建动画状态。
    val incomingPulseAlpha = remember { Animatable(0f) }
    var incomingPulseRequest by remember { mutableIntStateOf(0) }

    LaunchedEffect(incomingPulseRequest) {
        if (incomingPulseRequest == 0) return@LaunchedEffect
        val targetIndex =
            if (incomingSessions.isNotEmpty()) HOME_INCOMING_SECTION_ITEM_INDEX else HOME_LOCAL_STATUS_ITEM_INDEX
        listState.animateScrollToItem(targetIndex)
        incomingPulseAlpha.snapTo(0f)
        incomingPulseAlpha.animateTo(INCOMING_PULSE_PEAK_ALPHA, tween(INCOMING_PULSE_STEP_MS))
        incomingPulseAlpha.animateTo(0f, tween(INCOMING_PULSE_STEP_MS))
    }

    Scaffold(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouiTheme.colorScheme.background)
                // 折叠连接只挂到滚动内容的祖先一次；LazyColumn 上不再叠 nestedScroll。
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        // 外层 Miuix Scaffold 已包一层主导航窗口容器；此处显式清零外围 insets，避免嵌套重复消费，
        // 顶部状态栏由 LargeTopAppBar 的默认 insets 单独处理并经 collapsedPadding 注入列表。
        windowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            CouiScreenLargeTopAppBar(
                title = stringResource(R.string.app_name),
                actions = {
                    CouiTopBarActionGroup {
                        CouiIncomingBadgeAction(
                            incomingTaskCount = incomingTaskCount,
                            onClick = {
                                // 被 dismiss 的接收弹窗仍需能被重新打开，滚动与高亮由上面的 LaunchedEffect 负责
                                onOpenIncoming()
                                incomingPulseRequest++
                            },
                        )
                        CouiTopBarIconAction(
                            icon = AppIcons.Edit,
                            contentDescription = stringResource(R.string.action_input_ip),
                            tint = if (isRefreshing) CouiTheme.colorScheme.onSurfaceVariant else null,
                            onClick = actions.onManualIp,
                        )
                        CouiTopBarIconAction(
                            icon = AppIcons.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                            tint = if (isRefreshing) CouiTheme.colorScheme.onSurfaceVariant else null,
                            onClick = {
                                maybeOnRefresh()
                                manager.refreshDevices()
                                Toast.makeText(context, context.getString(R.string.toast_multicast_sent), Toast.LENGTH_SHORT).show()
                            },
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { scaffoldPadding ->
        // 折叠位移由库 state.contentPadding 注入：它消费 Scaffold 原始 padding 并叠加顶栏收起的位移，
        // 只平移正文顶部留白，不移动滚动视口（库 KDoc 明确不可再整体平移视口）。
        val collapsedPadding = scrollBehavior.state.contentPadding(scaffoldPadding, density)
        // 回弹效果按滚动容器独占：在 item 作用域外记住，列表重组时不会反复重建
        val homeOverscroll = rememberCouiOverscrollEffect()
        // LazyColumn 的 overscrollEffect 实参由内部 scrollableArea 挂载回弹节点；
        // 再叠 Modifier.overscroll 会把同一个 EdgeNode 二次 attach。
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            overscrollEffect = homeOverscroll,
            // 顶栏高度由折叠状态的 contentPadding 注入：首项被推到栏下，滚动时内容从栏下穿过，
            // 栏底过渡由库 TopAppBarSurface 的渐变遮罩与渐进模糊负责。
            contentPadding =
                PaddingValues(
                    start = CouiPageDefaults.horizontalMargin,
                    end = CouiPageDefaults.horizontalMargin,
                    top = collapsedPadding.calculateTopPadding() + 4.dp,
                    bottom = contentPadding.calculateBottomPadding() + 28.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 1. 本机状态：可被发现的地址 + 接收策略
            item {
                CouiHomeSection(title = stringResource(R.string.receive_section_local_device)) {
                    CouiHomeRow(
                        icon = AppIcons.localDeviceIcon(),
                        title = settings.alias,
                        onClick = actions.onOpenRenameDialog,
                    )
                    Divider()
                    CouiHomeRow(
                        title = "$primaryIp:$displayPort",
                        summary = if (localIps.size > 1) localIps.joinToString(", ") else null,
                        onClick = {
                            manager.copyTextToClipboard("$primaryIp:$displayPort")
                            Toast.makeText(context, context.getString(R.string.toast_copied_to_clipboard), Toast.LENGTH_SHORT).show()
                        },
                    )
                    Divider()
                    CouiLocalStatusRow(
                        receivingCount = incomingSessions.size,
                        quickSave = settings.quickSave,
                    )
                }
            }

            // 2. 正在接收的传输：标题在 items 外提一次，卡片按会话逐条；无任务时不渲染标题与卡片
            if (incomingSessions.isNotEmpty()) {
                item {
                    CouiSectionTitle(text = stringResource(R.string.receive_section_incoming_count, incomingSessions.size))
                }
                items(incomingSessions, key = { "in_" + it.sessionId }) { session ->
                    CouiHomeSection(highlightAlpha = incomingPulseAlpha.value) {
                        CouiHomeRow(
                            icon = AppIcons.getDeviceIcon(session.device.deviceType),
                            title = session.device.alias,
                            summary = session.device.displaySummary,
                        )
                        InlineTransferProgress(
                            session = session,
                            onCancel = { manager.cancelTransfer(session.sessionId) },
                            onAccept = { manager.acceptAllIncomingTransfer(session.sessionId) },
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        )
                    }
                }
            }

            // 3. 待发送队列：头部三按钮 + 文件行，超过三条折叠
            if (selectedFiles.isNotEmpty()) {
                item {
                    CouiHomeSection(title = stringResource(R.string.send_section_selected_files)) {
                        Column(
                            modifier =
                                Modifier
                                    .padding(CouiPageDefaults.rowPadding)
                                    .animateContentSize(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val summaryHeader =
                                        stringResource(
                                            R.string.send_selected_summary_header,
                                            selectedFiles.size,
                                            FileItem.formatFileSize(totalSelectedSize),
                                        )
                                    Text(
                                        text = if (categoryBreakdown.isEmpty()) summaryHeader else summaryHeader + " · " + categoryBreakdown.joinToString(" · "),
                                        kind = CouiTextKind.ItemTitle,
                                        color = CouiTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    CouiPillButton(text = stringResource(R.string.btn_preview)) { previewingIndex = 0 }
                                    CouiPillButton(text = stringResource(R.string.btn_add), onClick = actions.onOpenAddSheet)
                                    CouiPillButton(text = stringResource(R.string.btn_clear)) { manager.clearFiles() }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            val filesToDisplay =
                                if (selectedFiles.size > 3 && !isFileListExpanded) {
                                    selectedFiles.take(3)
                                } else {
                                    selectedFiles
                                }
                            filesToDisplay.forEach { file ->
                                key(file.id) {
                                    val actualIndex = selectedFiles.indexOfFirst { it.id == file.id }.coerceAtLeast(0)
                                    CouiSelectedFileRow(
                                        file = file,
                                        onOpenPreview = { previewingIndex = actualIndex },
                                        onRemove = { manager.removeFile(file.id) },
                                    )
                                }
                            }

                            if (selectedFiles.size > 3) {
                                Spacer(modifier = Modifier.height(4.dp))
                                val expandSource = remember { MutableInteractionSource() }
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clip(CouiShape(12.dp))
                                            .couiSpotlight()
                                            .couiButtonFeedback(CouiTheme.isDark, expandSource)
                                            .clickable(
                                                expandSource,
                                                null,
                                                role = Role.Button,
                                                onClick = couiClick { isFileListExpanded = !isFileListExpanded },
                                            ).padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val expandTint =
                                        if (isFileListExpanded) CouiTheme.colorScheme.onSurfaceVariant else CouiTheme.colorScheme.accentOnSurface
                                    Text(
                                        text =
                                            if (isFileListExpanded) {
                                                stringResource(R.string.send_collapse_files)
                                            } else {
                                                stringResource(R.string.send_expand_files, selectedFiles.size - 3)
                                            },
                                        kind = CouiTextKind.ItemSummary,
                                        color = expandTint,
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        imageVector = if (isFileListExpanded) MiuixIcons.ExpandLess else MiuixIcons.ExpandMore,
                                        contentDescription = null,
                                        tint = expandTint,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. 快速选择内容：两行三列
            item {
                CouiHomeSection(title = stringResource(R.string.send_section_quick_pick)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(CouiPageDefaults.rowPadding),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CouiQuickAction(
                                title = stringResource(R.string.send_quick_action_files),
                                icon = MiuixIcons.Folder,
                                onClick = actions.onPickFiles,
                                modifier = Modifier.weight(1f),
                            )
                            CouiQuickAction(
                                title = stringResource(R.string.send_quick_action_folder),
                                icon = MiuixIcons.AddFolder,
                                onClick = actions.onPickFolder,
                                modifier = Modifier.weight(1f),
                            )
                            CouiQuickAction(
                                title = stringResource(R.string.send_quick_action_media),
                                icon = MiuixIcons.Image,
                                onClick = actions.onPickMedia,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CouiQuickAction(
                                title = stringResource(R.string.send_quick_action_apps),
                                icon = AppIcons.App,
                                onClick = actions.onPickApps,
                                modifier = Modifier.weight(1f),
                            )
                            CouiQuickAction(
                                title = stringResource(R.string.send_quick_action_text),
                                icon = AppIcons.Text,
                                onClick = actions.onSendText,
                                modifier = Modifier.weight(1f),
                            )
                            CouiQuickAction(
                                title = stringResource(R.string.send_quick_action_clipboard),
                                icon = AppIcons.Paste,
                                onClick = actions.onPasteClipboard,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // 5. Web Share 入口
            item {
                CouiHomeSection {
                    CouiHomeRow(
                        icon = AppIcons.Web,
                        title =
                            if (shares.isNotEmpty()) {
                                stringResource(R.string.send_web_share_running_title, shares.first().files.size)
                            } else {
                                stringResource(R.string.send_web_share_idle_title)
                            },
                        iconTint = if (shares.isNotEmpty()) CouiTheme.colorScheme.accentOnSurface else CouiTheme.colorScheme.onSurfaceVariant,
                        onClick = actions.onOpenWebShare,
                    )
                }
            }

            // 6. 历史一键重发的目标设备
            if (targetResendDevice != null) {
                val resendDev = targetResendDevice!!
                item {
                    CouiHomeSection(title = stringResource(R.string.history_action_resend)) {
                        CouiHomeRow(
                            icon = AppIcons.getDeviceIcon(resendDev.deviceType),
                            title = resendDev.alias,
                            summary = resendDev.displaySummary,
                            trailing = {
                                CouiIconAction(
                                    icon = MiuixIcons.Close,
                                    contentDescription = stringResource(R.string.btn_cancel),
                                    tint = CouiTheme.colorScheme.onSurfaceVariant,
                                    onClick = { manager.clearTargetResendDevice() },
                                )
                            },
                            onClick = {
                                manager.clearTargetResendDevice()
                                sendTo(resendDev)
                            },
                        )
                    }
                }
            }

            // 7. 收藏设备：标题在 items 外提一次，卡片仍一台一张
            if (favoriteDeviceList.isNotEmpty()) {
                item {
                    CouiSectionTitle(text = stringResource(R.string.send_favorites_title))
                }
                items(favoriteDeviceList, key = { "fav_" + it.identityKey }) { device ->
                    CouiHomeSection {
                        CouiDeviceCardContent(
                            device = device,
                            isFavorite = true,
                            sessions = outgoingSessions,
                            onToggleFavorite = { manager.toggleFavorite(device) },
                            onSend = { sendTo(device) },
                            onCancelTransfer = { sessionId -> manager.cancelTransfer(sessionId) },
                        )
                    }
                }
            }

            // 8. 附近设备
            val totalDeviceCount = nonFavoriteNearbyDevices.size + nonNearbySessions.size
            item {
                CouiSectionTitle(text = stringResource(R.string.send_section_nearby_devices, totalDeviceCount))
            }

            if (isScanning) {
                item {
                    CouiHomeSection {
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(
                                text = stringResource(R.string.send_scanning_subnet_hint),
                                kind = CouiTextKind.ItemSummary,
                                color = CouiTheme.colorScheme.accentOnSurface,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            CouiIndeterminateProgressBar()
                        }
                    }
                }
            }

            if (nonFavoriteNearbyDevices.isEmpty() && nonNearbySessions.isEmpty() && !isScanning) {
                item {
                    CouiHomeSection {
                        CouiEmptyState(
                            icon = AppIcons.SearchDevice,
                            title = stringResource(R.string.send_searching_devices_title),
                        )
                    }
                }
            } else {
                items(nonFavoriteNearbyDevices, key = { it.identityKey }) { device ->
                    CouiHomeSection {
                        CouiDeviceCardContent(
                            device = device,
                            isFavorite = false,
                            sessions = outgoingSessions,
                            onToggleFavorite = { manager.toggleFavorite(device) },
                            onSend = { sendTo(device) },
                            onCancelTransfer = { sessionId -> manager.cancelTransfer(sessionId) },
                        )
                    }
                }
                // 手动输入 IP 起的目标不在扫描列表里，同样在本卡内展示进度
                if (nonNearbySessions.isNotEmpty()) {
                    items(nonNearbySessions, key = { "manual_" + it.sessionId }) { session ->
                        CouiHomeSection {
                            CouiHomeRow(
                                icon = AppIcons.getDeviceIcon(session.device.deviceType),
                                title = session.device.alias,
                                summary = session.device.displaySummary,
                            )
                            InlineTransferProgress(
                                session = session,
                                onCancel = { manager.cancelTransfer(session.sessionId) },
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    CouiFilePreviewDialog(
        files = selectedFiles,
        show = previewingIndex >= 0 && previewingIndex < selectedFiles.size,
        initialIndex = previewingIndex.coerceAtLeast(0),
        onRemoveFile = { fileToRemove -> manager.removeFile(fileToRemove.id) },
        onDismissRequest = { previewingIndex = -1 },
    )
}

/** 分组标题：卡片外的一行小字，与屏幕左缘 32dp 缩进对齐（16dp 列表边距 + 16dp 行内边距）。 */
@Composable
private fun CouiSectionTitle(text: String) {
    Text(
        text = text,
        kind = CouiTextKind.GroupTitle,
        color = CouiTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Start,
        modifier =
            Modifier
                .padding(start = CouiPageDefaults.rowPadding, end = CouiPageDefaults.rowPadding, top = 6.dp, bottom = 2.dp)
                .semantics { heading() },
    )
}

/**
 * 分组容器：可选标题 + 卡片表面。
 *
 * 外边距由外层 LazyColumn 的 `CouiPageDefaults.horizontalMargin`（16dp）统一承担；
 * 卡片形状统一对齐 `CouiPageDefaults.shape`（24dp, 3f 连续曲率）；卡内分隔线统一用库 `layout.Divider`。
 * [highlightAlpha] 只在顶栏胶囊点击后的脉冲期间非 0，用 accent 底色临时提亮该卡片。
 */
@Composable
private fun CouiHomeSection(
    title: String? = null,
    highlightAlpha: Float = 0f,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (title != null) {
            CouiSectionTitle(text = title)
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(CouiPageDefaults.shape)
                    .background(CouiTheme.colorScheme.card)
                    .then(
                        // 静止时不叠透明层，只有脉冲期间才多画一层 accent 底色
                        if (highlightAlpha > 0f) {
                            Modifier.background(CouiTheme.colorScheme.accent.copy(alpha = highlightAlpha))
                        } else {
                            Modifier
                        },
                    ),
            content = content,
        )
    }
}

/**
 * 行：可选左图标 + 标题 + 可选说明 + 可选行尾插槽。
 *
 * 交给库 `layout.Item`：`onClick` 非空时它自带唯一的 `couiButtonFeedback(list = true)`
 * 与 `clickable(role = Role.Button)`，行内留白也进点击区，行高按库默认最小 48dp。
 * 点击语义仍挂在整行上而不是标题上，避免只有文字区域响应。
 */
@Composable
private fun CouiHomeRow(
    title: String,
    onClick: (() -> Unit)? = null,
    icon: ImageVector? = null,
    summary: String? = null,
    iconTint: Color = CouiTheme.colorScheme.accentOnSurface,
    trailing: (@Composable () -> Unit)? = null,
) {
    // 先落成带类型的局部 val，空值直接给 null，行内不留占位
    val iconSlot: (@Composable () -> Unit)? =
        if (icon == null) {
            null
        } else {
            {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    val summarySlot: (@Composable () -> Unit)? =
        if (summary == null) {
            null
        } else {
            { CouiRowSummary(text = summary) }
        }
    Item(
        modifier = Modifier.couiSpotlight(enabled = onClick != null),
        icon = iconSlot,
        summary = summarySlot,
        trailing = {
            if (trailing != null) {
                Spacer(modifier = Modifier.width(8.dp))
                trailing()
            }
        },
        onClick = onClick?.let { couiClick(it) },
        dark = CouiTheme.isDark,
        title = { CouiRowTitle(text = title) },
    )
}

/** 本机接收状态：左状态点 + 接收中文案，右侧当前接收策略。 */
@Composable
private fun CouiLocalStatusRow(
    receivingCount: Int,
    quickSave: Boolean,
) {
    val receiving = receivingCount > 0
    val dotColor = if (receiving) CouiTheme.colorScheme.accentOnSurface else couiSuccessColor()
    val textColor = if (receiving) CouiTheme.colorScheme.accentOnSurface else CouiTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = if (receiving) stringResource(R.string.home_status_receiving, receivingCount) else stringResource(R.string.home_status_ready),
            kind = CouiTextKind.ItemSummary,
            color = textColor,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = if (quickSave) stringResource(R.string.home_receive_mode_auto) else stringResource(R.string.home_receive_mode_confirm),
            kind = CouiTextKind.ItemSummary,
            color = CouiTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 内容胶囊按钮保留 34 dp 视觉高度和独立的最小触控区域。 */
@Composable
private fun CouiPillButton(
    text: String,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier =
            Modifier
                .clickable(source, null, enabled = true, role = Role.Button, onClick = couiClick(onClick))
                .couiMinTouchTarget(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .clip(CouiCapsuleShape)
                    .couiSpotlight(compact = true)
                    .background(CouiTheme.colorScheme.container)
                    .couiButtonFeedback(CouiTheme.isDark, source)
                    .defaultMinSize(minWidth = 56.dp, minHeight = 34.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                kind = CouiTextKind.ItemSummary,
                color = CouiTheme.colorScheme.accentOnSurface,
                maxLines = 1,
            )
        }
    }
}

/** 快速选择格：图标在上、文案在下，占满所属列宽。 */
@Composable
private fun CouiQuickAction(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = remember { MutableInteractionSource() }
    Column(
        modifier =
            modifier
                .clip(CouiShape(16.dp))
                .couiSpotlight()
                .background(CouiTheme.colorScheme.container)
                .couiButtonFeedback(CouiTheme.isDark, source)
                .clickable(source, null, enabled = true, role = Role.Button, onClick = couiClick(onClick))
                .defaultMinSize(minHeight = 66.dp)
                .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = CouiTheme.colorScheme.accentOnSurface,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = title,
            kind = CouiTextKind.ItemSummary,
            color = CouiTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 待发送队列里的文件行：缩略图 + 名称/体积 + 删除。 */
@Composable
private fun CouiSelectedFileRow(
    file: FileItem,
    onOpenPreview: () -> Unit,
    onRemove: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(CouiShape(12.dp))
                .couiSpotlight()
                .couiButtonFeedback(CouiTheme.isDark, source)
                .clickable(source, null, enabled = true, role = Role.Button, onClick = couiClick(onOpenPreview))
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileThumbnail(file = file, size = 44.dp)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (file.isTextMessage) stringResource(R.string.send_type_text_message) else file.name,
                kind = CouiTextKind.ItemTitle,
                color = CouiTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text =
                    if (file.isTextMessage) {
                        (file.textContent?.take(30)?.replace("\n", " ") ?: "") + " • " + file.formattedSize
                    } else {
                        file.formattedSize
                    },
                kind = CouiTextKind.ItemSummary,
                color = CouiTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        CouiIconAction(
            icon = MiuixIcons.Delete,
            contentDescription = stringResource(R.string.btn_delete),
            tint = couiDangerColor(),
            onClick = onRemove,
        )
    }
}

/** 设备卡内容：别名与摘要行 + 收藏按钮 + 该设备当前会话的内嵌进度。 */
@Composable
private fun CouiDeviceCardContent(
    device: Device,
    isFavorite: Boolean,
    sessions: List<TransferSession>,
    onToggleFavorite: () -> Unit,
    onSend: () -> Unit,
    onCancelTransfer: (String) -> Unit,
) {
    val deviceSessions =
        remember(sessions, device) {
            sessions.filter { it.device.matches(device) }
        }
    val networkLabel =
        if (device.alternateIps.isNotEmpty()) {
            stringResource(R.string.send_device_multi_subnet_tag, device.alternateIps.size)
        } else {
            ""
        }
    CouiHomeRow(
        icon = AppIcons.getDeviceIcon(device.deviceType),
        title = device.alias,
        summary = device.displaySummaryWithExtra(networkLabel),
        trailing = {
            CouiIconAction(
                icon = if (isFavorite) AppIcons.Favorite else AppIcons.FavoriteBorder,
                contentDescription = if (isFavorite) stringResource(R.string.send_action_unfavorite) else stringResource(R.string.send_action_favorite),
                tint = if (isFavorite) CouiTheme.colorScheme.accentOnSurface else CouiTheme.colorScheme.onSurfaceVariant,
                onClick = onToggleFavorite,
            )
        },
        onClick = onSend,
    )
    for (session in deviceSessions) {
        key(session.sessionId) {
            InlineTransferProgress(
                session = session,
                onCancel = { onCancelTransfer(session.sessionId) },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
    }
}

/** 空态：一个居中图标加一行提示，不占满整屏。 */
@Composable
private fun CouiEmptyState(
    icon: ImageVector,
    title: String,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = CouiTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = title,
            kind = CouiTextKind.ItemSummary,
            color = CouiTheme.colorScheme.onSurfaceVariant,
        )
    }
}
