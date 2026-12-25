package org.localsend.miuix

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.ui.util.HistoryScrollPolicy

class HistoryScrollPolicyTest {
    @Test
    fun resetsToTopWhenEmptyListLoadsItems() {
        assertTrue(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = null,
                currentIds = listOf("h2", "h1"),
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
            ),
        )
    }

    @Test
    fun resetsToTopWhenNewItemPrependsAndAnchorsOldTop() {
        // 原首项 h2 从索引 0 被顶到索引 1（单条插入）
        assertTrue(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = "h2",
                currentIds = listOf("h3", "h2", "h1"),
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        // 布局阶段尚未把锚点从 0 推到 1 时，仍应判定为需要归位，避免竞态漏重置
        assertTrue(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = "h2",
                currentIds = listOf("h3", "h2", "h1"),
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        // 原首项 h2 从索引 0 被顶到索引 2（连续两条插入）
        assertTrue(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = "h2",
                currentIds = listOf("h4", "h3", "h2", "h1"),
                firstVisibleItemIndex = 2,
                firstVisibleItemScrollOffset = 0,
            ),
        )
    }

    @Test
    fun doesNotInterruptUserScrolledDownWhenNewItemPrepends() {
        // 用户正在浏览更早记录（索引 4），不抢滚动位置
        assertFalse(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = "h2",
                currentIds = listOf("h3", "h2", "h1", "h0", "hm1", "hm2"),
                firstVisibleItemIndex = 4,
                firstVisibleItemScrollOffset = 120,
            ),
        )
        // 即使刚好停在原首项但已经向下产生偏移，也不强行跳回
        assertFalse(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = "h2",
                currentIds = listOf("h3", "h2", "h1"),
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 24,
            ),
        )
    }

    @Test
    fun resetsToTopWhenInactiveAndTopItemChanges() {
        // 页面处于后台保活（HorizontalPager），新记录插入后提前归位
        assertTrue(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = false,
                previousTopId = "h2",
                currentIds = listOf("h3", "h2", "h1"),
                firstVisibleItemIndex = 5,
                firstVisibleItemScrollOffset = 80,
            ),
        )
    }

    @Test
    fun doesNotResetWhenClearedOrTopUnchangedOrTopDeleted() {
        assertFalse(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = "h2",
                currentIds = emptyList(),
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        assertFalse(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = false,
                previousTopId = "h2",
                currentIds = listOf("h2", "h0"),
                firstVisibleItemIndex = 3,
                firstVisibleItemScrollOffset = 40,
            ),
        )
        // 顶部记录被删除（h3 不在新列表中）
        assertFalse(
            HistoryScrollPolicy.shouldResetToTop(
                isActive = true,
                previousTopId = "h3",
                currentIds = listOf("h2", "h1"),
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 0,
            ),
        )
    }
}
