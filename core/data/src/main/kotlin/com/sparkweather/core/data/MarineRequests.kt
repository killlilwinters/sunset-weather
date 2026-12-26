package com.sparkweather.core.data

import android.content.Context
import java.io.IOException

/** A marine refusal must survive an app restart, but must never delay ordinary weather.
 * App and widget refreshes share this gate. Only the bookkeeping is serialised, never the GET. */
internal class MarineRequests(
    private val savedUntil: () -> Long,
    private val saveUntil: (Long) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var strikes = 0

    private fun held(now: Long) = isRequestHeld(savedUntil(), now)

    suspend fun <T> fetch(request: suspend () -> T): T? {
        if (synchronized(this) { held(clock()) }) return null
        try {
            val result = request()
            synchronized(this) {
                if (!held(clock())) strikes = 0
            }
            return result
        } catch (error: IOException) {
            if (error is OpenMeteoHttpException && error.code != 429 && error.code < 500 && error.retryAfterMs == null) throw error
            synchronized(this) {
                val now = clock()
                // A concurrent request may bring a longer, explicit Retry-After.
                if (!held(now)) {
                    saveUntil(now + retryDelayMs(++strikes, error, now))
                } else {
                    val named = namedWaitMs(error, now)
                    if (named != null && now + named > savedUntil()) saveUntil(now + named)
                }
            }
            throw error
        }
    }

    companion object {
        private var shared: MarineRequests? = null

        @Synchronized
        fun get(context: Context): MarineRequests = shared ?: run {
            val prefs = context.getSharedPreferences("requests", Context.MODE_PRIVATE)
            MarineRequests(
                savedUntil = { prefs.getLong("marine_until", 0L) },
                saveUntil = { prefs.edit().putLong("marine_until", it).apply() }
            ).also { shared = it }
        }
    }
}
