package org.localsend.miuix.model

/**
 * 底栏样式：悬浮（玻璃/胶囊）与非悬浮（全宽贴底）两套呈现。
 *
 * 与 [UiSkin] 一致，设置层持久化序数，界面层统一经 [fromIndex] 映射，避免裸整数魔数与越界访问。
 */
enum class BottomBarStyle {
    /** 悬浮底栏（HyperOS 液态玻璃 / ColorOS 悬浮胶囊），默认样式。 */
    FLOATING,

    /** 非悬浮底栏（全宽贴底，带顶部分隔线）。 */
    DOCKED,
    ;

    companion object {
        /** 读取持久化的样式索引；越界或旧版本缺键时回落到 [FLOATING]。 */
        fun fromIndex(index: Int): BottomBarStyle = entries.getOrElse(index) { FLOATING }
    }
}
