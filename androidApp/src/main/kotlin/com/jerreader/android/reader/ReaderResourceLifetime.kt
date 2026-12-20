package com.jerreader.android.reader

import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.util.resource.Resource

/** A WebView request may outlive its navigator. Close once the last reader releases its lease. */
internal class ReaderResourceLifetime(private val release: () -> Unit) {
    private var closing = false
    private var active = 0

    fun close() {
        val releaseNow = synchronized(this) {
            if (closing) return
            closing = true
            active == 0
        }
        if (releaseNow) release()
    }

    fun <T> acquire(block: () -> T): T? = synchronized(this) {
        if (closing) null else block()
    }

    suspend fun <T> whileOpen(read: suspend () -> Try<T, ReadError>): Try<T, ReadError> {
        synchronized(this) {
            if (closing) return Try.failure(ReadError.UnsupportedOperation("Publication closed"))
            active++
        }
        return try {
            read()
        } finally {
            val last = synchronized(this) { --active == 0 && closing }
            if (last) release()
        }
    }
}

internal class ReaderResourceContainer(
    private val underlying: Container<Resource>
) : Container<Resource> by underlying {
    private val lifetime = ReaderResourceLifetime { underlying.close() }
    override val entries = underlying.entries.toSet()
    override fun iterator() = entries.iterator()
    override fun get(url: Url): Resource? = lifetime.acquire {
        val resource = underlying[url] ?: return@acquire null
        object : Resource by resource {
            override suspend fun length() = lifetime.whileOpen { resource.length() }
            override suspend fun read(range: LongRange?) = lifetime.whileOpen { resource.read(range) }
            override suspend fun properties() = lifetime.whileOpen { resource.properties() }
        }
    }
    override fun close() = lifetime.close()
}
