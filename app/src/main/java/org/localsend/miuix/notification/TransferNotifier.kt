package org.localsend.miuix.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import org.localsend.miuix.R
import org.localsend.miuix.model.TransferSession
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.ui.MainActivity
import org.localsend.miuix.util.InstallHelper
import org.localsend.miuix.util.InstallSource
import org.localsend.miuix.util.OpenableFile
import org.localsend.miuix.util.pickOpenableFile
import java.io.File

/**
 * 传输通知管理器。用于在后台或快速保存自动接收时，向用户提示传输进度与结果，
 * 并接入 HyperOS 焦点通知与原生 Android 16+ Live Updates 胶囊显示。
 */
object TransferNotifier {
    private const val TAG = "TransferNotifier"

    // Channel lock-screen visibility is immutable after creation, so privacy changes require new IDs.
    const val CHANNEL_RECEIVE = "localsend_receive_v2"
    const val CHANNEL_RECEIVE_REQUEST = "localsend_receive_request_v3"
    const val CHANNEL_SEND = "localsend_send_v2"
    const val CHANNEL_SERVICE = "localsend_service"
    const val CHANNEL_LIVE = "localsend_live_channel_v2"

    private val LEGACY_CHANNEL_IDS =
        listOf(
            "localsend_live_channel",
            "localsend_receive",
            "localsend_receive_request",
            "localsend_receive_request_v2",
            "localsend_send",
        )

    /** Android 16+ (API 36+) 的「允许提升型通知」权限页（Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS）。 */
    private const val ACTION_NOTIFICATION_PROMOTION_SETTINGS = "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

    const val NOTIF_ID_FOREGROUND_SERVICE = 1001
    private const val NOTIF_ID_RECEIVE_BASE = 500_000_000
    private const val NOTIF_ID_SEND_BASE = 800_000_000
    private const val NOTIF_ID_SUFFIX_MASK = 0x0FFFFFFF

    /** 接收请求提醒的震动节奏：立即短震，间隔 150ms 再震一次。 */
    private val RECEIVE_REQUEST_VIBRATION = longArrayOf(0L, 200L, 150L, 200L)

    @Volatile
    private var allowed = false

    /** 创建通知渠道，并确认通知权限。 */
    fun ensure(context: Context) =
        synchronized(this) {
            createChannel(context)
            allowed = isNotificationsEnabled(context)
        }

    private fun createChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val liveChannel =
            NotificationChannel(
                CHANNEL_LIVE,
                context.getString(R.string.notif_channel_live_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_channel_live_desc)
                lockscreenVisibility = LiveUpdatesCompat.LOCKSCREEN_VISIBILITY
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        val receiveChannel =
            NotificationChannel(
                CHANNEL_RECEIVE,
                context.getString(R.string.notif_channel_receive_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notif_channel_receive_desc)
                lockscreenVisibility = LiveUpdatesCompat.LOCKSCREEN_VISIBILITY
                setShowBadge(false)
            }
        // 接收请求需要用户及时处理（60 秒内不响应即视为拒绝），必须高优先级提醒而非静默通知。
        // 提示音与震动在这里显式声明：渠道属性只在创建时生效，所以新版渠道换了 ID，
        // 老安装升级后也能拿到带声音与震动的默认配置。
        val receiveRequestChannel =
            NotificationChannel(
                CHANNEL_RECEIVE_REQUEST,
                context.getString(R.string.notif_channel_receive_request_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_channel_receive_request_desc)
                lockscreenVisibility = LiveUpdatesCompat.LOCKSCREEN_VISIBILITY
                setShowBadge(true)
                enableVibration(true)
                vibrationPattern = RECEIVE_REQUEST_VIBRATION
                enableLights(true)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
            }
        val sendChannel =
            NotificationChannel(
                CHANNEL_SEND,
                context.getString(R.string.notif_channel_send_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notif_channel_send_desc)
                lockscreenVisibility = LiveUpdatesCompat.LOCKSCREEN_VISIBILITY
                setShowBadge(false)
            }
        val serviceChannel =
            NotificationChannel(
                CHANNEL_SERVICE,
                context.getString(R.string.notif_channel_service_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notif_channel_service_desc)
                setShowBadge(false)
            }
        nm.createNotificationChannel(liveChannel)
        nm.createNotificationChannel(receiveChannel)
        nm.createNotificationChannel(receiveRequestChannel)
        nm.createNotificationChannel(sendChannel)
        nm.createNotificationChannel(serviceChannel)
        // Delete legacy IDs only after replacements exist; deletion also cancels notifications on those channels.
        LEGACY_CHANNEL_IDS.forEach { channelId ->
            runCatching { nm.deleteNotificationChannel(channelId) }
                .onFailure { Log.w(TAG, "delete legacy notification channel failed: $channelId", it) }
        }
    }

    fun buildForegroundNotification(
        context: Context,
        sessionCount: Int = 1,
    ): android.app.Notification {
        val title = context.getString(R.string.notif_foreground_title)
        val text =
            if (sessionCount > 1) {
                context.getString(R.string.notif_foreground_multiple, sessionCount)
            } else {
                context.getString(R.string.notif_foreground_single)
            }
        return NotificationCompat
            .Builder(context, CHANNEL_SERVICE)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_receive)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(appPendingIntent(context))
            .build()
    }

    /**
     * 检查系统通知是否对本应用全局可用：
     * 1. 系统通知开关是否开启（NotificationManagerCompat.areNotificationsEnabled）；
     * 2. 若为 Android 13+ (API 33+)，是否已授予 POST_NOTIFICATIONS 运行时权限。
     */
    fun isNotificationsEnabled(context: Context): Boolean {
        val managerCompat = NotificationManagerCompat.from(context)
        if (!managerCompat.areNotificationsEnabled()) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasRuntimePerm =
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            if (!hasRuntimePerm) return false
        }
        return true
    }

    /** 是否已获取通知权限（用于决定是否发布通知）。 */
    fun isAllowed(context: Context): Boolean {
        val currentAllowed = isNotificationsEnabled(context)
        allowed = currentAllowed
        return currentAllowed
    }

    /** 通知在系统里的可用状态，供设置页入口展示。 */
    enum class NotificationState {
        /** 通知总开关或运行时权限未开。 */
        DISABLED,

        /** 通知可用，但 Android 16+ 的实时通知（状态栏胶囊 / 流体云）未开启。 */
        LIVE_UPDATES_DISABLED,

        /** 通知与实时通知都可用。 */
        ENABLED,
    }

    fun notificationState(context: Context): NotificationState =
        when {
            !isNotificationsEnabled(context) -> NotificationState.DISABLED
            // 系统没有提升型通知权限页时（低于 Android 16 或设备未提供该页面），
            // 不存在「实时通知开关」可让用户去开，不能误报未开启。
            isPromotionSettingsAvailable(context) && !canPostLiveUpdates(context) ->
                NotificationState.LIVE_UPDATES_DISABLED
            else -> NotificationState.ENABLED
        }

    /**
     * 实时通知是否可发布。低于 Android 16 (API 36) 的系统没有提升型 ongoing 能力，
     * 这些系统一律视为可用，避免误导用户去开一个不存在的开关；API 36.0 起即提供该查询接口。
     */
    fun canPostLiveUpdates(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < NotificationPermissionPolicy.PROMOTED_NOTIFICATIONS_MIN_SDK) return true
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return runCatching { nm.canPostPromotedNotifications() }.getOrDefault(true)
    }

    /** 系统是否提供「允许提升型通知」权限页；部分设备即使版本达标也没有该页，需自行校验。 */
    private fun isPromotionSettingsAvailable(context: Context): Boolean {
        if (!NotificationPermissionPolicy.supportsPromotedNotifications(Build.VERSION.SDK_INT)) return false
        return runCatching {
            Intent(ACTION_NOTIFICATION_PROMOTION_SETTINGS)
                .resolveActivity(context.packageManager) != null
        }.getOrDefault(false)
    }

    /**
     * 跳转至系统当前应用的通知设置页面，以便用户手动授权或开启各渠道通知与焦点通知开关。
     */
    fun openNotificationSettings(context: Context) {
        val target =
            NotificationPermissionPolicy.settingsTarget(
                notificationsEnabled = isNotificationsEnabled(context),
                promotionAvailable = isPromotionSettingsAvailable(context),
                liveUpdatesEnabled = canPostLiveUpdates(context),
            )
        if (target == NotificationPermissionPolicy.SettingsTarget.PROMOTION) {
            try {
                val promotionIntent =
                    Intent(ACTION_NOTIFICATION_PROMOTION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                context.startActivity(promotionIntent)
                return
            } catch (e: Exception) {
                Log.w(TAG, "open notification settings (promotion) failed", e)
            }
        }

        try {
            val intent =
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
            return
        } catch (e: Exception) {
            Log.w(TAG, "open notification settings failed", e)
        }

        try {
            val fallbackIntent =
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(fallbackIntent)
        } catch (e: Exception) {
            Log.w(TAG, "open app details settings failed", e)
        }
    }

    /** 由会话 ID 派生的通知 ID 后缀，供接收/发送两个 ID 段共用。 */
    private fun sessionNotifSuffix(sessionId: String): Int = sessionId.hashCode() and NOTIF_ID_SUFFIX_MASK

    private fun sessionNotifId(session: TransferSession): Int {
        val base = if (session.isIncoming) NOTIF_ID_RECEIVE_BASE else NOTIF_ID_SEND_BASE
        return base + sessionNotifSuffix(session.sessionId)
    }

    /** 通知快捷操作后清除该会话的通知（收发两个通道的 ID 一并清理，避免残留）。 */
    fun cancelSessionNotification(
        context: Context,
        sessionId: String,
    ) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val suffix = sessionNotifSuffix(sessionId)
            nm.cancel(NOTIF_ID_RECEIVE_BASE + suffix)
            nm.cancel(NOTIF_ID_SEND_BASE + suffix)
        } catch (ignored: Exception) {
        }
    }

    private fun appPendingIntent(context: Context): PendingIntent {
        val intent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** 构造指向传输动作广播接收器的 PendingIntent，供通知快捷操作复用。 */
    private fun receiverPendingIntent(
        context: Context,
        action: String,
        sessionId: String,
    ): PendingIntent {
        val intent =
            Intent(context, TransferActionReceiver::class.java).apply {
                this.action = action
                putExtra(TransferActionReceiver.EXTRA_SESSION_ID, sessionId)
            }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, sessionId.hashCode(), intent, flags)
    }

    private fun cancelPendingIntent(
        context: Context,
        sessionId: String,
    ): PendingIntent = receiverPendingIntent(context, TransferActionReceiver.ACTION_CANCEL_TRANSFER, sessionId)

    /** 接收请求通知上的快捷操作：直接允许或拒绝，避免必须打开应用才能处理。 */
    private fun decisionPendingIntent(
        context: Context,
        sessionId: String,
        accept: Boolean,
    ): PendingIntent =
        receiverPendingIntent(
            context,
            if (accept) TransferActionReceiver.ACTION_ACCEPT_TRANSFER else TransferActionReceiver.ACTION_DECLINE_TRANSFER,
            sessionId,
        )

    fun notifyIncoming(
        context: Context,
        session: TransferSession,
    ) {
        if (!isAllowed(context)) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val title =
            if (session.isTextMessage) {
                context.getString(R.string.notif_incoming_text_title, session.device.alias)
            } else {
                context.getString(R.string.notif_incoming_file_title, session.device.alias)
            }
        val text =
            if (session.isTextMessage) {
                session.singleTextMessageContent?.take(80) ?: context.getString(R.string.notif_plain_text_message)
            } else if (session.files.size == 1) {
                "${session.files.first().name} (${session.formattedTotalSize})"
            } else {
                context.getString(R.string.notif_files_count_and_size, session.files.size, session.formattedTotalSize)
            }
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_RECEIVE_REQUEST)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_receive)
                // 悬浮横幅由渠道 IMPORTANCE_HIGH 决定；minSdk 31 起 setPriority 对渠道通知无运行时效果
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                // 消息类别只影响系统把会话归到「消息」分区，不改变是否悬浮或是否绕过勿扰
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(LiveUpdatesCompat.LOCKSCREEN_VISIBILITY)
                .setContentIntent(appPendingIntent(context))
                .setAutoCancel(true)
                .addAction(
                    R.drawable.ic_stat_decline,
                    context.getString(R.string.btn_decline),
                    decisionPendingIntent(context, session.sessionId, accept = false),
                ).addAction(
                    R.drawable.ic_stat_accept,
                    context.getString(R.string.btn_accept),
                    decisionPendingIntent(context, session.sessionId, accept = true),
                )
        nm.notify(sessionNotifId(session), builder.build())
    }

    fun updateProgress(
        context: Context,
        session: TransferSession,
    ) {
        if (!isAllowed(context)) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val actionText =
            if (session.isIncoming) {
                context.getString(R.string.live_receiving)
            } else {
                context.getString(R.string.live_sending)
            }

        val notification =
            LiveUpdatesCompat.buildLiveNotification(
                context = context,
                channelId = CHANNEL_LIVE,
                session = session,
                actionText = actionText,
                contentIntent = appPendingIntent(context),
                cancelIntent = cancelPendingIntent(context, session.sessionId),
            )

        nm.notify(sessionNotifId(session), notification)
    }

    fun notifyResult(
        context: Context,
        session: TransferSession,
    ) {
        if (!isAllowed(context)) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifId = sessionNotifId(session)
        // 传输已终结，先清除进行中的焦点胶囊/进度通知
        nm.cancel(notifId)

        val channel = if (session.isIncoming) CHANNEL_RECEIVE else CHANNEL_SEND
        val (title, content) =
            when (session.status) {
                TransferStatus.Completed -> {
                    if (session.isIncoming) {
                        if (session.isTextMessage) {
                            context.getString(R.string.notif_receive_completed_text, session.device.alias) to (session.singleTextMessageContent?.take(100) ?: context.getString(R.string.notif_plain_text_message))
                        } else {
                            // 部分文件失败时会话仍判完成，用聚合说明替代"全部成功"文案，避免用户以为文件已收齐
                            context.getString(R.string.notif_receive_completed_files_title) to (
                                session.errorMessage?.takeIf { session.isPartialFailure }
                                    ?: context.getString(R.string.notif_receive_completed_files_desc, session.device.alias, session.files.size)
                            )
                        }
                    } else {
                        if (session.isTextMessage) {
                            context.getString(R.string.notif_send_completed_text_title) to context.getString(R.string.notif_send_completed_text_desc, session.device.alias)
                        } else {
                            context.getString(R.string.notif_send_completed_files_title) to context.getString(R.string.notif_send_completed_files_desc, session.files.size, session.device.alias)
                        }
                    }
                }
                TransferStatus.Canceled -> {
                    (if (session.isIncoming) context.getString(R.string.notif_canceled_receive) else context.getString(R.string.notif_canceled_send)) to context.getString(R.string.notif_canceled_peer_tag, session.device.alias)
                }
                TransferStatus.Failed -> {
                    (if (session.isIncoming) context.getString(R.string.notif_failed_receive) else context.getString(R.string.notif_failed_send)) to (session.errorMessage ?: context.getString(R.string.notif_failed_default_err))
                }
                else -> return
            }
        val resultIcon = if (session.isIncoming) R.drawable.ic_stat_receive else R.drawable.ic_stat_send
        val builder =
            NotificationCompat
                .Builder(context, channel)
                .setContentTitle(title)
                .setContentText(content)
                .setSmallIcon(resultIcon)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(resultContentIntent(context, session))
                .setVisibility(LiveUpdatesCompat.LOCKSCREEN_VISIBILITY)
                .setOngoing(false)
                .setAutoCancel(true)
        // 接收完成且含 apk：追加“安装”直达动作；无 apk 或来源不可访问时不添加
        if (session.status == TransferStatus.Completed && session.isIncoming && !session.isTextMessage) {
            installActionPendingIntent(context, session)?.let {
                builder.addAction(R.drawable.ic_stat_accept, context.getString(R.string.notif_action_install), it)
            }
        }
        nm.notify(notifId, builder.build())
    }

    /** 完成接收通知的点击意图：直达第一个可访问文件；非接收完成或均不可达时回退拉起 App。 */
    private fun resultContentIntent(
        context: Context,
        session: TransferSession,
    ): PendingIntent {
        val fallback = appPendingIntent(context)
        if (session.status != TransferStatus.Completed || !session.isIncoming || session.isTextMessage) return fallback
        val pick =
            pickOpenableFile(
                session.files.map {
                    OpenableFile(
                        name = it.name,
                        path = it.path,
                        uriString = (it.mediaStoreUri ?: it.uri)?.toString(),
                        mimeType = it.mimeType,
                    )
                },
            ) ?: return fallback
        val intent =
            when (val source = pick.source) {
                is InstallSource.DiskFile -> openDiskFileIntent(context, source.path, pick.file.mimeType)
                is InstallSource.ContentUri -> openContentIntent(source.uriString, pick.file.mimeType)
            } ?: return fallback
        return activityPendingIntent(context, sessionNotifId(session), intent)
    }

    /** 磁盘文件经 FileProvider 共享打开；路径未被 file_paths 覆盖等映射失败时返回 null。 */
    private fun openDiskFileIntent(
        context: Context,
        path: String,
        mimeType: String,
    ): Intent? =
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } catch (e: Exception) {
            Log.w(TAG, "openDiskFileIntent: cannot share '$path' via FileProvider: ${e.message}")
            null
        }

    /** content uri 直达打开（MediaStore/SAF 既有 ACTION_VIEW 模式）。 */
    private fun openContentIntent(
        uriString: String,
        mimeType: String,
    ): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriString), mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /** 接收完成含 apk 时构造“安装”动作的 PendingIntent；无 apk 或来源不可访问时提示后返回 null。 */
    private fun installActionPendingIntent(
        context: Context,
        session: TransferSession,
    ): PendingIntent? {
        val apk = session.files.firstOrNull { InstallHelper.isApk(it.name) } ?: return null
        val intent =
            InstallHelper.buildInstallIntent(context, apk.path, (apk.mediaStoreUri ?: apk.uri)?.toString()) ?: run {
                // 通知构造运行在 IO 线程，Toast 需切到主线程
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, context.getString(R.string.toast_install_source_unavailable), Toast.LENGTH_SHORT).show()
                }
                return null
            }
        return activityPendingIntent(context, sessionNotifId(session) + 1, intent)
    }

    private fun activityPendingIntent(
        context: Context,
        requestCode: Int,
        intent: Intent,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
