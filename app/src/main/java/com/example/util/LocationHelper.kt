package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class ResolvedCityCountry(
    val city: String,
    val country: String
)

object LocationAndCameraHelper {

    fun createCameraCaptureUri(context: Context): Uri {
        val dir = File(context.cacheDir, "camera_photos").apply {
            if (!exists()) mkdirs()
        }
        val imageFile = File(dir, "sparkmeet_photo_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            imageFile
        )
    }

    @SuppressLint("MissingPermission")
    suspend fun resolveLastKnownCityCountry(context: Context): ResolvedCityCountry? {
        return withContext(Dispatchers.IO) {
            runCatching {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                    ?: return@runCatching null
                val providers = listOf(
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER,
                    LocationManager.GPS_PROVIDER
                )
                var bestLocation: Location? = null
                for (provider in providers) {
                    val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
                    if (loc != null && (bestLocation == null || loc.time > bestLocation.time)) {
                        bestLocation = loc
                    }
                }
                val location = bestLocation ?: return@runCatching null
                if (!Geocoder.isPresent()) return@runCatching null
                val geocoder = Geocoder(context, Locale.getDefault())
                @Suppress("DEPRECATION")
                val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    runCatching { geocoder.getFromLocation(location.latitude, location.longitude, 1) }.getOrNull()
                } else {
                    geocoder.getFromLocation(location.latitude, location.longitude, 1)
                }
                val addr = addresses?.firstOrNull() ?: return@runCatching null
                val city = addr.locality
                    ?.takeIf { it.isNotBlank() }
                    ?: addr.subAdminArea?.takeIf { it.isNotBlank() }
                    ?: addr.adminArea?.takeIf { it.isNotBlank() }
                    ?: ""
                val country = addr.countryName?.trim().orEmpty()
                if (city.isBlank() && country.isBlank()) null
                else ResolvedCityCountry(city = city, country = country)
            }.getOrNull()
        }
    }
}
