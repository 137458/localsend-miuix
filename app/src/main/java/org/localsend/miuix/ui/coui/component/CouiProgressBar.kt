package org.localsend.miuix.ui.coui.component

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.itos.coui.progressbar.CouiConicProgressRenderer
import com.itos.coui.progressbar.ProgressBar
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.theme.CouiTheme

/** 库的锥光着色器依赖 Android 13，低版本保留静态进度和读屏语义。 */
@Composable
internal fun CouiProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
) {
    val scheme = CouiTheme.colorScheme
    val clamped = progress.coerceIn(0f, 1f)
    if (Build.VERSION.SDK_INT >= 33) {
        val renderer = remember { runCatching { CouiConicProgressRenderer() }.getOrNull() }
        ProgressBar(
            modifier = modifier.fillMaxWidth(),
            progress = clamped,
            playing = playing && clamped > 0f && clamped < 1f,
            showConicLight = renderer != null,
            renderer = renderer,
            thickness = 6.dp,
            color = scheme.accent,
        )
        return
    }
    Box(
        modifier =
            modifier
                .progressSemantics(clamped)
                .fillMaxWidth()
                .height(6.dp)
                .clip(CouiCapsuleShape)
                .background(scheme.onSurface.copy(alpha = if (CouiTheme.isDark) 0.12f else 0.08f)),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth(clamped)
                    .height(6.dp)
                    .clip(CouiCapsuleShape)
                    .background(scheme.accent),
        )
    }
}

/** 库进度条要求明确的进度值，等待对端、扫描或读取应用列表时保留不定进度。 */
@Composable
internal fun CouiIndeterminateProgressBar(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "coui_indeterminate_progress")
    val fraction by transition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.0f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = 1000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
        label = "coui_indeterminate_progress_offset",
    )
    val scheme = CouiTheme.colorScheme
    BoxWithConstraints(
        modifier =
            modifier
                .progressSemantics()
                .fillMaxWidth()
                .height(6.dp)
                .clip(CouiCapsuleShape)
                .background(scheme.onSurface.copy(alpha = if (CouiTheme.isDark) 0.12f else 0.08f)),
    ) {
        val barWidth = maxWidth * 0.35f
        Box(
            modifier =
                Modifier
                    .offset(x = maxWidth * fraction)
                    .width(barWidth)
                    .height(6.dp)
                    .clip(CouiCapsuleShape)
                    .background(scheme.accent),
        )
    }
}
