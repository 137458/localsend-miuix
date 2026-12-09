package org.localsend.miuix.ui.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDisplayMode
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * HyperOS 非悬浮底栏：直接使用 Miuix 官方 [NavigationBar]。
 *
 * 全宽贴底、顶部分隔线、底部系统导航栏 inset 与左右安全区均由库组件自行处理，
 * 调用方不要再追加外边距或底部留白。
 */
@Composable
fun MiuixDockedNavigationBar(
    items: List<NavigationItem>,
    selectedIndex: Int,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    badge: (Int) -> (@Composable () -> Unit)? = { null },
) {
    NavigationBar(
        modifier = modifier.fillMaxWidth(),
        color = MiuixTheme.colorScheme.surface,
        showDivider = true,
        defaultWindowInsetsPadding = true,
        mode = NavigationBarDisplayMode.IconAndText,
    ) {
        items.forEachIndexed { index, item ->
            NavigationBarItem(
                selected = index == selectedIndex,
                onClick = { onItemClick(index) },
                icon = item.icon,
                label = item.label,
                badge = badge(index),
            )
        }
    }
}
