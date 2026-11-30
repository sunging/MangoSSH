package website.sung.mangossh.session

import java.security.MessageDigest

/** In-memory draft source; content and digests must never enter logs, diagnostics, or backups. */
internal data class EditableRemoteText(
    val path: String,
    val text: String,
    val hasBom: Boolean,
    val newline: String,
    val identity: SourceIdentity,
    val target: RemoteTarget,
    val digest: ByteArray,
    val platform: RemotePlatform = RemotePlatform.AUTO,
) {
    private val useCrLf = newline == "\r\n" && !LONE_LF.containsMatchIn(text)

    /** Size of the finished UTF-8 file, including the preserved BOM and newline conversion. */
    fun encodedSize(draft: String): Int {
        var total = if (hasBom) UTF8_BOM_BYTES else 0
        val expandLf = draft != text && useCrLf
        var index = 0
        val length = draft.length
        while (index < length) {
            val ch = draft[index]
            if (expandLf && ch == '\n' && (index == 0 || draft[index - 1] != '\r')) {
                total += 2
                index++
            } else if (ch.code <= 0x7F) {
                total += 1
                index++
            } else if (ch.code <= 0x7FF) {
                total += 2
                index++
            } else if (Character.isHighSurrogate(ch)) {
                if (index + 1 < length && Character.isLowSurrogate(draft[index + 1])) {
                    total += 4
                    index += 2
                } else {
                    // Kotlin/JVM String.encodeToByteArray() replaces unpaired surrogates with '?' (1 byte).
                    total += 1
                    index++
                }
            } else if (Character.isLowSurrogate(ch)) {
                total += 1
                index++
            } else {
                total += 3
                index++
            }
        }
        return total
    }

    fun encode(draft: String): ByteArray = encodeBytes(draft).also {
        if (it.size > MAX_REMOTE_PREVIEW_BYTES) {
            it.fill(0)
            throw RemoteFileException(RemoteFileFailure.TOO_LARGE)
        }
    }

    private fun encodeBytes(draft: String): ByteArray {
        val formatted = if (draft != text && useCrLf) draft.replace(LONE_LF, "\r\n") else draft
        return ((if (hasBom) "\uFEFF" else "") + formatted).encodeToByteArray()
    }

    fun requireUnchanged(current: EditableRemoteText) {
        identity.requireMatches(current.identity)
        if (!MessageDigest.isEqual(digest, current.digest)) throw SourceChangedException()
    }

    private companion object {
        const val UTF8_BOM_BYTES = 3
        val LONE_LF = Regex("(?<!\\r)\\n")
    }
}
