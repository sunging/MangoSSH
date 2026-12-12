package website.sung.mangossh.session

import org.junit.Assert.assertEquals
import org.junit.Test

class UploadSizeTest {
    @Test fun limitIsInclusiveAndUnknownSizesAreStreamed() {
        requireUploadSize(null)
        requireUploadSize(MAX_UPLOAD_BYTES - 1)
        requireUploadSize(MAX_UPLOAD_BYTES)
        val failure = runCatching { requireUploadSize(MAX_UPLOAD_BYTES + 1) }.exceptionOrNull()
        assertEquals(RemoteFileFailure.TOO_LARGE, (failure as? RemoteFileException)?.failure)
    }
}
