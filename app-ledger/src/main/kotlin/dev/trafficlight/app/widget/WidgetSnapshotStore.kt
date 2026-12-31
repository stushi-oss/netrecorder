package dev.trafficlight.app.widget

import dev.trafficlight.ledger.model.WidgetSnapshot
import dev.trafficlight.ledger.model.WidgetSnapshotCodec
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Atomic, versioned, private snapshot storage. Every read is either the whole
 * previous file or the whole new file. [claimGeneration] and publication use
 * a JVM plus OS file lock, matching HarvestCoordinator's mutation lock.
 */
class WidgetSnapshotStore(private val directory: File) {
    private val snapshotFile = File(directory, SNAPSHOT_FILE)
    private val generationFile = File(directory, GENERATION_FILE)
    private val requestFile = File(directory, REQUEST_FILE)
    private val lockFile = File(directory, LOCK_FILE)
    private val jvmLock = locks.getOrPut(directory.canonicalPath) { Mutex() }

    fun read(): WidgetSnapshot? = runCatching {
        if (!snapshotFile.isFile) return@runCatching null
        WidgetSnapshotCodec.decode(snapshotFile.readText(Charsets.UTF_8))
    }.getOrNull()

    suspend fun claimGeneration(): Long = locked {
        val current = maxOf(
            read().generationOrZero(),
            generationFile.takeIf(File::isFile)?.readText()?.toLongOrNull() ?: 0L,
        )
        val next = current + 1L
        writeAtomic(generationFile, next.toString())
        next
    }

    /** A stale result is ignored once a higher generation is durable. */
    suspend fun publishIfNewer(snapshot: WidgetSnapshot): Boolean = locked {
        val current = read()
        if (current != null && snapshot.generation <= current.generation) return@locked false
        writeAtomic(snapshotFile, WidgetSnapshotCodec.encode(snapshot))
        true
    }

    /** Coalesces launcher redraws caused by a publish with the originating request. */
    suspend fun tryClaimRefresh(nowUtcMillis: Long, minimumIntervalMillis: Long = 5_000L): Boolean = locked {
        require(minimumIntervalMillis >= 0L)
        val previous = requestFile.takeIf(File::isFile)?.readText()?.toLongOrNull()
        if (previous != null && nowUtcMillis >= previous && nowUtcMillis - previous < minimumIntervalMillis) {
            return@locked false
        }
        writeAtomic(requestFile, nowUtcMillis.toString())
        true
    }

    private suspend fun <T> locked(block: () -> T): T = jvmLock.withLock {
        Files.createDirectories(directory.toPath())
        FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { block() }
        }
    }

    private fun WidgetSnapshot?.generationOrZero(): Long = this?.generation ?: 0L

    private fun writeAtomic(target: File, text: String) {
        Files.createDirectories(directory.toPath())
        val temporary = File(directory, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                // Same-directory rename is atomic on Android's ext4/f2fs. This
                // fallback exists for unusual host filesystems used by tests.
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private companion object {
        const val SNAPSHOT_FILE = "widget-snapshot.v1"
        const val GENERATION_FILE = "widget-generation"
        const val REQUEST_FILE = "widget-refresh-request"
        const val LOCK_FILE = "widget-state.lock"
        val locks = ConcurrentHashMap<String, Mutex>()
    }
}
