package jp.forestry.wptareachecker

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import kotlin.math.*

data class WptPoint(
    val index: Int,
    val name: String,
    val lat: Double,
    val lon: Double,
    val x: Double, // 北方向 (m) EPSG:6676
    val y: Double, // 東方向 (m) EPSG:6676
    val excluded: Boolean = false
)

data class SurveyResult(
    val points: List<WptPoint>,
    val activeCount: Int,
    val areaM2: Double,
    val areaHa: Double,
    val perimeterM: Double,
    val closingDiffsM: List<Pair<String, Double>>
)

object GeoUtils {
    // 平面直角座標系 第VIII系 (EPSG:6676) 原点: 北緯36度00分, 東経138度30分
    private const val LAT0_DEG = 36.0
    private const val LON0_DEG = 138.5
    private const val M0 = 0.9999
    private const val A = 6378137.0 // GRS80 長半径
    private const val INV_F = 298.257222101
    private const val F = 1.0 / INV_F
    private const val N = F / (2.0 - F)

    /**
     * 国土地理院 河瀬和重氏の計算式に基づく 緯度経度(WGS84/JGD2011) -> 平面直角座標(m) 変換
     * 戻り値: Pair(x: 北方向m, y: 東方向m)
     */
    fun latLonToXY(latDeg: Double, lonDeg: Double): Pair<Double, Double> {
        val phi = Math.toRadians(latDeg)
        val lam = Math.toRadians(lonDeg)
        val phi0 = Math.toRadians(LAT0_DEG)
        val lam0 = Math.toRadians(LON0_DEG)

        val n = N
        val n2 = n * n
        val n3 = n2 * n
        val n4 = n3 * n

        val a0 = 1.0 + n2 / 4.0 + n4 / 64.0
        val a2 = -1.5 * (n - n3 / 8.0)
        val a4 = (15.0 / 16.0) * (n2 - n4 / 4.0)
        val a6 = -(35.0 / 48.0) * n3
        val a8 = (315.0 / 512.0) * n4

        val sBar = (M0 * A / (1.0 + n)) * (
            a0 * phi0 + a2 * sin(2.0 * phi0) + a4 * sin(4.0 * phi0) + a6 * sin(6.0 * phi0) + a8 * sin(8.0 * phi0)
        )
        val aBar = (M0 * A / (1.0 + n)) * a0

        val alpha1 = 0.5 * n - (2.0 / 3.0) * n2 + (5.0 / 16.0) * n3
        val alpha2 = (13.0 / 48.0) * n2 - (3.0 / 5.0) * n3
        val alpha3 = (61.0 / 240.0) * n3

        val t = sinh(
            atanh(sin(phi)) - (2.0 * sqrt(n) / (1.0 + n)) * atanh((2.0 * sqrt(n) / (1.0 + n)) * sin(phi))
        )
        val tBar = sqrt(1.0 + t * t)

        val dLam = lam - lam0
        val xi = atan(t / cos(dLam))
        val eta = atanh(sin(dLam) / tBar)

        val x = aBar * (
            xi +
                alpha1 * sin(2.0 * xi) * cosh(2.0 * eta) +
                alpha2 * sin(4.0 * xi) * cosh(4.0 * eta) +
                alpha3 * sin(6.0 * xi) * cosh(6.0 * eta)
        ) - sBar

        val y = aBar * (
            eta +
                alpha1 * cos(2.0 * xi) * sinh(2.0 * eta) +
                alpha2 * cos(4.0 * xi) * sinh(4.0 * eta) +
                alpha3 * cos(6.0 * xi) * sinh(6.0 * eta)
        )

        return Pair(x, y)
    }

    fun parseGpx(inputStream: InputStream, excludeLastTwo: Boolean = true): List<WptPoint> {
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(inputStream, "UTF-8")

        val rawList = mutableListOf<Triple<String, Double, Double>>()
        var eventType = parser.eventType
        var inWpt = false
        var currentLat = 0.0
        var currentLon = 0.0
        var currentName = ""
        var inName = false

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase()) {
                        "wpt" -> {
                            inWpt = true
                            currentLat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                            currentLon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                            currentName = ""
                        }
                        "name" -> if (inWpt) inName = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inWpt && inName) {
                        currentName += parser.text
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name.lowercase()) {
                        "name" -> inName = false
                        "wpt" -> {
                            if (inWpt) {
                                val label = currentName.trim().ifEmpty { "P${rawList.size + 1}" }
                                rawList.add(Triple(label, currentLat, currentLon))
                                inWpt = false
                            }
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        val total = rawList.size
        return rawList.mapIndexed { idx, (name, lat, lon) ->
            val (x, y) = latLonToXY(lat, lon)
            val isExcluded = excludeLastTwo && total >= 5 && idx >= total - 2
            WptPoint(
                index = idx + 1,
                name = name,
                lat = lat,
                lon = lon,
                x = x,
                y = y,
                excluded = isExcluded
            )
        }
    }

    fun calculate(points: List<WptPoint>): SurveyResult {
        val active = points.filter { !it.excluded }
        var area = 0.0
        var perimeter = 0.0

        if (active.size >= 3) {
            var sum = 0.0
            for (i in active.indices) {
                val p1 = active[i]
                val p2 = active[(i + 1) % active.size]
                // Shoelace formula (x=North, y=East)
                sum += p1.y * p2.x - p2.y * p1.x
                perimeter += hypot(p2.x - p1.x, p2.y - p1.y)
            }
            area = abs(sum) * 0.5
        }

        val bp = active.firstOrNull()
        val closingDiffs = if (bp != null) {
            points.filter { it.excluded }.map { ex ->
                val dist = hypot(ex.x - bp.x, ex.y - bp.y)
                Pair(ex.name, dist)
            }
        } else emptyList()

        return SurveyResult(
            points = points,
            activeCount = active.size,
            areaM2 = area,
            areaHa = area / 10000.0,
            perimeterM = perimeter,
            closingDiffsM = closingDiffs
        )
    }
}
