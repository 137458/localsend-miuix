package org.localsend.miuix

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.localsend.miuix.service.TransferService

class TransferServiceStartTest {
    @Test
    fun startReturnsTrueWhenAndroidAcceptsTheRequest() {
        val context = StartContext()

        assertEquals(true, TransferService.start(context))
        assertEquals(1, context.startCalls)
    }

    @Test
    fun startReturnsFalseWhenAndroidRejectsTheRequest() {
        val context = StartContext(IllegalStateException("foreground service start rejected"))

        assertEquals(false, TransferService.start(context))
        assertEquals(1, context.startCalls)
    }

    private class StartContext(
        private val startFailure: Exception? = null,
    ) : ContextWrapper(null) {
        var startCalls = 0
            private set

        override fun startForegroundService(service: Intent): ComponentName {
            startCalls += 1
            startFailure?.let { throw it }
            return ComponentName("org.localsend.miuix.test", "TransferService")
        }
    }
}
