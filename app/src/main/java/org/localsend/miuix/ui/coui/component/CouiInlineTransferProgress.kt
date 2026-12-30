package org.localsend.miuix.ui.coui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.itos.coui.icon.Icon
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Item
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import org.localsend.miuix.R
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.TransferSession
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.ui.component.AppIcons
import org.localsend.miuix.ui.component.fileIntegrityNote
import org.localsend.miuix.ui.component.inlineFileStatus
import org.localsend.miuix.ui.component.inlineTextStatus
import org.localsend.miuix.ui.component.remainingTimeLabel
import org.localsend.miuix.ui.coui.dialog.CouiFilePreviewDialog
import org.localsend.miuix.ui.coui.theme.couiDangerColor

@Composable
internal fun CouiInlineTransferProgress(
    session: TransferSession,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    onAccept: (() -> Unit)? = null,
) {
    val scheme = CouiTheme.colorScheme
    val waiting = session.status == TransferStatus.WaitingApproval
    val running = session.status == TransferStatus.InProgress
    val failed = session.status == TransferStatus.Failed || session.isPartialFailure
    val iconTint =
        when {
            failed -> couiDangerColor()
            waiting || running || session.status == TransferStatus.Completed -> scheme.accentOnSurface
            else -> scheme.onSurfaceVariant
        }
    val statusColor =
        when {
            failed -> couiDangerColor()
            waiting || session.status == TransferStatus.Completed -> scheme.accentOnSurface
            running -> scheme.onSurface
            else -> scheme.onSurfaceVariant
        }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Divider(startIndent = 0.dp, endIndent = 0.dp)
        Item(
            contentPadding = PaddingValues(0.dp),
            iconSize = 18.dp,
            icon = {
                Icon(
                    imageVector =
                        when {
                            failed -> AppIcons.Report
                            session.isTextMessage -> AppIcons.Text
                            waiting -> AppIcons.Timer
                            session.status == TransferStatus.Completed -> AppIcons.Check
                            session.status == TransferStatus.Canceled -> AppIcons.Close
                            session.isIncoming -> AppIcons.Receive
                            else -> AppIcons.Send
                        },
                    contentDescription = null,
                    tint = iconTint,
                )
            },
            trailing = {
                if (waiting && session.isIncoming && !session.isTextMessage && onAccept != null) {
                    CouiIconAction(AppIcons.Check, stringResource(R.string.btn_accept), scheme.accentOnSurface, onAccept)
                }
                if (waiting || running) {
                    CouiIconAction(AppIcons.Close, stringResource(R.string.action_cancel_transfer), scheme.onSurfaceVariant, onCancel)
                }
            },
        ) {
            Text(
                text = if (session.isTextMessage) inlineTextStatus(session) else inlineFileStatus(session),
                kind = CouiTextKind.ItemSummary,
                color = statusColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (waiting || (session.isTextMessage && running)) {
            CouiIndeterminateProgressBar()
        } else if (!session.isTextMessage) {
            CouiTransferBar(if (session.status == TransferStatus.Completed) 1f else session.progress, playing = running)
        }
        if (session.isTextMessage) {
            Text(
                modifier = Modifier.fillMaxWidth().background(scheme.container, CouiShape(8.dp)).padding(10.dp),
                text = session.singleTextMessageContent ?: stringResource(R.string.send_type_text_message),
                kind = CouiTextKind.ItemSummary,
                color = scheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Text(
                text = "${session.formattedTransferredSize} / ${session.formattedTotalSize} (${session.progressPercent}%)",
                kind = CouiTextKind.ItemSummary,
                color = scheme.onSurfaceVariant,
            )
            if (running) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = session.formattedSpeed, kind = CouiTextKind.ItemSummary, color = scheme.accentOnSurface)
                    Text(text = remainingTimeLabel(session), kind = CouiTextKind.ItemSummary, color = scheme.onSurfaceVariant)
                }
            }
            if (session.files.isNotEmpty()) key(session.sessionId) { CouiSessionFiles(session.files) }
        }
    }
}

@Composable
private fun CouiTransferBar(
    progress: Float,
    playing: Boolean = true,
) {
    val animated by animateFloatAsState(progress, tween(80, easing = LinearEasing), label = "TransferProgress")
    CouiProgressBar(progress = animated, playing = playing)
}

@Composable
private fun CouiSessionFiles(files: List<FileItem>) {
    var expanded by remember { mutableStateOf(false) }
    var preview by remember { mutableIntStateOf(-1) }
    val scheme = CouiTheme.colorScheme
    Item(
        modifier = Modifier.clip(CouiShape(8.dp)).couiSpotlight(),
        contentPadding = PaddingValues(horizontal = 4.dp),
        onClick = couiClick { expanded = !expanded },
        trailing = {
            Icon(
                imageVector = if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                contentDescription = stringResource(if (expanded) R.string.action_collapse else R.string.action_expand),
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        },
    ) {
        Text(
            text = stringResource(R.string.session_file_list_title, files.count { it.status == TransferStatus.Completed }, files.size),
            kind = CouiTextKind.ItemSummary,
            color = scheme.onSurfaceVariant,
        )
    }
    AnimatedVisibility(visible = expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            files.forEachIndexed { index, file ->
                key(file.id) { CouiTransferFile(file) { preview = index } }
            }
        }
    }
    CouiFilePreviewDialog(
        files = files,
        show = preview in files.indices,
        initialIndex = preview.coerceAtLeast(0),
        onDismissRequest = { preview = -1 },
    )
}

@Composable
private fun CouiTransferFile(
    file: FileItem,
    onPreview: () -> Unit,
) {
    val scheme = CouiTheme.colorScheme
    val status = file.status
    val failed = status == TransferStatus.Failed
    val running = status == TransferStatus.InProgress
    Item(
        modifier = Modifier.clip(CouiShape(8.dp)).background(scheme.container).couiSpotlight(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        icon = { FileThumbnail(file = file, size = 32.dp) },
        iconSize = 32.dp,
        onClick = couiClick(onPreview),
        trailing = {
            if (running) {
                Text(text = "${(file.progress * 100).toInt()}%", kind = CouiTextKind.ItemSummary, color = scheme.accentOnSurface)
            } else {
                val (icon, label) =
                    when (status) {
                        TransferStatus.Failed -> AppIcons.Report to R.string.status_failed
                        TransferStatus.Completed -> AppIcons.Check to R.string.status_completed
                        TransferStatus.Canceled -> AppIcons.Close to R.string.status_canceled
                        else -> AppIcons.Timer to R.string.status_waiting
                    }
                Icon(
                    modifier = Modifier.size(18.dp),
                    imageVector = icon,
                    contentDescription = stringResource(label),
                    tint =
                        when (status) {
                            TransferStatus.Failed -> couiDangerColor()
                            TransferStatus.Completed -> scheme.accentOnSurface
                            else -> scheme.onSurfaceVariant
                        },
                )
            }
        },
        summary = {
            Text(
                text = "${FileItem.formatFileSize(file.bytesTransferred)} / ${file.formattedSize}",
                kind = CouiTextKind.ItemSummary,
                color = scheme.onSurfaceVariant,
            )
            if (running) {
                if (file.speed > 0) {
                    Text(text = FileItem.formatSpeed(file.speed), kind = CouiTextKind.ItemSummary, color = scheme.accentOnSurface)
                }
                CouiTransferBar(file.progress)
            }
            fileIntegrityNote(file)?.let {
                Text(text = it, kind = CouiTextKind.ItemSummary, color = if (failed) couiDangerColor() else scheme.onSurfaceVariant)
            }
        },
    ) {
        Text(
            text = if (file.isTextMessage) stringResource(R.string.send_type_text_message) else file.name,
            kind = CouiTextKind.ItemTitle,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
