package org.localsend.miuix.ui.coui.component

import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalView
import com.itos.coui.effect.SpotlightPreset
import com.itos.coui.effect.rememberCouiSpotlight
import com.itos.coui.input.CouiHapticFeedback
import com.itos.coui.input.performCouiHapticFeedback
import com.itos.coui.theme.CouiTheme

/** 只在操作提交时触发，保留系统的触感设置，滚动取消和状态回填均不震动。 */
@Composable
internal fun couiClick(onClick: () -> Unit): () -> Unit {
    val view = LocalView.current
    return {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        onClick()
    }
}

@Composable
internal fun couiSelection(onSelect: () -> Unit): () -> Unit {
    val view = LocalView.current
    return {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onSelect()
    }
}

@Composable
internal fun <T> couiValueChange(onChange: (T) -> Unit): (T) -> Unit {
    val view = LocalView.current
    return { value ->
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onChange(value)
    }
}

@Composable
internal fun couiSwitchChange(onChange: (Boolean) -> Unit): (Boolean) -> Unit {
    val view = LocalView.current
    return { checked ->
        if (!view.performCouiHapticFeedback(CouiHapticFeedback.Switch)) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        onChange(checked)
    }
}

/** 只给没有内置跟手光的控件叠加前景，父容器接管滚动后立即熄灭。 */
@Composable
internal fun Modifier.couiSpotlight(
    enabled: Boolean = true,
    compact: Boolean = false,
): Modifier {
    if (!enabled) return this
    val (input, light) =
        rememberCouiSpotlight(
            interactive = true,
            preset = if (compact) SpotlightPreset.OpaqueSmall2 else SpotlightPreset.OpaqueMedium2,
            dark = CouiTheme.isDark,
            cancelOnConsumedMove = true,
        )
    val target = then(input)
    return if (light == null) {
        target
    } else {
        target.drawWithContent {
            drawContent()
            // 库通过 Canvas.drawPaint 绘制，未单独裁剪的列表行也要限制在自身边界内。
            clipRect { light() }
        }
    }
}
