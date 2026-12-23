package jp.forestry.wptareachecker

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.*

data class WptPoint(
    val index: Int,
    val originalOrder: Int,
    val name: String,
    val lat: Double,
    val lon: Double,
    val x: Double, // 北方向 (m) EPSG:6676
    val y: Double, // 東方向 (m) EPSG:6676
    val fixType: String = "fix:-",
    val timeLabel: String = "--:--:--",
    val excluded: Boolean = false,
    val isDuplicateName: Boolean = false
)

data class SurveyResult(
    val points: List<WptPoint>,
    val activeCount: Int,
    val areaM2: Double,
    val areaHa: Double,
    val perimeterM: Double,
    val hasDuplicateName: Boolean
)

enum class SortMode {
    NAME_NATURAL, // 点名順（手動切替用）
    GPX_ORDER     // GPX出現順（既定）
}

object GeoUtils {
    // 平面直角座標系 第VIII系 (EPSG:6676) 原点: 北緯36度00分, 東経138度30分
    private const val LAT0_DEG = 36.0
    private const val LON0_DEG = 138.5
    private const val M0 = 0.9999
    private const val A = 6378137.0 // GRS80 長半径
    private const val INV_F = 298.257222101
    private const val F = 1.0 / INV_F
    private const val N = F / (2.0 - F)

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

    private data class RawWpt(
        val name: String,
        val lat: Double,
        val lon: Double,
        val fixType: String,
        val timeLabel: String
    )

    fun parseGpx(
        inputStream: InputStream,
        excludeLastTwo: Boolean = true,
        sortMode: SortMode = SortMode.GPX_ORDER
    ): List<WptPoint> {
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(inputStream, "UTF-8")

        val rawList = mutableListOf<RawWpt>()
        var eventType = parser.eventType
        var inWpt = false
        var currentLat = 0.0
        var currentLon = 0.0
        var currentName = ""
        var currentTimeRaw = ""
        var currentFixRaw = ""
        var currentFixModeRaw = ""
        var activeTag: String? = null

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfterLast(':').lowercase(Locale.ROOT)
                    if (tag == "wpt") {
                        inWpt = true
                        currentLat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                        currentLon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                        currentName = ""
                        currentTimeRaw = ""
                        currentFixRaw = ""
                        currentFixModeRaw = ""
                        activeTag = null
                    } else if (inWpt) {
                        activeTag = tag
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inWpt && activeTag != null) {
                        val txt = parser.text
                        when (activeTag) {
                            "name" -> currentName += txt
                            "time" -> currentTimeRaw += txt
                            "fix" -> currentFixRaw += txt
                            "fixmode" -> currentFixModeRaw += txt
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.substringAfterLast(':').lowercase(Locale.ROOT)
                    if (tag == "wpt" && inWpt) {
                        val label = currentName.trim().ifEmpty { "P${rawList.size + 1}" }
                        val fix = formatFixLabel(currentFixRaw, currentFixModeRaw)
                        val timeLbl = formatTimeJst(currentTimeRaw.trim())
                        rawList.add(RawWpt(label, currentLat, currentLon, fix, timeLbl))
                        inWpt = false
                        activeTag = null
                    } else if (inWpt && tag == activeTag) {
                        activeTag = null
                    }
                }
            }
            eventType = parser.next()
        }

        val nameCounts = rawList.map { normalizeKey(it.name) }.groupingBy { it }.eachCount()
        val total = rawList.size
        val basePoints = rawList.mapIndexed { idx, w ->
            val (x, y) = latLonToXY(w.lat, w.lon)
            val key = normalizeKey(w.name)
            val isDup = (nameCounts[key] ?: 0) >= 2
            val isTailExcluded = excludeLastTwo && total >= 5 && idx >= total - 2
            WptPoint(
                index = idx + 1,
                originalOrder = idx + 1,
                name = w.name,
                lat = w.lat,
                lon = w.lon,
                x = x,
                y = y,
                fixType = w.fixType,
                timeLabel = w.timeLabel,
                excluded = isTailExcluded,
                isDuplicateName = isDup
            )
        }

        return applySort(basePoints, sortMode)
    }

    private fun formatFixLabel(fixRaw: String, fixModeRaw: String): String {
        val f = fixRaw.trim().uppercase(Locale.ROOT)
        val m = fixModeRaw.trim().uppercase(Locale.ROOT)
        return when {
            f.contains("RTK") && f.contains("FLOAT") -> "fix:FLOAT"
            f.contains("RTK") || f == "FIX" -> "fix:FIX"
            f == "DGPS" || f == "DGNSS" || m.contains("DGNSS") || m.contains("DGPS") -> "fix:DGPS"
            f == "3D" -> "fix:3D"
            f == "2D" -> "fix:2D"
            f.isNotEmpty() -> "fix:$f"
            m.isNotEmpty() -> "fix:$m"
            else -> "fix:-"
        }
    }

    private fun formatTimeJst(raw: String): String {
        if (raw.isEmpty()) return "--:--:--"
        val cleaned = raw.replace(Regex("\\.(\\d+)"), "")
        val patterns = listOf(
            Pair("yyyy-MM-dd'T'HH:mm:ssXXX", null),
            Pair("yyyy-MM-dd'T'HH:mm:ss'Z'", "UTC")
        )
        for ((pattern, tzId) in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    if (tzId != null) timeZone = TimeZone.getTimeZone(tzId)
                }
                val date = sdf.parse(cleaned)
                if (date != null) {
                    val outFmt = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).apply {
                        timeZone = TimeZone.getTimeZone("Asia/Tokyo")
                    }
                    return outFmt.format(date)
                }
            } catch (_: Exception) {
            }
        }
        val tPart = raw.substringAfter('T', raw)
        return tPart.substringBefore('+').substringBefore('-').substringBefore('Z').take(8).ifEmpty { "--:--:--" }
    }

    fun applySort(points: List<WptPoint>, mode: SortMode): List<WptPoint> {
        val sorted = when (mode) {
            SortMode.GPX_ORDER -> points.sortedBy { it.originalOrder }
            SortMode.NAME_NATURAL -> points.sortedWith { a, b ->
                compareNaturalName(a.name, b.name).let { cmp ->
                    if (cmp != 0) cmp else a.originalOrder.compareTo(b.originalOrder)
                }
            }
        }
        return sorted.mapIndexed { idx, pt -> pt.copy(index = idx + 1) }
    }

    fun applyTailExclusion(points: List<WptPoint>): List<WptPoint> {
        if (points.size < 5) return points
        val maxOrder = points.maxOf { it.originalOrder }
        return points.map { pt ->
            val isTail = pt.originalOrder >= maxOrder - 1
            pt.copy(excluded = if (isTail) true else pt.excluded)
        }
    }

    private fun normalizeKey(name: String): String {
        return Normalizer.normalize(name, Normalizer.Form.NFKC)
            .trim()
            .uppercase(Locale.ROOT)
            .replace(".", "")
            .replace(" ", "")
    }

    private fun compareNaturalName(a: String, b: String): Int {
        val ka = normalizeKey(a)
        val kb = normalizeKey(b)

        val rankA = basePointRank(ka)
        val rankB = basePointRank(kb)
        if (rankA != rankB) return rankA.compareTo(rankB)

        val tokensA = tokenize(ka)
        val tokensB = tokenize(kb)
        val n = minOf(tokensA.size, tokensB.size)

        for (i in 0 until n) {
            val ta = tokensA[i]
            val tb = tokensB[i]
            val numA = ta.toLongOrNull()
            val numB = tb.toLongOrNull()
            if (numA != null && numB != null) {
                if (numA != numB) return numA.compareTo(numB)
            } else {
                val c = ta.compareTo(tb)
                if (c != 0) return c
            }
        }
        return tokensA.size.compareTo(tokensB.size)
    }

    private fun basePointRank(key: String): Int = when {
        key == "BP" || key == "B.P" || key == "始点" || key == "0" -> 0
        else -> 1
    }

    private fun tokenize(s: String): List<String> {
        val result = mutableListOf<String>()
        val buf = StringBuilder()
        var isDigitMode: Boolean? = null

        for (ch in s) {
            val d = ch.isDigit()
            if (isDigitMode == null || isDigitMode == d) {
                buf.append(ch)
                isDigitMode = d
            } else {
                result.add(buf.toString())
                buf.clear()
                buf.append(ch)
                isDigitMode = d
            }
        }
        if (buf.isNotEmpty()) result.add(buf.toString())
        return result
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
                sum += p1.y * p2.x - p2.y * p1.x
                perimeter += hypot(p2.x - p1.x, p2.y - p1.y)
            }
            area = abs(sum) * 0.5
        }

        return SurveyResult(
            points = points,
            activeCount = active.size,
            areaM2 = area,
            areaHa = area / 10000.0,
            perimeterM = perimeter,
            hasDuplicateName = points.any { it.isDuplicateName }
        )
    }
}
