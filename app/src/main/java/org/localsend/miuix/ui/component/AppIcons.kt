package org.localsend.miuix.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import org.localsend.miuix.model.DeviceType
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.ExpandMore2
import top.yukonga.miuix.kmp.icon.symbol.Favorites
import top.yukonga.miuix.kmp.icon.symbol.FavoritesFill
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.Music1
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.PadDevice
import top.yukonga.miuix.kmp.icon.symbol.Paste
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Recent
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Report
import top.yukonga.miuix.kmp.icon.symbol.SearchDevice
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Timer
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector

object AppIcons {
    val Home: ImageVector by lazy { MiuixIcons.Symbol.HomeScreen.toImageVector() }
    val HomeSelected: ImageVector by lazy { MiuixIcons.Symbol.HomeScreen.toImageVector(SymbolWeights.Demibold) }
    val History: ImageVector by lazy { MiuixIcons.Symbol.Recent.toImageVector() }
    val HistorySelected: ImageVector by lazy { MiuixIcons.Symbol.Recent.toImageVector(SymbolWeights.Demibold) }
    val Settings: ImageVector by lazy { MiuixIcons.Symbol.Settings.toImageVector() }
    val SettingsSelected: ImageVector by lazy { MiuixIcons.Symbol.Settings.toImageVector(SymbolWeights.Demibold) }
    val Send: ImageVector by lazy { MiuixIcons.Symbol.Send.toImageVector() }
    val Receive: ImageVector by lazy { MiuixIcons.Symbol.Download.toImageVector() }
    val Refresh: ImageVector by lazy { MiuixIcons.Symbol.Refresh.toImageVector() }
    val SearchDevice: ImageVector by lazy { MiuixIcons.Symbol.SearchDevice.toImageVector() }
    val Folder: ImageVector by lazy { MiuixIcons.Symbol.Folder.toImageVector() }
    val Text: ImageVector by lazy { MiuixIcons.Symbol.Notes.toImageVector() }
    val Edit: ImageVector by lazy { MiuixIcons.Symbol.Edit.toImageVector() }
    val Favorite: ImageVector by lazy { MiuixIcons.Symbol.FavoritesFill.toImageVector() }
    val FavoriteBorder: ImageVector by lazy { MiuixIcons.Symbol.Favorites.toImageVector() }
    val Check: ImageVector by lazy { MiuixIcons.Symbol.Ok.toImageVector() }
    val App: ImageVector by lazy { MiuixIcons.Symbol.GridView.toImageVector() }
    val Paste: ImageVector by lazy { MiuixIcons.Symbol.Paste.toImageVector() }
    val AddFolder: ImageVector by lazy { MiuixIcons.Symbol.AddFolder.toImageVector() }
    val Back: ImageVector by lazy { MiuixIcons.Symbol.Back.toImageVector() }
    val Previous: ImageVector by lazy { MiuixIcons.Symbol.ChevronBackward.toImageVector() }
    val Next: ImageVector by lazy { MiuixIcons.Symbol.ChevronForward.toImageVector() }
    val Close: ImageVector by lazy { MiuixIcons.Symbol.Close1.toImageVector() }
    val Copy: ImageVector by lazy { MiuixIcons.Symbol.Copy.toImageVector() }
    val Delete: ImageVector by lazy { MiuixIcons.Symbol.Delete.toImageVector() }
    val ExpandLess: ImageVector by lazy { MiuixIcons.Symbol.CollapseList.toImageVector() }
    val ExpandMore: ImageVector by lazy { MiuixIcons.Symbol.ExpandList.toImageVector() }
    val Image: ImageVector by lazy { MiuixIcons.Symbol.Image.toImageVector() }
    val Messages: ImageVector by lazy { MiuixIcons.Symbol.Messages.toImageVector() }
    val Play: ImageVector by lazy { MiuixIcons.Symbol.Play.toImageVector() }
    val Report: ImageVector by lazy { MiuixIcons.Symbol.Report.toImageVector() }
    val Timer: ImageVector by lazy { MiuixIcons.Symbol.Timer.toImageVector() }
    val ArrowUpDown: ImageVector by lazy { MiuixIcons.Symbol.ExpandMore2.toImageVector() }
    private val File: ImageVector by lazy { MiuixIcons.Symbol.File.toImageVector() }
    private val Music: ImageVector by lazy { MiuixIcons.Symbol.Music1.toImageVector() }
    private val Tablet: ImageVector by lazy { MiuixIcons.Symbol.PadDevice.toImageVector() }
    private val Computer: ImageVector by lazy { MiuixIcons.Symbol.Computer.toImageVector() }
    val Web: ImageVector = MiuixStyleIcons.Language

    fun getDeviceIcon(type: DeviceType): ImageVector =
        when (type) {
            DeviceType.mobile -> MiuixStyleIcons.Android
            DeviceType.tablet -> Tablet
            DeviceType.desktop -> Computer
            DeviceType.web -> MiuixStyleIcons.Language
            DeviceType.headless, DeviceType.server -> MiuixStyleIcons.Storage
        }

    /** 本机设备按真实屏幕形态显示：宽度 600dp 及以上视为平板，与对外宣称的设备类型设置解耦。 */
    @Composable
    fun localDeviceIcon(): ImageVector {
        val configuration = LocalConfiguration.current
        return if (configuration.screenWidthDp >= 600) Tablet else MiuixStyleIcons.Android
    }

    fun getFileIcon(
        mimeType: String,
        fileName: String,
    ): ImageVector {
        val lowerName = fileName.lowercase()
        val lowerMime = mimeType.lowercase()
        return when {
            // Android APK 安装包
            lowerMime == "application/vnd.android.package-archive" || lowerName.endsWith(".apk") || lowerName.endsWith(".xapk") || lowerName.endsWith(".apks") -> App

            // 图片类型
            lowerMime.startsWith("image/") ||
                lowerName.endsWith(".png") ||
                lowerName.endsWith(".jpg") ||
                lowerName.endsWith(".jpeg") ||
                lowerName.endsWith(".webp") ||
                lowerName.endsWith(".gif") ||
                lowerName.endsWith(".bmp") ||
                lowerName.endsWith(".heic") ||
                lowerName.endsWith(".svg") ||
                lowerName.endsWith(".ico") -> Image

            // 视频类型
            lowerMime.startsWith("video/") ||
                lowerName.endsWith(".mp4") ||
                lowerName.endsWith(".mkv") ||
                lowerName.endsWith(".mov") ||
                lowerName.endsWith(".avi") ||
                lowerName.endsWith(".flv") ||
                lowerName.endsWith(".wmv") ||
                lowerName.endsWith(".webm") ||
                lowerName.endsWith(".3gp") -> MiuixStyleIcons.Movie

            // 音频类型
            lowerMime.startsWith("audio/") ||
                lowerName.endsWith(".mp3") ||
                lowerName.endsWith(".flac") ||
                lowerName.endsWith(".wav") ||
                lowerName.endsWith(".m4a") ||
                lowerName.endsWith(".aac") ||
                lowerName.endsWith(".ogg") ||
                lowerName.endsWith(".wma") -> Music

            // 文件夹 / 目录
            lowerMime == "directory" || lowerMime == "folder" || lowerName.endsWith("/") || lowerName.contains("/") -> Folder

            // 压缩包归档
            lowerMime.contains("zip") ||
                lowerMime.contains("tar") ||
                lowerMime.contains("compressed") ||
                lowerMime.contains("7z") ||
                lowerMime.contains("rar") ||
                lowerName.endsWith(".zip") ||
                lowerName.endsWith(".rar") ||
                lowerName.endsWith(".7z") ||
                lowerName.endsWith(".tar") ||
                lowerName.endsWith(".gz") ||
                lowerName.endsWith(".bz2") ||
                lowerName.endsWith(".xz") -> MiuixStyleIcons.Archive

            // 文本与代码文档
            lowerMime.startsWith("text/") ||
                lowerMime == "application/json" ||
                lowerMime == "application/xml" ||
                lowerMime == "application/javascript" ||
                lowerMime == "application/x-sh" ||
                lowerName.endsWith(".txt") ||
                lowerName.endsWith(".md") ||
                lowerName.endsWith(".log") ||
                lowerName.endsWith(".json") ||
                lowerName.endsWith(".xml") ||
                lowerName.endsWith(".kt") ||
                lowerName.endsWith(".java") ||
                lowerName.endsWith(".py") ||
                lowerName.endsWith(".js") ||
                lowerName.endsWith(".ts") ||
                lowerName.endsWith(".html") ||
                lowerName.endsWith(".css") ||
                lowerName.endsWith(".c") ||
                lowerName.endsWith(".cpp") ||
                lowerName.endsWith(".h") ||
                lowerName.endsWith(".sh") ||
                lowerName.endsWith(".bat") ||
                lowerName.endsWith(".sql") -> Text

            // 通用文档类型
            else -> File
        }
    }
}
