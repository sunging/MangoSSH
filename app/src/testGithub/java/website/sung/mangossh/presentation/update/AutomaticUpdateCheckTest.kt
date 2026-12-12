package website.sung.mangossh.presentation.update

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import website.sung.mangossh.domain.UpdatePreferences

class AutomaticUpdateCheckTest {
    @Test fun onlyAnExplicitAndDueOptInOnASelfManagedInstallCallsTheClient() = runBlocking {
        val unlocked = MutableStateFlow(false)
        var requests = 0
        val optedIn = UpdatePreferences(automaticCheckEnabled = true)
        checkAfterUnlock(true, unlocked, { UpdatePreferences() }) { requests++ }
        checkAfterUnlock(true, unlocked, { UpdatePreferences(automaticCheckEnabled = false) }) { requests++ }
        checkAfterUnlock(false, unlocked, { optedIn }) { requests++ }
        checkAfterUnlock(true, unlocked, { optedIn.copy(lastCheckedAtEpochMillis = System.currentTimeMillis()) }) { requests++ }
        assertEquals(0, requests)
        checkAfterUnlock(true, unlocked, { optedIn }) { requests++ }
        assertEquals(1, requests)
    }

    @Test fun revokingTheOptInBeforeUnlockSuppressesThePendingCheck() = runBlocking {
        val locked = MutableStateFlow(true)
        var preferences = UpdatePreferences(automaticCheckEnabled = true)
        var requests = 0
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            checkAfterUnlock(true, locked, { preferences }) { requests++ }
        }
        assertFalse(waiting.isCompleted)
        preferences = UpdatePreferences(automaticCheckEnabled = false)
        locked.value = false
        waiting.join()
        assertEquals(0, requests)
    }
}
