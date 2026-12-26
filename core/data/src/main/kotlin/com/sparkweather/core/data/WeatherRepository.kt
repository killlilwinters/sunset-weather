package com.sparkweather.core.data

import android.content.Context
import android.util.Log
import com.sparkweather.core.model.DefaultLocations
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WaveForecast
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

class WeatherRepository(
    context: Context,
    private val cache: WeatherCacheDatabase = WeatherCacheDatabase.get(context),
    private val client: OpenMeteoClient = OpenMeteoClient(),
    private val sunCalc: SunCalcService = SunCalcService(),
    val locationProvider: DeviceLocationProvider = DeviceLocationProvider(context)
) {
    private val app = context.applicationContext
    private val assets = app.assets
    private val listWrites = Mutex()
    private val airportIndex by lazy {
        assets.open("airports.tsv").bufferedReader().useLines { AirportIndex(it) }
    }

    suspend fun getSavedLocations(): List<SavedLocation> = cache.getSavedLocations()

    suspend fun upsertLocation(location: SavedLocation) = cache.upsertLocation(location)

    /** Makes the stored list exactly [locations], in this order. */
    suspend fun saveLocationList(locations: List<SavedLocation>) =
        listWrites.withLock { cache.replaceLocations(locations) }

    /** As fetched, apart from the sun and moon: read it for the present with [readAt] before showing it. */
    suspend fun loadCachedOrClearSky(location: SavedLocation): WeatherSnapshot =
        cache.getSnapshot(location.id)?.let(::withSkyOfNow) ?: clearSky(location)

    /** The stored forecast if it is newer than one fetched at [thanMs]: the widgets fetch too. */
    suspend fun loadNewer(location: SavedLocation, thanMs: Long): WeatherSnapshot? {
        if ((cache.getFetchedAt(location.id) ?: return null) <= thanMs) return null
        return cache.getSnapshot(location.id)?.let(::withSkyOfNow)
    }

    /** [snapshot] with the sun and moon of this moment, worked out on the phone. */
    fun withSkyOfNow(snapshot: WeatherSnapshot): WeatherSnapshot {
        // A city without a forecast is nothing but its sky
        if (snapshot.fetchedAtEpochMs <= 0L) return clearSky(snapshot.location)
        val place = snapshot.location
        return snapshot.copy(
            astronomy = sunCalc.compute(place.latitude, place.longitude, place.timezoneId),
            sunEvents = sunCalc.sunEvents(place.latitude, place.longitude, place.timezoneId)
        )
    }

    fun clearSky(location: SavedLocation): WeatherSnapshot = clearSky(location, sunCalc)

    private suspend fun wavesFor(location: SavedLocation): WaveForecast? {
        try {
            val previous = cache.getSnapshot(location.id)?.waves
            if (previous?.reusableAt(location, System.currentTimeMillis()) == true) return previous
            return MarineRequests.get(app).fetch {
                client.fetchMarine(location.latitude, location.longitude)
                    .near(location.latitude, location.longitude, System.currentTimeMillis())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Optional marine data must not prevent a weather update. Expired hours are never shown.
            Log.w(TAG, "Marine forecast unavailable", e)
            return null
        }
    }

    suspend fun refresh(location: SavedLocation): Result<WeatherSnapshot> = runCatching {
        coroutineScope {
            val forecastDeferred = async {
                client.fetchForecast(location.latitude, location.longitude)
            }
            val aqiDeferred = async {
                client.fetchAirQuality(location.latitude, location.longitude)
            }
            val waves = async(Dispatchers.IO) { wavesFor(location) }
            val forecast = forecastDeferred.await()
            val aqi = aqiDeferred.await()
            val tz = forecast.timezone?.ifBlank { location.timezoneId } ?: location.timezoneId
            val astronomy = sunCalc.compute(location.latitude, location.longitude, tz)
            val snapshot = client.toSnapshot(
                location = location,
                forecast = forecast,
                astronomy = astronomy,
                airQuality = aqi,
                fetchedAtEpochMs = System.currentTimeMillis()
            ).copy(sunEvents = sunCalc.sunEvents(location.latitude, location.longitude, tz), waves = waves.await())
            cache.saveSnapshot(snapshot)
            // The list may have been reordered, or this place removed, while the request ran
            cache.updateLocation(snapshot.location)
            Log.i(
                TAG,
                "Live update ${snapshot.location.name}: ${snapshot.current.tempC}°C " +
                    "${snapshot.current.conditionLabel}, AQI=${snapshot.airQuality?.europeanAqi}, " +
                    "hourly=${snapshot.hourly.size}, daily=${snapshot.daily.size}"
            )
            snapshot
        }
    }.onFailure { err ->
        // A screen that closed has not been refused anything
        if (err is CancellationException) throw err
        Log.w(TAG, "Refresh failed for ${location.name}: ${err.message}", err)
    }

    suspend fun refreshCurrentGpsLocation(): SavedLocation? {
        val gps = locationProvider.fetchCurrentLocation() ?: return null
        cache.upsertLocation(gps)
        return gps
    }

    /**
     * Airports straight from the bundled list, then the same merged with Open-Meteo's cities.
     * Without a network the airports remain and the result says cities are unavailable.
     */
    fun search(query: String): Flow<SearchResults> = flow {
        val airports = airportIndex.search(query)
        emit(SearchResults(AirportIndex.merge(query, emptyList(), airports), isLoading = true))
        delay(SEARCH_DEBOUNCE_MS)
        val cities = try {
            client.searchLocations(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "City search failed: ${e.message}")
            null
        }
        emit(
            SearchResults(
                items = AirportIndex.merge(query, cities.orEmpty(), airports),
                isLoading = false,
                citiesUnavailable = cities == null
            )
        )
    }.flowOn(Dispatchers.Default)

    companion object {
        private const val TAG = "SparkData"
        private const val SEARCH_DEBOUNCE_MS = 200L
    }
}

/**
 * For a city whose weather is not known yet: an empty sky, with the sun or moon where they really
 * are. Its figures are stand-ins that must not be shown, which `isLive = false` tells.
 */
internal fun clearSky(location: SavedLocation, sunCalc: SunCalcService, at: Instant = Instant.now()): WeatherSnapshot {
    val astronomy = sunCalc.compute(location.latitude, location.longitude, location.timezoneId, at)
    val condition = if (astronomy.solarElevationDeg > SUNRISE_ELEVATION_DEG) {
        WeatherCondition.CLEAR_DAY
    } else {
        WeatherCondition.CLEAR_NIGHT
    }
    return DefaultLocations.fallbackSnapshot(location, condition).copy(astronomy = astronomy)
}
