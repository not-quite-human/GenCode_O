package com.gencode.app.server.proxy

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeSupervisorTest {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private var now = 1_000L

    @After fun tearDown() = scope.cancel()

    @Test
    fun pausedSupervisorNeverRestarts() = runBlocking {
        val launcher = FakeLauncher()
        val sup = OpenCodeSupervisor(launcher, scope, cooldownMs = 30_000, clock = { now })
        sup.paused = true
        assertEquals(RestartOutcome.Paused, sup.requestRestart("test"))
        assertEquals(RestartOutcome.Paused, sup.requestRestart("test", force = true))
        assertEquals(0, launcher.starts.get())
        sup.paused = false
        assertEquals(RestartOutcome.Started, sup.requestRestart("test"))
    }

    @Test
    fun secondRequestWhileRunningJoinsTheFirst() = runBlocking {
        val launcher = FakeLauncher().apply { gate = CompletableDeferred() }
        val sup = OpenCodeSupervisor(launcher, scope, cooldownMs = 30_000, clock = { now })

        assertEquals(RestartOutcome.Started, sup.requestRestart("test"))
        assertEquals(RestartOutcome.InProgress, sup.requestRestart("test"))
        launcher.gate!!.complete(Unit)
        awaitUntil { !sup.isRestarting }
        assertEquals(1, launcher.starts.get())
    }

    @Test
    fun cooldownBlocksImmediateRetryThenAllowsIt() = runBlocking {
        val launcher = FakeLauncher(startOk = false)
        val sup = OpenCodeSupervisor(launcher, scope, cooldownMs = 30_000, clock = { now })

        sup.requestRestart("test")
        awaitUntil { !sup.isRestarting }
        assertEquals("başlatılamadı", sup.lastFailure)

        now += 5_000
        val blocked = sup.requestRestart("test") as RestartOutcome.CoolingDown
        assertEquals(25, blocked.retryInSeconds)

        now += 30_000
        assertEquals(RestartOutcome.Started, sup.requestRestart("test"))
        awaitUntil { !sup.isRestarting }
        // ilk deneme start, başarısızlıktan sonraki deneme restart
        assertEquals(1, launcher.starts.get())
        assertEquals(1, launcher.restarts.get())
    }

    @Test
    fun forceUsesRestartImmediately() = runBlocking {
        val launcher = FakeLauncher()
        val sup = OpenCodeSupervisor(launcher, scope, clock = { now })
        sup.requestRestart("parola", force = true)
        awaitUntil { launcher.restarts.get() == 1 }
        assertEquals(0, launcher.starts.get())
    }

    @Test
    fun reportHealthyClearsCooldownAndFailure() = runBlocking {
        val launcher = FakeLauncher(startOk = false)
        val sup = OpenCodeSupervisor(launcher, scope, cooldownMs = 30_000, clock = { now })
        sup.requestRestart("test")
        awaitUntil { !sup.isRestarting }
        sup.reportHealthy()
        assertEquals(null, sup.lastFailure)
        assertTrue(sup.requestRestart("test") == RestartOutcome.Started)
    }
}
