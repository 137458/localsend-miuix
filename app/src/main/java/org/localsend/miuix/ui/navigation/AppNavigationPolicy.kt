package org.localsend.miuix.ui.navigation

import org.localsend.miuix.model.MainTabs
import top.yukonga.miuix.kmp.nav.core.NavKey

internal fun mainTabBackTarget(currentTabIndex: Int): Int? = if (currentTabIndex == MainTabs.HOME) null else MainTabs.HOME

internal fun shouldPushUpdateRoute(currentRoute: NavKey?): Boolean = currentRoute != AppRoute.Update
