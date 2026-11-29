package website.sung.mangossh.session

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import website.sung.mangossh.R
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent

/**
 * A direct child process for the GPL Mosh client, connected to a pseudo
 * terminal rather than to a pipe.
 *
 * Mosh is a terminal program: a PTY is required for its terminal modes,
 * resize notifications, and escape sequences. The JNI bridge passes the host,
 * UDP port, and `MOSH_KEY` directly to `execve`; it never builds a shell
 * command from profile data.
 */
internal class MoshPtyProcess private constructor(
    private val master: ParcelFileDescriptor,
    private val pid: Int,
    val input: InputStream,
    val output: OutputStream,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val fdLock = Any()
    private val pidLock = Any()
    private var reaped = false

    /** Propagates the current terminal geometry to the slave PTY. */
    fun resize(columns: Int, rows: Int) {
        require(columns > 0 && rows > 0) { "Terminal dimensions must be positive" }
        synchronized(fdLock) {
            if (!closed.get()) {
                MoshPtyNative.resize(master.fd, columns, rows)
            }
        }
    }

    /**
     * Waits for the child after its PTY stream ends. Call this only on a
     * background dispatcher; it reaps the direct child to avoid zombies.
     *
     * @return the child's exit status, or null when a signal ended it or
     * another caller already reaped it.
     */
    fun awaitExit(): Int? {
        val status = MoshPtyNative.waitForExit(pid)
        synchronized(pidLock) { reaped = true }
        return status.takeIf { it >= 0 }
    }

    /**
     * Sends Mosh's authenticated quit sequence before force-stopping the local
     * child after a short grace period. The one-shot background thread also
     * reaps the child, so the UI caller never blocks and the remote server can
     * process the shutdown handshake instead of becoming orphaned.
     */
    fun closeGracefully(enqueueQuit: (ByteArray) -> Boolean) {
        if (!closed.compareAndSet(false, true)) return
        val quitSent = runCatching {
            enqueueQuit(MOSH_QUIT_SEQUENCE)
        }.getOrDefault(false)
        val cleanupThread = Thread(
            {
                // A bare thread has no coroutine handler behind it, so anything
                // escaping this body reaches Android's default uncaught handler
                // and closes the app during an otherwise ordinary disconnect.
                if (quitSent) {
                    runCatching { Thread.sleep(GRACEFUL_SHUTDOWN_MILLIS) }
                }
                forceStopAndClose()
                runMoshCleanupSteps(
                    steps = listOf({ awaitExit() }),
                    onFailure = ::reportCleanupFailure,
                )
            },
            "MangoSSH-MoshShutdown",
        ).apply {
            isDaemon = true
        }
        runCatching { cleanupThread.start() }.onFailure {
            forceStopAndClose()
        }
    }

    /**
     * Force-stops the child and closes every copy of the master descriptor.
     * Waiting is intentionally performed by the reader or cleanup caller.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        forceStopAndClose()
    }

    private fun forceStopAndClose() {
        runMoshCleanupSteps(
            steps = listOf(
                {
                    synchronized(pidLock) {
                        if (!reaped) MoshPtyNative.requestStop(pid)
                    }
                },
                { output.close() },
                { input.close() },
                { synchronized(fdLock) { master.close() } },
            ),
            onFailure = ::reportCleanupFailure,
        )
    }

    /** Reports a cleanup category without exposing native or descriptor details. */
    private fun reportCleanupFailure(error: Throwable) {
        MangoLog.warn(MangoLogEvent.SESSION_TEARDOWN_FAILED, error)
    }

    internal companion object {
        private const val CLIENT_FILE_NAME = "libmosh_client.so"
        private const val DEFAULT_TERM = "xterm-256color"
        private const val GRACEFUL_SHUTDOWN_MILLIS = 1_500L
        private val MOSH_QUIT_SEQUENCE = byteArrayOf(0x1e, '.'.code.toByte())

        /**
         * Starts the packaged Mosh client and returns a PTY-backed process.
         *
         * The key is transient bootstrap material. It is not stored in a
         * field, logged, or propagated through an exception message.
         */
        fun start(
            context: Context,
            host: String,
            port: Int,
            key: CharArray,
            terminalColumns: Int,
            terminalRows: Int,
        ): MoshPtyProcess {
            require(port in 1..65535) { "Mosh UDP port is invalid" }
            val executable = File(context.applicationInfo.nativeLibraryDir, CLIENT_FILE_NAME)
            check(executable.isFile) { context.appString(R.string.mosh_client_missing) }
            val terminfoDir = MoshRuntimeInstaller(context.applicationContext).install()
            val keyText = key.concatToString()
            val handle = try {
                MoshPtyNative.start(
                    executable = executable.absolutePath,
                    host = host,
                    port = port,
                    key = keyText,
                    terminal = DEFAULT_TERM,
                    terminfoDirectory = terminfoDir.absolutePath,
                    columns = terminalColumns,
                    rows = terminalRows,
                )
            } finally {
                key.fill('\u0000')
            }
            check(handle.size == 2) { "Native Mosh PTY returned an invalid handle" }
            val descriptor = ParcelFileDescriptor.adoptFd(handle[0].toInt())
            var input: InputStream? = null
            var output: OutputStream? = null
            try {
                input = ParcelFileDescriptor.AutoCloseInputStream(descriptor.dup())
                output = ParcelFileDescriptor.AutoCloseOutputStream(descriptor.dup())
                return MoshPtyProcess(descriptor, handle[1].toInt(), input, output)
            } catch (error: Throwable) {
                runMoshCleanupSteps(listOf(
                    { output?.close() }, { input?.close() }, { descriptor.close() },
                    { MoshPtyNative.requestStop(handle[1].toInt()) }, { MoshPtyNative.waitForExit(handle[1].toInt()) },
                )) { MangoLog.warn(MangoLogEvent.SESSION_TEARDOWN_FAILED, it) }
                throw error
            }
        }

    }
}

/**
 * Chooses the end reason for a Mosh session whose PTY reader has stopped.
 *
 * The read outcome cannot decide this: once the child exits and the slave side
 * closes, reading the PTY master fails with EIO rather than returning EOF. The
 * child's exit status can, because `mosh-client` exits with 0 after the remote
 * shell ends or a shutdown is acknowledged, and with a nonzero status or a
 * signal when the session breaks.
 *
 * @param exitStatus the result of [MoshPtyProcess.awaitExit].
 */
internal fun moshSessionEndReason(exitStatus: Result<Int?>): SessionEndReason =
    if (exitStatus.getOrNull() == 0) SessionEndReason.REMOTE_EXIT else SessionEndReason.CONNECTION_LOST

/**
 * Runs every Mosh cleanup step even when an earlier native or descriptor operation fails.
 *
 * Cleanup is intentionally exhaustive: once teardown starts, preserving later
 * descriptor closes is more important than propagating the first failure.
 */
internal fun runMoshCleanupSteps(
    steps: List<() -> Unit>,
    onFailure: (Throwable) -> Unit,
) {
    steps.forEach { action ->
        try {
            action()
        } catch (error: Throwable) {
            runCatching { onFailure(error) }
        }
    }
}

/** JNI entry points for the PTY bridge. This object holds no session state. */
private object MoshPtyNative {
    init {
        System.loadLibrary("mangossh_pty")
    }

    external fun start(
        executable: String,
        host: String,
        port: Int,
        key: String,
        terminal: String,
        terminfoDirectory: String,
        columns: Int,
        rows: Int,
    ): LongArray

    external fun resize(masterFd: Int, columns: Int, rows: Int)

    external fun requestStop(pid: Int)

    external fun waitForExit(pid: Int): Int
}

/**
 * Installs the packaged terminfo database once in the app's no-backup storage.
 *
 * `mosh-client` is a native executable rather than an Android shared library,
 * so terminfo cannot be discovered through the normal Android resource stack.
 * Zip entries are validated against the extraction root to prevent Zip Slip.
 */
private class MoshRuntimeInstaller(private val context: Context) {
    fun install(): File = synchronized(runtimeLock) { installLocked() }

    private fun installLocked(): File {
        val destination = File(context.noBackupFilesDir, DIRECTORY_NAME)
        val marker = File(destination, MARKER_NAME)
        if (marker.isFile && marker.readText() == RUNTIME_REVISION) return terminfoDirectory(destination)

        val staging = File(context.noBackupFilesDir, "$DIRECTORY_NAME.staging")
        staging.deleteRecursively()
        check(staging.mkdirs()) { "Cannot create Mosh runtime directory" }
        val stagingRoot = staging.toPath().normalize()
        try {
            context.assets.open(TERMINF0_ASSET).use { asset ->
                java.util.zip.ZipInputStream(asset).use { zip ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        // Zip Slip guard: reject any entry name (e.g. "../../evil") that would
                        // resolve outside stagingRoot. The same `output` reference must be reused
                        // by both this check and the file operations below, inline in this
                        // function, or static analysis can no longer see that they only ever run
                        // on a path it already proved is inside stagingRoot.
                        val output = File(staging, entry.name)
                        if (!output.toPath().normalize().startsWith(stagingRoot)) {
                            throw IllegalStateException("Invalid Mosh terminfo archive")
                        }
                        if (entry.isDirectory) {
                            check(output.mkdirs() || output.isDirectory) {
                                "Cannot create Mosh terminfo directory"
                            }
                        } else {
                            output.parentFile?.mkdirs()
                            output.outputStream().use { stream ->
                                while (true) {
                                    val count = zip.read(buffer)
                                    if (count < 0) break
                                    stream.write(buffer, 0, count)
                                }
                            }
                        }
                        zip.closeEntry()
                    }
                }
            }
            File(staging, MARKER_NAME).writeText(RUNTIME_REVISION)
            destination.deleteRecursively()
            check(staging.renameTo(destination)) { "Cannot activate Mosh runtime" }
            return terminfoDirectory(destination)
        } catch (error: IOException) {
            staging.deleteRecursively()
            throw error
        } catch (error: IllegalStateException) {
            staging.deleteRecursively()
            throw error
        }
    }

    /** The upstream archive stores terminfo below `share/terminfo`. */
    private fun terminfoDirectory(destination: File): File {
        val terminfo = File(destination, "share/terminfo")
        check(terminfo.isDirectory) { context.appString(R.string.mosh_runtime_missing) }
        return terminfo
    }

    private companion object {
        const val DIRECTORY_NAME = "mosh-terminfo"
        const val MARKER_NAME = ".mangossh-runtime-revision"
        const val RUNTIME_REVISION = "mosh4android-2de58be"
        val runtimeLock = Any()
        const val TERMINF0_ASSET = "mosh/terminfo.zip"
    }
}
