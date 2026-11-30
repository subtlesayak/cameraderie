package app.cameraderie.gallery.media.edit

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID

internal data class ProxySource(val importId: String, val sha256: String) {
    init { require(importId.isNotBlank() && Regex("[0-9a-f]{64}").matches(sha256)) }
}

internal data class VideoProxy(
    val source: ProxySource, val name: String, val extension: String,
    val bytes: Long, val sha256: String, val file: File,
)

/** Local proxies follow a verified Library import. Publishing a receipt commits the replacement. */
internal class VideoProxyStore(privateDir: File, private val source: ProxySource) {
    private val directory = File(privateDir, "video-proxies/${hash(source.importId + "\u0000" + source.sha256)}")
    private val index = File(directory, "proxy.receipt")

    fun read(): VideoProxy? = synchronized(lock) { readReceipt() }

    fun attach(name: String, expectedBytes: Long?, input: InputStream, cancelled: () -> Boolean,
               inspect: (File) -> String): VideoProxy {
        require(name.length in 1..180 && name.none { it == '/' || it == '\\' || it.isISOControl() })
        require(expectedBytes == null || expectedBytes > 0)
        Files.createDirectories(directory.toPath())
        if (expectedBytes != null && expectedBytes > directory.usableSpace) throw IOException("Free space before attaching this proxy.")
        val stage = Files.createTempFile(directory.toPath(), "proxy-", ".part").toFile()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            FileOutputStream(stage).use { stream ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    checkActive(cancelled)
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (expectedBytes != null && count > expectedBytes - size)
                        throw IOException("The proxy changed while copying.")
                    stream.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    size += count
                }
                stream.fd.sync()
            }
            if (size == 0L || (expectedBytes != null && expectedBytes != size)) throw IOException("Couldn’t read the complete proxy.")
            val sha = hex(digest.digest())
            if (sha == source.sha256) throw IOException("Choose the separate proxy file for this original.")
            checkActive(cancelled)
            val extension = inspect(stage)
            require(extension in supportedExtensions)
            checkActive(cancelled)
            return synchronized(lock) {
                checkActive(cancelled)
                val previous = readReceipt()
                val destination = File(directory, "${UUID.randomUUID()}.$extension")
                Files.move(stage.toPath(), destination.toPath(), ATOMIC_MOVE)
                val attached = VideoProxy(source, name, extension, size, sha, destination)
                try { writeReceipt(attached) }
                catch (error: Exception) {
                    destination.delete()
                    throw error
                }
                previous?.file?.delete()
                attached
            }
        } finally { stage.delete() }
    }

    fun remove() = synchronized(lock) {
        val previous = readReceipt()
        Files.deleteIfExists(index.toPath())
        previous?.file?.delete()
        Unit
    }

    private fun readReceipt(): VideoProxy? {
        val input = try { Files.newInputStream(index.toPath()) } catch (_: NoSuchFileException) { return null }
        return DataInputStream(input.buffered()).use {
            val version = it.readInt()
            val origin = ProxySource(it.readUTF(), it.readUTF())
            val name = it.readUTF()
            val file = it.readUTF()
            val bytes = it.readLong()
            val sha = it.readUTF()
            require(version == 1 && origin == source && bytes > 0 && hexPattern.matches(sha) &&
                filenamePattern.matches(file) && it.read() == -1)
            VideoProxy(source, name, file.substringAfterLast('.'), bytes, sha, File(directory, file))
        }
    }

    private fun writeReceipt(proxy: VideoProxy) {
        val temp = Files.createTempFile(directory.toPath(), "receipt-", ".part")
        try {
            FileOutputStream(temp.toFile()).use { stream ->
                val output = DataOutputStream(stream.buffered())
                output.writeInt(1)
                output.writeUTF(source.importId)
                output.writeUTF(source.sha256)
                output.writeUTF(proxy.name)
                output.writeUTF(proxy.file.name)
                output.writeLong(proxy.bytes)
                output.writeUTF(proxy.sha256)
                output.flush()
                stream.fd.sync()
            }
            Files.move(temp, index.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
    }

    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled()) throw IOException("Proxy attachment interrupted.")
    }

    companion object {
        private val lock = Any()
        private val supportedExtensions = setOf("mp4", "mov")
        private val hexPattern = Regex("[0-9a-f]{64}")
        private val filenamePattern = Regex("[0-9a-f-]{36}\\.(mp4|mov)")
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        private fun hash(value: String) = hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
    }
}
