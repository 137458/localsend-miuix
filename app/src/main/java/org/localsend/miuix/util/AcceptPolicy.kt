package org.localsend.miuix.util

/** 接收侧自动接受判定：普通设备与 Web Share 回传统一复用，供服务端与单元测试调用。 */
object AcceptPolicy {
    /**
     * 快速保存判定：
     * 关闭快速保存时不自动接受；开启且未限定收藏时全部自动接受；
     * 开启且限定收藏时，仅发送方在收藏列表内才自动接受。
     */
    fun shouldAutoAccept(
        quickSave: Boolean,
        favoritesOnly: Boolean,
        isFavorite: Boolean,
    ): Boolean = quickSave && (!favoritesOnly || isFavorite)
}
