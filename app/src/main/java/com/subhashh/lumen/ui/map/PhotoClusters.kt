package com.subhashh.lumen.ui.map

import com.subhashh.lumen.data.GeoPoint
import com.subhashh.lumen.data.LocatedMedia
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

internal data class PhotoCluster(val point: GeoPoint, val cover: LocatedMedia, val members: List<LocatedMedia>)

/** Decides membership in Web Mercator pixels at the current zoom. Each file has one cluster. */
internal fun clusterPhotos(photos: List<LocatedMedia>, zoom: Double, centerLongitude: Double): List<PhotoCluster> {
    val worldSize = 512.0 * 2.0.pow(floor(zoom).coerceIn(0.0, 22.0))
    val cells = photos.groupBy { photo ->
        val point = photo.point
        val longitude = wrapLongitude(point.longitude - centerLongitude) + centerLongitude
        val x = (longitude + 180.0) / 360.0
        val latitude = point.latitude.coerceIn(-85.0511288, 85.0511288) * PI / 180.0
        val y = 0.5 - ln(tan(PI / 4.0 + latitude / 2.0)) / (2.0 * PI)
        floor(x * worldSize / ClusterPixels).toInt() to floor(y * worldSize / ClusterPixels).toInt()
    }
    val recent = compareBy<LocatedMedia>({ it.item.takenAt }, { it.item.id })
    return cells.values.map { members ->
        val cover = members.maxWith(recent)
        val latitude = members.sumOf { it.point.latitude } / members.size
        val longitude = centerLongitude + members.sumOf { wrapLongitude(it.point.longitude - centerLongitude) } / members.size
        PhotoCluster(GeoPoint(latitude, wrapLongitude(longitude)), cover, members)
    }
}

internal fun wrapLongitude(value: Double): Double = value - 360.0 * floor((value + 180.0) / 360.0)

private const val ClusterPixels = 72
