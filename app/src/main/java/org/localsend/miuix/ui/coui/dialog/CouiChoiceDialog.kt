package org.localsend.miuix.ui.coui.dialog

import androidx.compose.runtime.Composable
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.CouiSingleChoiceItem
import com.itos.coui.dialog.SingleChoiceDialog
import org.localsend.miuix.ui.coui.component.couiClick
import org.localsend.miuix.ui.coui.component.couiValueChange

/**
 * coUI 单选列表弹窗：直接委托给库 `0.0.1-alpha17+` 提供的 [SingleChoiceDialog]。
 *
 * 标题与底部关闭按钮固定，选项列表独立滚动；行点击只回调 [onSelect]，是否关闭窗口由宿主决定。
 */
@Composable
internal fun CouiChoiceDialog(
    show: Boolean,
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismissRequest: () -> Unit,
    closeText: String,
) {
    if (options.isEmpty()) return
    SingleChoiceDialog(
        visible = show,
        title = title,
        items = options.mapIndexed { index, option -> CouiSingleChoiceItem(value = index, text = option) },
        selectedValue = selectedIndex.takeIf { it in options.indices },
        onItemSelected = couiValueChange(onSelect),
        onDismissRequest = onDismissRequest,
        actionRows = listOf(listOf(CouiDialogAction(text = closeText, onClick = couiClick(onDismissRequest)))),
        placement = rememberCouiDialogPlacement(),
        material = rememberCouiDialogMaterial(),
    )
}
