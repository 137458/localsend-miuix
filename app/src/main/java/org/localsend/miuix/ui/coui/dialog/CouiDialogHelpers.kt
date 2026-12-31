package org.localsend.miuix.ui.coui.dialog

import android.os.Build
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.itos.coui.button.Button
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.chip.Chip
import com.itos.coui.chip.ChipTab
import com.itos.coui.chip.CouiChipDefaults
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.CouiDialogActionColors
import com.itos.coui.dialog.CouiDialogDefaults
import com.itos.coui.dialog.CouiDialogMaterial
import com.itos.coui.dialog.CouiDialogPlacement
import com.itos.coui.dialog.Dialog
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.shape.CouiShape
import com.itos.coui.sheet.BottomSheet
import com.itos.coui.sheet.CouiSheetButton
import com.itos.coui.sheet.CouiSheetDefaults
import com.itos.coui.sheet.rememberCouiSheetSurfaceBackdrop
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.textfield.UnderlinedTextField
import com.itos.coui.theme.CouiTheme
import org.localsend.miuix.ui.component.AppIcons
import org.localsend.miuix.ui.coui.component.CouiIconAction
import org.localsend.miuix.ui.coui.component.couiClick
import org.localsend.miuix.ui.coui.component.couiSelection
import org.localsend.miuix.ui.coui.component.couiSpotlight
import org.localsend.miuix.ui.coui.component.rememberCouiFloatingRendererOrNull
import org.localsend.miuix.ui.coui.theme.couiDangerColor

/**
 * 标记窗口根是否已挂入 `ProvideCouiMenuBackdrop`：库的 `LocalCouiMenuBackdrop` 为 `internal`，
 * 由根宿主在 `ProvideCouiMenuBackdrop` 作用域内将本标记置为 `true`，供弹窗安全判定玻璃材质。
 */
internal val LocalCouiWindowBackdropAvailable = staticCompositionLocalOf { false }

/**
 * 大屏居中、手机贴底：按 600dp 宽度阈值决定 coUI 弹窗停靠位置（与项目平板判定口径一致）。
 */
@Composable
internal fun rememberCouiDialogPlacement() = couiDialogPlacementForWidth(LocalConfiguration.current.screenWidthDp)

internal fun couiDialogPlacementForWidth(screenWidthDp: Int): CouiDialogPlacement =
    if (screenWidthDp >= 600) {
        CouiDialogPlacement.Center
    } else {
        CouiDialogPlacement.Bottom
    }

/**
 * 弹窗玻璃材质：仅在 API 33+ 且窗口根已挂入 `ProvideCouiMenuBackdrop` 时启用，
 * 避免违反 `CouiDialogWindow.kt` 对 `LocalCouiMenuBackdrop` 非空的前置检查导致崩溃。
 */
@Composable
internal fun rememberCouiDialogMaterial(): CouiDialogMaterial? {
    val dark = CouiTheme.isDark
    val hasBackdrop = LocalCouiWindowBackdropAvailable.current
    return if (CouiDialogDefaults.isMaterialSupported() && hasBackdrop) {
        CouiDialogDefaults.material(dark)
    } else {
        null
    }
}

/**
 * 底部面板玻璃材质：仅在 API 33+ 且窗口根已挂入 `ProvideCouiMenuBackdrop` 时启用，
 * 避免未挂载宿主源时触发库前置检查异常。
 */
@Composable
internal fun rememberCouiSheetMaterial(): CouiDialogMaterial? {
    val dark = CouiTheme.isDark
    val hasBackdrop = LocalCouiWindowBackdropAvailable.current
    return if (CouiDialogDefaults.isMaterialSupported() && hasBackdrop) {
        CouiSheetDefaults.material(dark)
    } else {
        null
    }
}

/**
 * 统一主操作与破坏性主操作配色，供全皮肤弹窗共用。
 */
@Composable
internal fun couiPrimaryActionColors(danger: Boolean = false): CouiDialogActionColors {
    val accent =
        if (danger) {
            CouiDialogDefaults.colors(CouiTheme.isDark).destructive
        } else {
            CouiTheme.colorScheme.accent
        }
    return CouiDialogDefaults.primaryActionColors(accent)
}

/**
 * coUI 内容弹窗通用骨架：统一承载可见性动画、贴底/居中放置策略、API 33+ 玻璃材质，
 * 以及与标题对齐的内容水平留白。
 */
@Composable
internal fun CouiContentDialog(
    show: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    confirmAction: CouiDialogAction,
    dismissAction: CouiDialogAction? = null,
    neutralAction: CouiDialogAction? = null,
    message: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        confirmAction = confirmAction.copy(onClick = couiClick(confirmAction.onClick)),
        title = title,
        message = message,
        dismissAction = dismissAction?.let { it.copy(onClick = couiClick(it.onClick)) },
        neutralAction = neutralAction?.let { it.copy(onClick = couiClick(it.onClick)) },
        placement = rememberCouiDialogPlacement(),
        material = rememberCouiDialogMaterial(),
        visible = show,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = CouiDialogDefaults.contentPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/**
 * coUI 底部面板通用骨架：桥接 [show]/[onDismissRequest] 与库 [BottomSheet] 的 `MutableState<Boolean>`，
 * 保持常驻组合以完整播放入退场动画，并统一居中标题、拖动条与 API 33+ 玻璃材质。
 */
@Composable
internal fun CouiBottomSheet(
    show: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    leadingButton: CouiSheetButton? = null,
    trailingButton: CouiSheetButton? = null,
    sheetHeight: Dp? = null,
    showDragHandle: Boolean = true,
    nestedScrollEnabled: Boolean = false,
    scrollableContent: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visible = remember { mutableStateOf(show) }
    visible.value = show
    BottomSheet(
        visible = visible,
        onDismissRequest = onDismissRequest,
        sheetHeight = sheetHeight,
        placement = rememberCouiDialogPlacement(),
        material = rememberCouiSheetMaterial(),
        showDragHandle = showDragHandle,
        nestedScrollEnabled = nestedScrollEnabled,
        scrollableContent = scrollableContent,
        leadingButton = leadingButton?.let { it.copy(onClick = couiClick(it.onClick)) },
        titleContent = {
            Text(
                text = title,
                kind = CouiTextKind.SheetTitle,
            )
        },
        trailingButton = trailingButton?.let { it.copy(onClick = couiClick(it.onClick)) },
        content = content,
    )
}

/** 自绘按钮共用按压、凝光与点击反馈；窗口返回和手势关闭不经过此入口。 */
@Composable
internal fun Modifier.couiDialogButton(
    enabled: Boolean = true,
    compact: Boolean = false,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return this
        .couiSpotlight(enabled = enabled, compact = compact)
        .couiButtonFeedback(CouiTheme.isDark, source, enabled = enabled, list = !compact)
        .clickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = couiClick(onClick),
        )
}

/** coUI 弹窗内分组卡片：在半透明或浅/深弹窗表面上以轻量容器底色区分层级。 */
@Composable
internal fun CouiDialogCard(
    modifier: Modifier = Modifier,
    contentPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cardColor =
        CouiTheme.colorScheme.onSurface.copy(
            alpha = if (CouiTheme.isDark) 0.08f else 0.045f,
        )
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(CouiShape(16.dp))
                .background(cardColor)
                .padding(contentPadding),
        content = content,
    )
}

/** coUI 弹窗内「标签 - 值」信息行。 */
@Composable
internal fun CouiDialogInfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = CouiTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            kind = CouiTextKind.ItemSummary,
            color = CouiTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            kind = CouiTextKind.ItemSummary,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 面板内单选标签从面板底图取样；普通弹窗没有独立的面板采样源。 */
@Composable
internal fun CouiSheetFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val renderer = rememberCouiFloatingRendererOrNull()
    if (Build.VERSION.SDK_INT >= 34 && renderer != null) {
        val accent = CouiTheme.colorScheme.accentOnSurface
        ChipTab(
            selected = selected,
            onClick = couiSelection(onClick),
            label = text,
            backdrop = rememberCouiSheetSurfaceBackdrop(),
            renderer = renderer,
            selectedColor = accent.copy(alpha = if (CouiTheme.isDark) 0.22f else 0.12f),
            selectedContentColor = accent,
        )
    } else {
        CouiDialogChip(text = text, selected = selected, onClick = onClick)
    }
}

/** 筛选与快速操作标签。只有筛选项向读屏服务声明选中态。 */
@Composable
internal fun CouiDialogChip(
    text: String,
    selected: Boolean? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaults = CouiChipDefaults.colors()
    val accent = CouiTheme.colorScheme.accentOnSurface
    Chip(
        modifier =
            modifier
                .semantics { if (selected != null) this.selected = selected }
                .clip(CouiCapsuleShape)
                .couiSpotlight(compact = true),
        onClick = if (selected == null) couiClick(onClick) else couiSelection(onClick),
        colors =
            if (selected == true) {
                defaults.copy(container = accent.copy(alpha = if (CouiTheme.isDark) 0.22f else 0.12f), content = accent)
            } else {
                defaults
            },
    ) {
        Text(text = text, kind = CouiTextKind.Chip)
    }
}

@Composable
internal fun CouiDialogTextButton(
    text: String,
    onClick: () -> Unit,
) {
    Button(
        modifier = Modifier.heightIn(min = 48.dp),
        style = CouiButtonStyle.Transparent,
        contentPadding = PaddingValues(horizontal = 8.dp),
        onClick = couiClick(onClick),
    ) {
        Text(text = text, kind = CouiTextKind.ItemValue, color = CouiTheme.colorScheme.accentOnSurface)
    }
}

/** 面板只采样库提供的底图，避免将按钮自身录入背景。 */
@Composable
internal fun CouiDialogPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
) {
    val colors =
        when {
            danger -> CouiButtonDefaults.secondaryColors().copy(content = couiDangerColor())
            primary -> CouiButtonDefaults.primaryColors()
            else -> CouiButtonDefaults.secondaryColors()
        }
    Button(
        modifier = modifier.heightIn(min = 48.dp),
        onClick = couiClick(onClick),
        backdrop = if (Build.VERSION.SDK_INT >= 34) rememberCouiSheetSurfaceBackdrop() else null,
        style = if (primary) CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
        colors = colors,
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) {
        Text(text = text, kind = CouiTextKind.Button)
    }
}

/** 使用库输入框承载数字键盘和多行输入。清空动作独立于键盘退格，避免逐字震动。 */
@Composable
internal fun CouiDialogTextField(
    value: String,
    onValueChange: (String) -> Unit,
    clearContentDescription: String,
    label: String? = null,
    placeholder: String? = null,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = 1,
    maxLength: Int? = null,
) {
    UnderlinedTextField(
        modifier = modifier.fillMaxWidth(),
        value = value,
        onValueChange = { next ->
            if (maxLength == null || next.length <= maxLength) {
                onValueChange(next)
            }
        },
        title = label,
        placeholder = placeholder,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        minLines = minLines,
        maxLines = maxLines,
        clearable = false,
        trailing =
            if (singleLine) {
                {
                    Box(Modifier.size(48.dp)) {
                        if (value.isNotEmpty()) {
                            CouiIconAction(
                                icon = AppIcons.Close,
                                contentDescription = clearContentDescription,
                                tint = CouiTheme.colorScheme.onSurfaceVariant,
                                onClick = { onValueChange("") },
                            )
                        }
                    }
                }
            } else {
                null
            },
    )
}
