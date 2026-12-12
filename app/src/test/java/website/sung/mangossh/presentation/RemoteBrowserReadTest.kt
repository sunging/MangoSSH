package website.sung.mangossh.presentation

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteBrowserReadTest {
    @Test fun cancelledPromptReleasesThisRequestThenPropagatesCancellation() = runBlocking {
        var cleared = 0
        val error = CancellationException()
        val caught = runCatching { Result.failure<String>(error).forCurrentBrowserRead { cleared++ } }.exceptionOrNull()
        assertSame(error, caught)
        assertEquals(1, cleared)
        assertEquals("next", Result.success("next").forCurrentBrowserRead { cleared++ }.getOrThrow())
        assertEquals(1, cleared)
    }

    @Test fun cancelledRequestCannotClearANewerLoadEvenIfTheTransportReturnsLate() = runBlocking {
        for (outcome in listOf(Result.success("old"), Result.failure(IOException()), Result.failure(CancellationException()))) {
            val release = CompletableDeferred<Unit>()
            var loading = true
            val old = launch(start = CoroutineStart.UNDISPATCHED) {
                val result = withContext(NonCancellable) { release.await(); outcome }
                result.forCurrentBrowserRead { loading = false }
                loading = false
            }
            old.cancel()
            release.complete(Unit)
            old.join()
            assertTrue(loading)
        }
    }
}
