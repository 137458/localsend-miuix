package org.localsend.miuix.ui.coui.component

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.effect.couiGlassPanel
import com.itos.coui.icon.Icon
import com.itos.coui.layout.Divider
import com.itos.coui.navigation.CouiNavigationItem
import com.itos.coui.navigation.NavigationBar
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.shape.CouiShape
import com.itos.coui.theme.CouiTheme

/** 库浮动底栏的系统门槛：材质依赖 Android 14（API 34）新增的 Mesh 绘制 API。 */
private const val COUI_FLOATING_NAV_BAR_MIN_SDK = 34

internal fun shouldUseCouiFloatingNavigationBar(sdkInt: Int): Boolean = sdkInt >= COUI_FLOATING_NAV_BAR_MIN_SDK

@ChecksSdkIntAtLeast(api = COUI_FLOATING_NAV_BAR_MIN_SDK)
private fun isCouiFloatingNavigationBarSupported(): Boolean = shouldUseCouiFloatingNavigationBar(Build.VERSION.SDK_INT)

/** 每个玻璃节点独立持有渲染器。只有带附件槽的悬浮底栏需要多主体渲染。 */
@Composable
internal fun rememberCouiFloatingRendererOrNull(standalone: Boolean = true): CouiFloatingRenderer? {
    if (!isCouiFloatingNavigationBarSupported()) return null
    return remember(standalone) {
        runCatching {
            if (standalone) CouiFloatingRenderer.standalone() else CouiFloatingRenderer()
        }.getOrNull()
    }
}

/**
 * ColorOS 皮肤底栏（形态 A）：Android 14 及以上用 coUI-Kit 原厂浮动材质底栏，
 * Android 12–13 退回同形制平面胶囊，保证皮肤在 minSdk 31 上形态、无障碍与键盘导航一致。
 *
 * 库 [NavigationBar] 没有角标槽位，待接收提示统一由各页面顶栏图标承担。
 */
@Composable
internal fun CouiSkinNavigationBar(
    items: List<CouiNavigationItem>,
    pagerState: PagerState,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val renderer = rememberCouiFloatingRendererOrNull(standalone = false)
    if (isCouiFloatingNavigationBarSupported() && renderer != null) {
        CouiLibraryNavigationBar(
            items = items,
            pagerState = pagerState,
            onSelect = onSelect,
            renderer = renderer,
            modifier = modifier,
        )
    } else {
        CouiPlainNavigationBar(
            items = items,
            selectedIndex = pagerState.currentPage,
            onSelect = onSelect,
            modifier = modifier,
        )
    }
}

/** 原厂浮动底栏：先判版本再进库分支，@RequiresApi 守卫必须是 SDK_INT 比较，否则 Lint 报 CallRequiresApi。 */
@RequiresApi(COUI_FLOATING_NAV_BAR_MIN_SDK)
@Composable
private fun CouiLibraryNavigationBar(
    items: List<CouiNavigationItem>,
    pagerState: PagerState,
    onSelect: (Int) -> Unit,
    renderer: CouiFloatingRenderer,
    modifier: Modifier = Modifier,
) {
    val select = couiValueChange(onSelect)
    NavigationBar(
        modifier = modifier,
        renderer = renderer,
        items = items,
        selectedIndex = pagerState.currentPage,
        showSelectionIndicator = true,
        pagerState = pagerState,
        dark = CouiTheme.isDark,
        hapticFeedbackEnabled = false,
        onSelection = { if (it != pagerState.currentPage) select(it) },
    )
}

/** 平面兜底：56dp CouiCapsuleShape 胶囊 + 图标与 10sp 标签 + 完整 Tab 语义与键盘切换。 */
@Composable
private fun CouiPlainNavigationBar(
    items: List<CouiNavigationItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = CouiTheme.colorScheme
    val dark = CouiTheme.isDark
    val tint = if (dark) Color.White else Color.Black
    val selectedColor = tint.copy(alpha = 230f / 255f)
    val unselectedColor = tint.copy(alpha = 184f / 255f)
    val maxWidth = 24.dp + 70.dp * items.size + 8.dp * (items.size - 1)

    // 纵向底部安全区已由 App.kt 外层 bottomBar 统一承担，这里仅补充横向安全区，避免低版本双重留白。
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier =
                Modifier
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(CouiCapsuleShape)
                    .background(scheme.container)
                    .selectableGroup()
                    .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, item ->
                val isSelected = index == selectedIndex
                val contentColor = if (isSelected) selectedColor else unselectedColor
                val interactionSource = remember { MutableInteractionSource() }
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(CouiCapsuleShape)
                            .couiSpotlight(compact = true)
                            .background(if (isSelected) tint.copy(alpha = 0.12f) else Color.Transparent)
                            .couiButtonFeedback(dark = dark, interactionSource = interactionSource)
                            .couiSelectableTab(
                                selected = isSelected,
                                interactionSource = interactionSource,
                                onSelect = { onSelect(index) },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    CouiNavigationTabContent(
                        item = item,
                        selected = isSelected,
                        contentColor = contentColor,
                        modifier = Modifier.fillMaxSize().padding(top = 4.dp),
                        verticalArrangement = Arrangement.Top,
                    )
                }
            }
        }
    }
}

/** 非悬浮底栏从正文采样，玻璃延伸至系统安全区，低版本保留不透明底色。 */
@Composable
internal fun CouiDockedNavigationBar(
    items: List<CouiNavigationItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = CouiTheme.colorScheme
    val dark = CouiTheme.isDark
    val selectedColor = scheme.accentOnSurface
    val unselectedColor = scheme.onSurfaceVariant
    val renderer = rememberCouiFloatingRendererOrNull()
    val surface =
        if (isCouiFloatingNavigationBarSupported() && renderer != null) {
            Modifier.couiGlassPanel(renderer = renderer, shape = CouiShape(0.dp))
        } else {
            Modifier.background(scheme.surface)
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .then(surface)
                .windowInsetsPadding(
                    WindowInsets.navigationBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                ),
    ) {
        Divider()
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, item ->
                val isSelected = index == selectedIndex
                val contentColor = if (isSelected) selectedColor else unselectedColor
                val interactionSource = remember { MutableInteractionSource() }
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .couiSpotlight()
                            .couiButtonFeedback(dark = dark, interactionSource = interactionSource)
                            .couiSelectableTab(
                                selected = isSelected,
                                interactionSource = interactionSource,
                                onSelect = { onSelect(index) },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    CouiNavigationTabContent(
                        item = item,
                        selected = isSelected,
                        contentColor = contentColor,
                    )
                }
            }
        }
    }
}

/** 平面浮动回退底栏与非悬浮底栏共用的 Tab 图标和标签渲染。 */
@Composable
private fun CouiNavigationTabContent(
    item: CouiNavigationItem,
    selected: Boolean,
    contentColor: Color,
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Center,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = verticalArrangement,
    ) {
        Icon(
            imageVector = if (selected) item.selectedIcon else item.icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(24.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        BasicText(
            text = item.title,
            style =
                TextStyle(
                    color = contentColor,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
