package org.localsend.miuix.ui.coui.dialog

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.CouiDialogActionStyle
import com.itos.coui.dialog.InputDialog
import org.localsend.miuix.ui.coui.component.couiClick

/**
 * 宿主持有 [TextFieldState]，输入、清空、计数和确认共用同一份文本。
 * 需要数字键盘或多行输入时使用 [CouiTextInputDialog]。
 */
@Composable
internal fun CouiInputDialog(
    show: Boolean,
    title: String,
    state: TextFieldState,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    confirmText: String,
    clearContentDescription: String,
    dismissText: String? = null,
    message: String? = null,
    placeholder: String? = null,
    counter: String? = null,
    counterIsError: Boolean = false,
    confirmEnabled: Boolean = true,
    autoFocus: Boolean = true,
) {
    InputDialog(
        state = state,
        onDismissRequest = onDismissRequest,
        confirmAction =
            CouiDialogAction(
                text = confirmText,
                onClick = couiClick(onConfirm),
                enabled = confirmEnabled,
                style = CouiDialogActionStyle.Primary,
            ),
        clearContentDescription = clearContentDescription,
        title = title,
        message = message,
        placeholder = placeholder,
        counter = counter,
        counterIsError = counterIsError,
        dismissAction =
            dismissText?.let { text ->
                CouiDialogAction(text = text, onClick = couiClick(onDismissRequest))
            },
        placement = rememberCouiDialogPlacement(),
        material = rememberCouiDialogMaterial(),
        autoFocus = autoFocus,
        visible = show,
    )
}
