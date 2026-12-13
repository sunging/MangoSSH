/*
 * Copyright 2026 MangoSSH contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.connectbot.terminal

import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise actual JNI encoding while controlling worker and callback ordering independently. */
@RunWith(AndroidJUnit4::class)
class TerminalKeyBatchInstrumentedTest {
    @Test
    fun keyboardAndToolbarSubmitWhileWorkerBusyAndRetiredBatchNeverRuns() {
        val release = CountDownLatch(1)
        val busy = CountDownLatch(1)
        val ran = AtomicBoolean()
        val allowed = AtomicBoolean(true)
        val output = StringBuffer()
        val terminal = TerminalEmulatorFactory.create(
            onKeyboardInput = { output.append(it.decodeToString()) },
        ) as TerminalEmulatorImpl
        terminal.use {
            terminal.commands.execute { busy.countDown(); release.await(5, TimeUnit.SECONDS) }
            try {
                assertTrue(busy.await(5, TimeUnit.SECONDS))
                val keyboard = QueuedTerminal(terminal)
                keyboard.dispatchCharacter(0, 'a'.code)
                terminal.enqueueKeyBatch(allowed::get) { ran.set(true) }
                keyboard.dispatchCharacter(0, 'b'.code)
                allowed.set(false)
            } finally {
                release.countDown()
            }
            terminal.commands.call { Unit }
            val drained = CountDownLatch(1)
            Handler(android.os.Looper.getMainLooper()).post { drained.countDown() }
            assertTrue(drained.await(5, TimeUnit.SECONDS))
            assertFalse(ran.get())
            org.junit.Assert.assertEquals("ab", output.toString())
        }
    }

    @Test
    fun closingBeforeHandlerDeliveryCancelsTheBatchAndFutureSubmissions() {
        val delivered = AtomicBoolean()
        val callbacks = HandlerThread("terminal-batch-fixture").apply { start() }
        val handler = Handler(callbacks.looper)
        val release = CountDownLatch(1)
        val drained = CountDownLatch(1)
        val terminal = TerminalEmulatorFactory.create(
            looper = callbacks.looper, onKeyboardInput = { delivered.set(true) },
        ) as TerminalEmulatorImpl
        try {
            handler.post { release.await(5, TimeUnit.SECONDS) }
            terminal.enqueueKeyBatch({ true }) { it.dispatchCharacter(0, 'a'.code) }
            terminal.commands.call { Unit }
            terminal.close()
            terminal.enqueueKeyBatch({ true }) { delivered.set(true) }
            terminal.commands.call { Unit }
            handler.post { drained.countDown() }
            release.countDown()
            assertTrue(drained.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            terminal.close()
            callbacks.quitSafely()
            callbacks.join(5_000)
        }
        assertFalse(delivered.get())
    }
}
