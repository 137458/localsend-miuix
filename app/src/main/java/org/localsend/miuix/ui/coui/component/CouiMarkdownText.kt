package org.localsend.miuix.ui.coui.component

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.rememberCouiTextStyle
import com.itos.coui.theme.CouiTheme
import org.localsend.miuix.ui.component.MarkdownContent

@Composable
internal fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    baseFontSize: Int = 13,
) {
    val colors = CouiTheme.colorScheme
    MarkdownContent(
        markdown = markdown,
        modifier = modifier,
        baseFontSize = baseFontSize,
        accent = colors.accentOnSurface,
        divider = colors.outlineVariant,
        bodyStyle = rememberCouiTextStyle(CouiTextKind.ItemSummary).copy(color = colors.onSurface),
        headingStyle = { level ->
            rememberCouiTextStyle(if (level == 1) CouiTextKind.TopBar else CouiTextKind.ItemTitle)
        },
    ) { text, style ->
        // coUI Text 只接受 String，富文本需要保留链接与行内样式。
        BasicText(text = text, style = style)
    }
}
