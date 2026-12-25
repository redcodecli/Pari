package com.pari.assistant.phonecontrol

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.pari.assistant.core.memory.MemoryDao
import com.pari.assistant.core.memory.MemoryEntity
import com.pari.assistant.core.permissions.PariPermissionId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContextAndMemoryTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val memoryDao: MemoryDao,
    private val okHttpClient: OkHttpClient,
    private val json: Json,
) {
    @SuppressLint("MissingPermission")
    suspend fun getLocation(): JsonObject {
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCoarse) {
            return permissionDenied(PariPermissionId.LOCATION.code, "Location permission needed.")
        }
        return runCatching {
            val client = LocationServices.getFusedLocationProviderClient(context)
            val loc = client.lastLocation.await()
                ?: return err("Location unavailable right now. Make sure GPS is on.")
            buildJsonObject {
                put("status", "ok")
                put("lat", loc.latitude)
                put("lon", loc.longitude)
                put("accuracy_m", loc.accuracy)
            }
        }.getOrElse { err("Could not read location") }
    }

    /**
     * Fetches current weather via free keyless Open-Meteo API.
     */
    suspend fun getWeather(city: String): JsonObject = withContext(Dispatchers.IO) {
        val q = city.trim()
        if (q.isEmpty()) return@withContext err("City name is empty")
        return@withContext runCatching {
            val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=${
                URLEncoder.encode(q, "UTF-8")
            }&count=1"
            val geoReq = Request.Builder().url(geoUrl).get().build()
            val geoBody = okHttpClient.newCall(geoReq).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext err("Weather lookup failed")
                resp.body?.string().orEmpty()
            }
            val first = json.parseToJsonElement(geoBody).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return@withContext err("City '$q' not found")
            val lat = first["latitude"]?.jsonPrimitive?.doubleOrNull ?: return@withContext err("City coordinates missing")
            val lon = first["longitude"]?.jsonPrimitive?.doubleOrNull ?: return@withContext err("City coordinates missing")
            val resolvedName = first["name"]?.jsonPrimitive?.content ?: q

            val wUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,weather_code"
            val wReq = Request.Builder().url(wUrl).get().build()
            val wBody = okHttpClient.newCall(wReq).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext err("Weather forecast failed")
                resp.body?.string().orEmpty()
            }
            val current = json.parseToJsonElement(wBody).jsonObject["current"]?.jsonObject
                ?: return@withContext err("Weather data missing")
            val tempC = current["temperature_2m"]?.jsonPrimitive?.content ?: "?"
            val humidity = current["relative_humidity_2m"]?.jsonPrimitive?.content ?: "?"
            buildJsonObject {
                put("status", "ok")
                put("city", resolvedName)
                put("temperature_c", tempC)
                put("humidity_pct", humidity)
                put("message", "$resolvedName is ${tempC}°C with $humidity% humidity.")
            }
        }.getOrElse { err("Unable to fetch weather right now") }
    }

    suspend fun rememberFact(fact: String): JsonObject {
        val clean = fact.trim()
        if (clean.isEmpty()) return err("Fact cannot be empty")
        memoryDao.insert(MemoryEntity(fact = clean))
        return ok("Saved to memory: $clean")
    }

    suspend fun recall(query: String): JsonObject {
        val rows = if (query.isBlank()) memoryDao.getRecent(10) else memoryDao.search(query.trim())
        if (rows.isEmpty()) return ok("No matching memories saved yet")
        return buildJsonObject {
            put("status", "ok")
            put("memories", buildJsonArray {
                rows.forEach { add(buildJsonObject { put("fact", it.fact) }) }
            })
        }
    }

    suspend fun recentFactsForPersona(): List<String> =
        runCatching { memoryDao.getRecent(20).map { it.fact } }.getOrDefault(emptyList())
}
