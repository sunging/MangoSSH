package website.sung.mangossh.session

/**
 * Sanitized application-owned category for a remote file or transfer failure.
 *
 * Server-supplied error text never reaches this model. Presentation resolves
 * the category against the current locale only when it is displayed.
 */
sealed interface RemoteFileMessage {
    data class OperationFailure(val reason: RemoteOperationFailure) : RemoteFileMessage
    data class Failure(val reason: RemoteFileFailure) : RemoteFileMessage
    data object LocalDocumentFailure : RemoteFileMessage
    data object LocalDocumentWriteFailure : RemoteFileMessage
    data object UploadTooLarge : RemoteFileMessage
    data object TreeTooLarge : RemoteFileMessage
    data object TransferSessionClosed : RemoteFileMessage
    data object ResumeRestarted : RemoteFileMessage
    data class LinksSkipped(val count: Int) : RemoteFileMessage
    data object SourceChanged : RemoteFileMessage
    data object MetadataFailure : RemoteFileMessage
    data object CommitFailure : RemoteFileMessage
    data class InsufficientSpace(val requiredBytes: Long) : RemoteFileMessage
    /** Too little storage to download a file whole for another app; streaming needs none. */
    data class OpenSpaceShortage(val requiredBytes: Long) : RemoteFileMessage
    data object IoFailure : RemoteFileMessage
    /** A companion reconnect was stopped by Android's local network permission. */
    data object LocalNetworkPermissionDenied : RemoteFileMessage
}

/** Maps a throwable to a category without retaining library or server text. */
internal fun Throwable.toRemoteFileMessage(): RemoteFileMessage = when (this) {
    is LocalNetworkPermissionDeniedException -> RemoteFileMessage.LocalNetworkPermissionDenied
    is RemoteOperationException -> RemoteFileMessage.OperationFailure(reason)
    is MetadataPreservationException -> RemoteFileMessage.MetadataFailure
    is StagingSpaceException -> RemoteFileMessage.InsufficientSpace(requiredBytes)
    is OpenCacheSpaceException -> RemoteFileMessage.OpenSpaceShortage(requiredBytes)
    is SourceChangedException -> RemoteFileMessage.SourceChanged
    is RemoteFileException -> RemoteFileMessage.Failure(failure)
    is LocalDocumentException -> RemoteFileMessage.LocalDocumentFailure
    is LocalDocumentWriteException -> RemoteFileMessage.LocalDocumentWriteFailure
    is TransferTreeTooLargeException -> RemoteFileMessage.TreeTooLarge
    else -> RemoteFileMessage.IoFailure
}

/** Signals that a directory transfer exceeded the entry or depth cap. */
class TransferTreeTooLargeException : Exception()
