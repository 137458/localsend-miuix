package org.localsend.miuix.ui.util

/**
 * 传输历史列表的顶部锚点判定策略（无 Android 依赖，供单测直接覆盖）。
 */
object HistoryScrollPolicy {
    /**
     * 判定列表数据变化后是否需要显式回到顶部。
     *
     * @param isActive 当前是否停留在传输历史页。
     * @param previousTopId 变化前的列表首项 ID；列表此前为空或首次载入时为 `null`。
     * @param currentIds 变化后的列表 ID 序列（按时间倒序）。
     * @param firstVisibleItemIndex 当前 `LazyListState.firstVisibleItemIndex`。
     * @param firstVisibleItemScrollOffset 当前 `LazyListState.firstVisibleItemScrollOffset`。
     */
    fun shouldResetToTop(
        isActive: Boolean,
        previousTopId: String?,
        currentIds: List<String>,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
    ): Boolean {
        val currentTopId = currentIds.firstOrNull() ?: return false
        if (previousTopId == null) return true
        if (currentTopId == previousTopId) return false
        if (!isActive) return true
        val shiftedIndex = currentIds.indexOf(previousTopId)
        return shiftedIndex > 0 &&
            (firstVisibleItemIndex == 0 || firstVisibleItemIndex == shiftedIndex) &&
            firstVisibleItemScrollOffset == 0
    }
}
