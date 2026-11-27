package com.subhashh.lumen.data

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.cos
import kotlinx.coroutines.CancellationException

internal data class PlaceLabel(val title: String, val subtitle: String? = null, val admin: ChinaPlaces.Name? = null)

/**
 * Offline reverse geocoding: nearest town of 5,000+ people from a bundled GeoNames table
 * (assets/places.tsv, see tools/places). No network, so photo locations never leave the device.
 */
object PlaceLookup {

    private class Table(
        val lat: FloatArray,
        val lon: FloatArray,
        val name: Array<String>,
        val region: IntArray,
        val country: Array<String>,
        val regions: Array<String>,
    )

    private val mutex = Mutex()
    private var table: Table? = null
    private val chinaMutex = Mutex()
    private var china: ChinaPlaces? = null
    private data class Query(val point: GeoPoint, val locale: Locale)
    private data class Place(val label: PlaceLabel?)
    private val names = LruCache<Query, Place>(256)

    /** Chinese administrative names from polygons where covered; the global gazetteer elsewhere. */
    suspend fun describe(context: Context, point: GeoPoint): String? =
        label(context, point)?.let { it.admin?.display() ?: it.title }

    internal suspend fun label(context: Context, point: GeoPoint): PlaceLabel? = withContext(Dispatchers.Default) {
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val key = Query(point, locale)
        names.get(key)?.let { return@withContext it.label }
        val simplifiedChinese = locale.language == "zh" && locale.script != "Hant" &&
            (locale.script == "Hans" || locale.country !in listOf("HK", "MO", "TW"))
        val admin = if (simplifiedChinese) chineseAdmin(context, point) else null
        val label = admin?.label()
            ?: nearby(context, point, locale, excludeMainland = simplifiedChinese)?.let { PlaceLabel(it) }
        names.put(key, Place(label))
        label
    }

    internal suspend fun chineseAdmin(context: Context, point: GeoPoint): ChinaPlaces.Name? =
        withContext(Dispatchers.Default) {
            if (ChinaPlaces.covers(point)) chinaTable(context).find(point) else null
        }

    internal suspend fun groupChineseMedia(context: Context, media: List<LocatedMedia>): List<AdministrativePhotos> =
        withContext(Dispatchers.Default) {
            if (media.none { ChinaPlaces.covers(it.point) }) return@withContext emptyList()
            val index = chinaTable(context)
            val grouped = LinkedHashMap<ChinaPlaces.Name, MutableList<LocatedMedia>>()
            for (photo in media) {
                ensureActive()
                val name = index.find(photo.point) ?: continue
                grouped.getOrPut(name, ::ArrayList).add(photo)
            }
            grouped.map { (name, photos) -> AdministrativePhotos(name, photos) }
        }

    internal suspend fun localOutlines(context: Context, point: GeoPoint): String? =
        withContext(Dispatchers.Default) {
            if (!ChinaPlaces.covers(point)) return@withContext null
            try {
                chinaTable(context).outlines(point)
            } catch (error: CancellationException) {
                throw error
            } catch (_: java.io.IOException) {
                null
            }
        }

    private suspend fun chinaTable(context: Context): ChinaPlaces = chinaMutex.withLock {
        china ?: withContext(Dispatchers.IO) {
            context.assets.open("china-admin.lcnb").use(ChinaPlaces::read)
        }.also { china = it }
    }

    private suspend fun nearby(context: Context, point: GeoPoint, locale: Locale, excludeMainland: Boolean): String? {
        val t = load(context)
        if (t.lat.isEmpty()) return null

        val cosLat = cos(Math.toRadians(point.latitude)).toFloat()
        val lat = point.latitude.toFloat()
        val lon = point.longitude.toFloat()
        var best = -1
        var bestDistance = Float.MAX_VALUE
        for (i in t.lat.indices) {
            val dLat = t.lat[i] - lat
            var dLon = t.lon[i] - lon
            if (dLon > 180f) dLon -= 360f else if (dLon < -180f) dLon += 360f
            dLon *= cosLat
            val d = dLat * dLat + dLon * dLon
            if (d < bestDistance) {
                bestDistance = d
                best = i
            }
        }

        val km = kotlin.math.sqrt(bestDistance) * KmPerDegree
        if (best < 0 || km > MaxDistanceKm || (excludeMainland && t.country[best] == "CN")) return null
        val country = Locale.Builder().setRegion(t.country[best]).build().getDisplayCountry(locale)
        val region = t.regions[t.region[best]]
        val parts = if (km <= TownRadiusKm) listOf(t.name[best], region, country) else listOf(region, country)
        return parts.filter { it.isNotBlank() }.distinct().joinToString(", ")
    }

    private suspend fun load(context: Context): Table = mutex.withLock {
        table ?: withContext(Dispatchers.IO) { parse(context) }.also { table = it }
    }

    private fun parse(context: Context): Table =
        context.assets.open("places.tsv").bufferedReader().useLines { lines ->
            val it = lines.iterator()
            val (regionCount, placeCount) = it.next().split('\t').map(String::toInt)
            val regions = Array(regionCount) { _ -> it.next() }
            val lat = FloatArray(placeCount)
            val lon = FloatArray(placeCount)
            val name = arrayOfNulls<String>(placeCount)
            val region = IntArray(placeCount)
            val country = arrayOfNulls<String>(placeCount)
            for (i in 0 until placeCount) {
                val f = it.next().split('\t')
                lat[i] = f[0].toFloat()
                lon[i] = f[1].toFloat()
                name[i] = f[2]
                region[i] = f[3].toInt()
                country[i] = f[4]
            }
            @Suppress("UNCHECKED_CAST")
            Table(lat, lon, name as Array<String>, region, country as Array<String>, regions)
        }

    private const val KmPerDegree = 111.2f

    /** Beyond this, name the region rather than a town the photo wasn't really in. */
    private const val TownRadiusKm = 25f

    /** Open sea or remote areas: no name at all. */
    private const val MaxDistanceKm = 300f
}
