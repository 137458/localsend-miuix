@file:Suppress("LocalContextGetResourceValueCall")

package org.localsend.miuix.ui.coui.page

import android.os.Build
import android.widget.Toast
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Scaffold
import com.itos.coui.scroll.rememberCouiOverscrollEffect
import com.itos.coui.segmentbutton.SegmentedControl
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import kotlinx.coroutines.launch
import org.localsend.miuix.R
import org.localsend.miuix.manager.LocalSendManager
import org.localsend.miuix.model.HistoryFilterTab
import org.localsend.miuix.model.TransferHistoryItem
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.model.filterByTab
import org.localsend.miuix.ui.component.AppIcons
import org.localsend.miuix.ui.component.HistoryScrollResetEffect
import org.localsend.miuix.ui.coui.component.CouiIncomingBadgeAction
import org.localsend.miuix.ui.coui.component.CouiScreenLargeTopAppBar
import org.localsend.miuix.ui.coui.component.CouiTopBarActionGroup
import org.localsend.miuix.ui.coui.component.CouiTopBarIconAction
import org.localsend.miuix.ui.coui.component.couiClick
import org.localsend.miuix.ui.coui.component.couiMinTouchTarget
import org.localsend.miuix.ui.coui.component.couiSelectableTab
import org.localsend.miuix.ui.coui.component.couiSpotlight
import org.localsend.miuix.ui.coui.component.couiValueChange
import org.localsend.miuix.ui.coui.dialog.CouiAlertDialog
import org.localsend.miuix.ui.coui.dialog.CouiHistoryDetailDialog
import org.localsend.miuix.ui.coui.theme.couiDangerColor
import org.localsend.miuix.ui.util.openDownloadFolder
import org.localsend.miuix.ui.util.rememberUiTimeText
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Delete
import com.itos.coui.theme.CouiTheme as CouiKitTheme

/**
 * 传输历史页（ColorOS 皮肤）：筛选、卡片、详情与删除确认的行为与 HyperOS 皮肤一致，
 * 视觉改用 coUI-Kit 的配色、形状与字阶。骨架用库 Scaffold + LargeTopAppBar（顶栏自己消费状态栏内边距），
 * 筛选在 Android 14 及以上用库 SegmentedControl；coUI-Kit 没有卡片与图标组件，
 * 卡片由 Row 自绘，图标沿用项目既有 AppIcons（tint 由本页指定）。
 */
@Composable
fun CouiHistoryScreen(
    manager: LocalSendManager,
    contentPadding: PaddingValues,
    onOpenHome: () -> Unit,
    incomingTaskCount: Int = 0,
    onOpenIncoming: () -> Unit = onOpenHome,
    isActive: Boolean = true,
) {
    val context = LocalContext.current
    val history by manager.transferHistory.collectAsStateWithLifecycle()
    val settings by manager.settings.collectAsStateWithLifecycle()
    val scheme = CouiKitTheme.colorScheme
    val errorColor = couiDangerColor()
    val coroutineScope = rememberCoroutineScope()

    var selectedFilterIndex by rememberSaveable { mutableIntStateOf(0) }
    var selectedItem by remember { mutableStateOf<TransferHistoryItem?>(null) }
    var itemToDelete by remember { mutableStateOf<TransferHistoryItem?>(null) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    val filterTabs =
        listOf(
            stringResource(R.string.history_tab_all),
            stringResource(R.string.history_tab_receive),
            stringResource(R.string.history_tab_send),
        )
    val currentTab =
        when (selectedFilterIndex) {
            1 -> HistoryFilterTab.RECEIVE
            2 -> HistoryFilterTab.SEND
            else -> HistoryFilterTab.ALL
        }
    val filteredHistory =
        remember(history, currentTab) {
            history.filterByTab(currentTab)
        }

    val listState = rememberLazyListState()
    val canScrollBackward = remember(listState) { derivedStateOf { listState.canScrollBackward } }
    var topBarResetKey by remember { mutableIntStateOf(0) }
    val scrollBehavior =
        key(topBarResetKey) {
            CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior(canScroll = { canScrollBackward.value })
        }
    val currentScrollBehavior by rememberUpdatedState(scrollBehavior)

    HistoryScrollResetEffect(
        isActive = isActive,
        selectedFilterIndex = selectedFilterIndex,
        filteredHistory = filteredHistory,
        listState = listState,
        onResetTopBar = {
            // CouiCollapsingAppBarState 未暴露公开 offset setter，仅在离屏或切筛选且已折叠时重建以恢复展开态
            if (currentScrollBehavior.state.collapsedFraction > 0f) {
                topBarResetKey++
            }
        },
    )
    val density = LocalDensity.current
    // 筛选胶囊凝光采样源：带页面底色绘制，避免滚动卡片之间透明像素在玻璃边缘产生暗框；主题切换时随底色重建
    val filterBackdrop =
        if (shouldUseCouiSegmentedControl(Build.VERSION.SDK_INT)) {
            key(scheme.background) {
                rememberCouiBackdrop(
                    diagnosticName = "coui-history-filter",
                    drawSource = {
                        drawRect(scheme.background)
                        drawContent()
                    },
                )
            }
        } else {
            null
        }

    Scaffold(
        modifier =
            Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        // 外层 Miuix Scaffold 已承载窗口安全区；此处显式清零外围 insets，避免嵌套重复消费，
        // 顶栏状态栏与横向安全区由 LargeTopAppBar 默认 insets 及筛选栏/列表内容内边距分别处理。
        windowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = scheme.background,
        topBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                CouiScreenLargeTopAppBar(
                    title = stringResource(R.string.history_title),
                    actions = {
                        CouiTopBarActionGroup {
                            CouiIncomingBadgeAction(
                                incomingTaskCount = incomingTaskCount,
                                onClick = onOpenIncoming,
                            )
                            CouiTopBarIconAction(
                                icon = AppIcons.Folder,
                                contentDescription = stringResource(R.string.history_action_open_folder),
                                onClick = {
                                    openDownloadFolder(
                                        context = context,
                                        downloadTreeUri = settings.downloadTreeUri,
                                    )
                                },
                            )
                            if (history.isNotEmpty()) {
                                CouiTopBarIconAction(
                                    icon = MiuixIcons.Delete,
                                    contentDescription = stringResource(R.string.history_dialog_clear_title),
                                    tint = errorColor,
                                    onClick = { showClearConfirmDialog = true },
                                )
                            }
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
                CouiHistoryFilterBar(
                    labels = filterTabs,
                    selectedIndex = selectedFilterIndex,
                    onSelected = { selectedFilterIndex = it },
                    backdrop = filterBackdrop,
                )
            }
        },
    ) { scaffoldPadding ->
        val collapsedPadding = scrollBehavior.state.contentPadding(scaffoldPadding, density)
        // 回弹效果按滚动容器独占：在 item 作用域外记住，列表重组时不会反复重建
        val historyOverscroll = rememberCouiOverscrollEffect()
        // 回弹节点由 LazyColumn 内部的 scrollableArea 挂载，不能再叠 Modifier.overscroll；
        // 顶栏高度只放进列表内侧 contentPadding：正文与栏位同点叠放，内容从栏下穿过才会被顶栏材质采样
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .then(if (filterBackdrop != null) Modifier.couiBackdrop(filterBackdrop) else Modifier),
            state = listState,
            overscrollEffect = historyOverscroll,
            contentPadding =
                PaddingValues(
                    start = CouiPageDefaults.horizontalMargin,
                    end = CouiPageDefaults.horizontalMargin,
                    top = collapsedPadding.calculateTopPadding() + 4.dp,
                    bottom = contentPadding.calculateBottomPadding() + 28.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (filteredHistory.isEmpty()) {
                item(key = "empty") {
                    CouiHistoryEmptyState(
                        modifier = Modifier.fillParentMaxSize(),
                        text =
                            when (selectedFilterIndex) {
                                1 -> stringResource(R.string.history_empty_receive)
                                2 -> stringResource(R.string.history_empty_send)
                                else -> stringResource(R.string.history_empty_title)
                            },
                    )
                }
            } else {
                items(filteredHistory, key = { it.id }) { item ->
                    CouiHistoryCard(
                        item = item,
                        onOpenDetail = { selectedItem = item },
                        onLongPress = { itemToDelete = item },
                        onCopyText = { text ->
                            manager.copyTextToClipboard(text)
                            Toast.makeText(context, context.getString(R.string.toast_copied_to_clipboard), Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }

    CouiHistoryDetailDialog(
        item = selectedItem,
        show = selectedItem != null,
        onDismissRequest = { selectedItem = null },
        onDelete = { id -> manager.deleteHistoryItem(id) },
        onResend = { item ->
            coroutineScope.launch {
                val count = manager.resendHistoryItem(item)
                if (count > 0) {
                    selectedItem = null
                    onOpenHome()
                } else {
                    Toast.makeText(context, context.getString(R.string.history_resend_empty_hint), Toast.LENGTH_SHORT).show()
                }
            }
        },
    )

    var lastItemToDelete by remember { mutableStateOf(itemToDelete) }
    if (itemToDelete != null) {
        lastItemToDelete = itemToDelete
    }
    val renderDeleteTarget = itemToDelete ?: lastItemToDelete

    CouiAlertDialog(
        show = itemToDelete != null,
        title = stringResource(R.string.history_dialog_delete_title),
        message = renderDeleteTarget?.let { stringResource(R.string.history_dialog_delete_msg, it.deviceAlias) } ?: "",
        confirmText = stringResource(R.string.history_detail_btn_delete_record),
        onConfirm = {
            itemToDelete?.let { target ->
                manager.deleteHistoryItem(target.id)
                itemToDelete = null
                Toast.makeText(context, context.getString(R.string.toast_history_item_deleted), Toast.LENGTH_SHORT).show()
            }
        },
        onDismissRequest = { itemToDelete = null },
        dismissText = stringResource(R.string.btn_cancel),
        danger = true,
    )

    var lastClearCount by remember { mutableIntStateOf(history.size) }
    if (showClearConfirmDialog && history.isNotEmpty()) {
        lastClearCount = history.size
    }

    CouiAlertDialog(
        show = showClearConfirmDialog,
        title = stringResource(R.string.history_dialog_clear_title),
        message = stringResource(R.string.history_dialog_clear_msg, lastClearCount),
        confirmText = stringResource(R.string.btn_clear),
        onConfirm = {
            if (showClearConfirmDialog) {
                showClearConfirmDialog = false
                manager.clearHistory()
            }
        },
        onDismissRequest = { showClearConfirmDialog = false },
        dismissText = stringResource(R.string.btn_cancel),
        danger = true,
    )
}

/** 库分段控件的系统门槛：材质与滑动着色依赖 Android 14（API 34），库函数本身带 RequiresApi(34)。 */
private const val COUI_SEGMENTED_CONTROL_MIN_SDK = 34

@ChecksSdkIntAtLeast(api = COUI_SEGMENTED_CONTROL_MIN_SDK)
internal fun shouldUseCouiSegmentedControl(sdkInt: Int): Boolean = sdkInt >= COUI_SEGMENTED_CONTROL_MIN_SDK

/**
 * 筛选栏：Android 14 及以上使用带凝光背景采样的库 [SegmentedControl] 悬浮椭圆胶囊，
 * Android 12-13 退回同形制的单胶囊外框三段切换；外层保持透明，让滚动内容从胶囊下方穿过。
 */
@Composable
private fun CouiHistoryFilterBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    backdrop: CouiBackdrop?,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = CouiPageDefaults.horizontalMargin, vertical = 8.dp),
    ) {
        if (shouldUseCouiSegmentedControl(Build.VERSION.SDK_INT)) {
            CouiLibraryFilterTabs(
                labels = labels,
                selectedIndex = selectedIndex,
                onSelected = onSelected,
                backdrop = backdrop,
            )
        } else {
            CouiPlainFilterTabs(labels = labels, selectedIndex = selectedIndex, onSelected = onSelected)
        }
    }
}

/** 库分支：仅在通过 SDK 版本检查后调用。 */
@RequiresApi(COUI_SEGMENTED_CONTROL_MIN_SDK)
@Composable
private fun CouiLibraryFilterTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    backdrop: CouiBackdrop?,
) {
    // 库只在拖动跨项时额外发送 TextHandleMove。点选与拖选统一由 onSelected 反馈一次。
    val haptics = LocalHapticFeedback.current
    val filterHaptics =
        remember(haptics) {
            object : HapticFeedback {
                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                    if (hapticFeedbackType != HapticFeedbackType.TextHandleMove) {
                        haptics.performHapticFeedback(hapticFeedbackType)
                    }
                }
            }
        }
    CompositionLocalProvider(LocalHapticFeedback provides filterHaptics) {
        SegmentedControl(
            modifier = Modifier.fillMaxWidth(),
            labels = labels,
            selectedIndex = selectedIndex,
            onSelected = couiValueChange(onSelected),
            backdrop = backdrop,
            dark = CouiKitTheme.isDark,
            small = true,
        )
    }
}

/** 平面兜底：低版本包进同一条椭圆胶囊外框，对齐 48dp 命中区、Tab 语义与键盘触发。 */
@Composable
private fun CouiPlainFilterTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
) {
    val scheme = CouiKitTheme.colorScheme
    val dark = CouiKitTheme.isDark
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        // 视觉外框与触控行分离：避免外框高度限制内部 couiMinTouchTarget 撑到 48dp
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .clip(CouiCapsuleShape)
                    .background(scheme.container),
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val interactionSource = remember { MutableInteractionSource() }
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .couiSelectableTab(
                                selected = selected,
                                interactionSource = interactionSource,
                                onSelect = { onSelected(index) },
                            ).couiMinTouchTarget(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(28.dp)
                                .clip(CouiCapsuleShape)
                                .couiSpotlight(compact = true)
                                .background(if (selected) scheme.surface else Color.Transparent)
                                .couiButtonFeedback(dark = dark, interactionSource = interactionSource),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            kind = CouiTextKind.ItemSummary,
                            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 空态：coUI-Kit 未提供空列表组件，居中图标加一行说明。 */
@Composable
private fun CouiHistoryEmptyState(
    text: String,
    modifier: Modifier = Modifier,
) {
    val scheme = CouiKitTheme.colorScheme
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = AppIcons.History,
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = scheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = text,
            kind = CouiTextKind.ItemSummary,
            color = scheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}

/**
 * 单条记录卡片：coUI-Kit 无卡片组件，按 ColorOS 分组卡样式自绘，整卡点击看详情、长按删除。
 * 不用库 `layout.Item`：它不支持长按，会丢掉长按删除；卡片本身是单行富内容，也没有可拆的行与分隔线。
 */
@Composable
private fun CouiHistoryCard(
    item: TransferHistoryItem,
    onOpenDetail: () -> Unit,
    onLongPress: () -> Unit,
    onCopyText: (String) -> Unit,
) {
    val scheme = CouiKitTheme.colorScheme
    val errorColor = couiDangerColor()
    val shape = CouiPageDefaults.shape
    val latestOpenDetail by rememberUpdatedState(couiClick(onOpenDetail))
    val latestLongPress by rememberUpdatedState(onLongPress)
    val cardSource = remember { MutableInteractionSource() }

    val iconVector =
        when {
            item.isTextMessage -> AppIcons.Text
            item.isIncoming -> AppIcons.Receive
            else -> AppIcons.Send
        }
    val iconTint =
        when (item.status) {
            TransferStatus.Failed -> errorColor
            TransferStatus.Canceled -> scheme.onSurfaceVariant
            else -> scheme.accent
        }
    val statusLabel =
        when (item.status) {
            TransferStatus.Completed -> stringResource(R.string.status_completed)
            TransferStatus.Failed -> stringResource(R.string.status_failed)
            TransferStatus.Canceled -> stringResource(R.string.status_canceled)
            else -> stringResource(R.string.status_processing)
        }
    val statusColor =
        when (item.status) {
            TransferStatus.Failed -> errorColor
            TransferStatus.Canceled -> scheme.onSurfaceVariant
            else -> scheme.accent
        }
    val titleText =
        if (item.isIncoming) {
            stringResource(R.string.history_item_from, item.deviceAlias)
        } else {
            stringResource(R.string.history_item_to, item.deviceAlias)
        }
    val detailText =
        if (item.isTextMessage && !item.textContent.isNullOrEmpty()) {
            item.textContent
        } else if (item.fileNames.isNotEmpty()) {
            item.fileNames.joinToString(stringResource(R.string.enumeration_separator))
        } else {
            stringResource(R.string.history_files_count, item.fileCount)
        }
    val formattedTime = rememberUiTimeText("MM-dd HH:mm", item.timestamp)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .couiSpotlight()
                .background(scheme.card)
                .couiButtonFeedback(CouiKitTheme.isDark, cardSource)
                .combinedClickable(
                    interactionSource = cardSource,
                    indication = null,
                    role = Role.Button,
                    onLongClick = { latestLongPress() },
                    onClick = { latestOpenDetail() },
                ).padding(horizontal = CouiPageDefaults.rowPadding, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(scheme.container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconVector,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = iconTint,
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = titleText,
                    kind = CouiTextKind.ItemTitle,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusLabel,
                    kind = CouiTextKind.ItemSummary,
                    color = statusColor,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = detailText,
                kind = CouiTextKind.ItemSummary,
                color = scheme.onSurfaceVariant,
                maxLines = if (item.isTextMessage) 2 else 1,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "${item.deviceIp} · ${item.formattedSize} · $formattedTime",
                kind = CouiTextKind.GroupFooter,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }

        if (item.isTextMessage && !item.textContent.isNullOrEmpty()) {
            val textContent = item.textContent
            Spacer(modifier = Modifier.width(8.dp))
            val copySource = remember { MutableInteractionSource() }
            Box(
                modifier =
                    Modifier
                        .clickable(
                            interactionSource = copySource,
                            indication = null,
                            enabled = true,
                            role = Role.Button,
                            onClick = couiClick { onCopyText(textContent) },
                        ).couiMinTouchTarget(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .clip(CouiCapsuleShape)
                            .couiSpotlight(compact = true)
                            .background(scheme.container)
                            .couiButtonFeedback(CouiKitTheme.isDark, copySource)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.btn_copy),
                        kind = CouiTextKind.ItemSummary,
                        color = scheme.accent,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
