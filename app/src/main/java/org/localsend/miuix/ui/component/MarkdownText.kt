package org.localsend.miuix.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 官方 Miuix / HyperOS 规范 Markdown 富文本渲染器。
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    baseFontSize: Int = 13,
) {
    MarkdownContent(
        markdown = markdown,
        modifier = modifier,
        baseFontSize = baseFontSize,
        accent = MiuixTheme.colorScheme.primary,
        divider = MiuixTheme.colorScheme.dividerLine,
        bodyStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface),
        headingStyle = { level ->
            when (level) {
                1 -> MiuixTheme.textStyles.title3
                2 -> MiuixTheme.textStyles.title4
                else -> MiuixTheme.textStyles.body1
            }
        },
    ) { text, style ->
        Text(text = text, style = style, color = style.color)
    }
}

@Composable
internal fun MarkdownContent(
    markdown: String,
    modifier: Modifier,
    baseFontSize: Int,
    accent: Color,
    divider: Color,
    bodyStyle: TextStyle,
    headingStyle: @Composable (Int) -> TextStyle,
    renderText: @Composable (AnnotatedString, TextStyle) -> Unit,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val body = bodyStyle.copy(fontSize = baseFontSize.sp, lineHeight = (baseFontSize + 6).sp)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    Spacer(modifier = Modifier.height(4.dp))
                    renderText(
                        buildAnnotatedContent(block.text, accent),
                        headingStyle(block.level).copy(
                            color = accent,
                            fontWeight = FontWeight.Bold,
                            fontSize =
                                when (block.level) {
                                    1 -> (baseFontSize + 4).sp
                                    2 -> (baseFontSize + 2).sp
                                    else -> (baseFontSize + 1).sp
                                },
                        ),
                    )
                }

                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 1.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .padding(top = 6.dp, end = 8.dp)
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(accent),
                        )
                        renderText(buildAnnotatedContent(block.text, accent), body)
                    }
                }

                is MarkdownBlock.NumberedItem -> {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 1.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        renderText(
                            AnnotatedString("${block.number}. "),
                            body.copy(color = accent, fontWeight = FontWeight.Bold),
                        )
                        renderText(buildAnnotatedContent(block.text, accent), body)
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    renderText(buildAnnotatedContent(block.text, accent), body)
                }

                is MarkdownBlock.Divider -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .height(0.5.dp)
                                .background(divider.copy(alpha = 0.2f)),
                    )
                }
            }
        }
    }
}

private sealed interface MarkdownBlock {
    data class Heading(
        val level: Int,
        val text: String,
    ) : MarkdownBlock

    data class BulletItem(
        val text: String,
    ) : MarkdownBlock

    data class NumberedItem(
        val number: String,
        val text: String,
    ) : MarkdownBlock

    data class Paragraph(
        val text: String,
    ) : MarkdownBlock

    object Divider : MarkdownBlock
}

private fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.lines()
    val blocks = mutableListOf<MarkdownBlock>()

    for (rawLine in lines) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue

        when {
            line.startsWith("---") || line.startsWith("***") || line.startsWith("___") -> {
                blocks.add(MarkdownBlock.Divider)
            }
            line.startsWith("#### ") -> {
                blocks.add(MarkdownBlock.Heading(level = 4, text = line.removePrefix("#### ").trim()))
            }
            line.startsWith("### ") -> {
                blocks.add(MarkdownBlock.Heading(level = 3, text = line.removePrefix("### ").trim()))
            }
            line.startsWith("## ") -> {
                blocks.add(MarkdownBlock.Heading(level = 2, text = line.removePrefix("## ").trim()))
            }
            line.startsWith("# ") -> {
                blocks.add(MarkdownBlock.Heading(level = 1, text = line.removePrefix("# ").trim()))
            }
            line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ") -> {
                blocks.add(MarkdownBlock.BulletItem(text = line.substring(2).trim()))
            }
            line.matches(Regex("""^\d+\.\s+.*""")) -> {
                val num = line.substringBefore('.')
                val content = line.substringAfter('.').trim()
                blocks.add(MarkdownBlock.NumberedItem(number = num, text = content))
            }
            else -> {
                blocks.add(MarkdownBlock.Paragraph(text = line))
            }
        }
    }

    return blocks
}

private fun buildAnnotatedContent(
    rawText: String,
    linkColor: Color,
): AnnotatedString =
    buildAnnotatedString {
        parseNoteInline(rawText).forEach { segment ->
            when (segment) {
                is NoteSegment.Plain -> append(segment.text)
                is NoteSegment.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(segment.text) }
                is NoteSegment.Code ->
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                        ),
                    ) {
                        append(segment.text)
                    }
                is NoteSegment.Link ->
                    withLink(
                        LinkAnnotation.Url(
                            url = segment.url,
                            styles =
                                TextLinkStyles(
                                    style =
                                        SpanStyle(
                                            color = linkColor,
                                            textDecoration = TextDecoration.Underline,
                                        ),
                                ),
                        ),
                    ) {
                        append(segment.label)
                    }
            }
        }
    }
