package org.localsend.miuix.ui.component

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import org.localsend.miuix.model.TransferHistoryItem
import org.localsend.miuix.ui.util.HistoryScrollPolicy

/**
 * 传输历史列表顶部归位副作用（双皮肤共用）：
 * - 离开页面（HorizontalPager 保活）后在屏外复位列表与顶栏展开态；
 * - 切换筛选标签时立即复位列表与顶栏；
 * - 数据变更时等待当前帧布局完成后再按 [HistoryScrollPolicy] 判定，消除与 LazyColumn 锚点更新的时序竞争。
 */
@Composable
fun HistoryScrollResetEffect(
    isActive: Boolean,
    selectedFilterIndex: Int,
    filteredHistory: List<TransferHistoryItem>,
    listState: LazyListState,
    onResetTopBar: () -> Unit,
) {
    val currentIds = remember(filteredHistory) { filteredHistory.map { it.id } }
    val currentIsActive by rememberUpdatedState(isActive)
    val currentOnResetTopBar by rememberUpdatedState(onResetTopBar)
    var previousTopId by rememberSaveable { mutableStateOf<String?>(null) }
    var previousFilterIndex by rememberSaveable { mutableIntStateOf(selectedFilterIndex) }

    suspend fun resetToTop(resetTopBar: Boolean) {
        listState.scrollToItem(0)
        if (resetTopBar) {
            currentOnResetTopBar()
        }
    }

    LaunchedEffect(isActive) {
        if (!isActive) {
            resetToTop(resetTopBar = true)
        }
    }

    LaunchedEffect(selectedFilterIndex, currentIds) {
        val filterChanged = previousFilterIndex != selectedFilterIndex
        previousFilterIndex = selectedFilterIndex
        if (filterChanged) {
            resetToTop(resetTopBar = true)
            previousTopId = currentIds.firstOrNull()
            return@LaunchedEffect
        }
        // 等待当前帧 measure/layout 完成，避免在 LazyColumn 更新锚点前误读旧的 firstVisibleItemIndex
        withFrameNanos { }
        val shouldReset =
            HistoryScrollPolicy.shouldResetToTop(
                isActive = currentIsActive,
                previousTopId = previousTopId,
                currentIds = currentIds,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
            )
        previousTopId = currentIds.firstOrNull()
        if (shouldReset) {
            // 前台头部新增触发归位时用户已在顶部，无需重建/强置顶栏状态，避免打断嵌套滚动
            resetToTop(resetTopBar = !currentIsActive)
        }
    }
}
