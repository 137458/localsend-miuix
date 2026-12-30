package org.localsend.miuix.ui.coui.component

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.itos.coui.icon.Icon
import com.itos.coui.theme.CouiTheme
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.ui.component.FileThumbnailContent as SharedFileThumbnailContent

@Composable
internal fun FileThumbnail(
    file: FileItem,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
) {
    FileThumbnailContent(
        name = file.name,
        mimeType = file.mimeType,
        uri = file.uri,
        path = file.path,
        isTextMessage = file.isTextMessage,
        stateKey = file.id,
        modifier = modifier,
        size = size,
    )
}

@Composable
internal fun FileThumbnailContent(
    name: String,
    mimeType: String,
    uri: Uri?,
    path: String?,
    isTextMessage: Boolean,
    stateKey: Any?,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
) {
    SharedFileThumbnailContent(
        name = name,
        mimeType = mimeType,
        uri = uri,
        path = path,
        isTextMessage = isTextMessage,
        stateKey = stateKey,
        modifier = modifier,
        size = size,
        accent = CouiTheme.colorScheme.accentOnSurface,
    ) { icon, description, tint, iconModifier ->
        Icon(imageVector = icon, contentDescription = description, tint = tint, modifier = iconModifier)
    }
}
