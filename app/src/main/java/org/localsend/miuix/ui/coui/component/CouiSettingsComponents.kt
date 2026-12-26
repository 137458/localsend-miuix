package org.localsend.miuix.ui.coui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Item
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.itos.coui.switch.Switch
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowUpDown

// coUI-Kit 的 layout 包只提供 Group/Item/Divider/Footer 四个原语，没有 Preference 体系，
// 行内标题、说明与取值需要页面自己拼。这里把三种文本收敛成统一入口，
// 保证同一类信息在四张卡片里用同一字阶与同一颜色。

/** 行标题。字阶交给 coUI 主题下发，禁用态统一取库 `CouiPageDefaults.themeColors().disabled`。 */
@Composable
internal fun CouiRowTitle(
    text: String,
    enabled: Boolean = true,
) {
    val pageColors = CouiPageDefaults.themeColors()
    Text(
        text = text,
        kind = CouiTextKind.ItemTitle,
        color = if (enabled) pageColors.title else pageColors.disabled,
    )
}

/** 行说明。次要色表达从属关系，禁用态统一下沉到库 disabled 色。 */
@Composable
internal fun CouiRowSummary(
    text: String,
    enabled: Boolean = true,
) {
    val pageColors = CouiPageDefaults.themeColors()
    Text(
        text = text,
        kind = CouiTextKind.ItemSummary,
        color = if (enabled) pageColors.summary else pageColors.disabled,
    )
}

/** 行尾当前值。只读展示，点击语义归整行。 */
@Composable
internal fun CouiRowValue(
    text: String,
    enabled: Boolean = true,
) {
    val pageColors = CouiPageDefaults.themeColors()
    Text(
        text = text,
        kind = CouiTextKind.ItemValue,
        color = if (enabled) pageColors.summary else pageColors.disabled,
    )
}

/** 可空文案转成 Item 的 summary 插槽：空文案返回 null，行内不留说明占位。 */
private fun couiSummaryOrNull(
    text: String?,
    enabled: Boolean = true,
): (@Composable () -> Unit)? =
    text?.let { content ->
        { CouiRowSummary(text = content, enabled = enabled) }
    }

/** 可点击行：标题 + 可选说明，用于跳转类设置项。 */
@Composable
internal fun CouiArrowRow(
    title: String,
    onClick: () -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
) {
    Item(
        modifier = Modifier.couiSpotlight(enabled),
        title = { CouiRowTitle(title, enabled = enabled) },
        summary = couiSummaryOrNull(summary, enabled = enabled),
        enabled = enabled,
        onClick = couiClick(onClick),
    )
}

/**
 * 开关行：整行可切换，[Switch] 只呈现状态。
 *
 * 开关自身不接点击，否则一次点击会被行与开关各消费一次；但滑块拖动的提交目标是同一个业务
 * 回调，必须显式交给 onDragCheckedChange，否则拖到抬指不会写回，滑块会被宿主状态弹回。
 * Item 的 onClick 只表达点击语义，这里由行自己持有 toggleable 与按压反馈，故两者都手配。
 */
@Composable
internal fun CouiSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val change = couiSwitchChange(onCheckedChange)
    Item(
        modifier =
            Modifier
                .couiSpotlight(enabled)
                .couiButtonFeedback(
                    dark = CouiTheme.isDark,
                    interactionSource = interactionSource,
                    enabled = enabled,
                    list = true,
                ).toggleable(
                    value = checked,
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = change,
                ),
        title = { CouiRowTitle(title, enabled = enabled) },
        summary = couiSummaryOrNull(summary, enabled = enabled),
        enabled = enabled,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                onDragCheckedChange = change,
                hapticFeedbackEnabled = false,
                enabled = enabled,
            )
        },
    )
}

/**
 * 枚举选择行：点整行弹出 coUI 菜单，选中项打勾。
 *
 * [options] 的值与文案分开传，值参与相等判断，文案只是展示。
 */
@Composable
internal fun <T> CouiChoiceRow(
    title: String,
    value: String,
    options: List<Pair<T, String>>,
    current: T,
    onSelect: (T) -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
) {
    val anchor = rememberCouiMenuAnchor()
    val select = couiValueChange(onSelect)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .couiMenuAnchor(anchor),
    ) {
        Item(
            modifier =
                Modifier
                    .couiSpotlight(enabled)
                    .couiButtonFeedback(
                        dark = CouiTheme.isDark,
                        interactionSource = interactionSource,
                        enabled = enabled,
                        list = true,
                        hoverLocked = expanded,
                    ).clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = couiClick { anchor.open { expanded = true } },
                    ),
            title = { CouiRowTitle(title, enabled = enabled) },
            summary = couiSummaryOrNull(summary, enabled = enabled),
            trailing = {
                val pageColors = CouiPageDefaults.themeColors()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CouiRowValue(value, enabled = enabled)
                    Icon(
                        imageVector = MiuixIcons.Basic.ArrowUpDown,
                        contentDescription = null,
                        tint = if (enabled) pageColors.summary else pageColors.disabled,
                        modifier = Modifier.size(16.dp),
                    )
                }
            },
            enabled = enabled,
        )
        Menu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            anchor = anchor,
            headerText = title,
            items =
                options.map { (option, label) ->
                    CouiMenuItem(
                        value = option,
                        text = label,
                        selected = option == current,
                    )
                },
            onItemClick = { item ->
                expanded = false
                if (item.value != current) select(item.value)
            },
        )
    }
}
