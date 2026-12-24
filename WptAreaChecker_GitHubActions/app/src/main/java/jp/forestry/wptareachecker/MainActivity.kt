package jp.forestry.wptareachecker

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Xml
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFF6F7F8)) {
                    WptAreaScreen()
                }
            }
        }
    }
}

private data class RawGpxWpt(
    val seq: Int,
    val name: String,
    val lat: Double?,
    val lon: Double?,
    val ele: Double?,
    val time: String,
    val cmt: String,
    val fix: String
)

private fun formatFloor(value: Double, scale: Int): String {
    if (!value.isFinite() || value <= 0.0) {
        return if (scale <= 0) "0" else "0." + "0".repeat(scale)
    }
    val bd = BigDecimal.valueOf(value).setScale(scale, RoundingMode.FLOOR)
    return bd.toPlainString()
}

private fun formatDateTimeLabel(raw: String): String {
    val normalized = raw
        .replace('：', ':')
        .replace('－', '-')
        .replace('／', '/')
        .trim()
    if (normalized.isEmpty()) return ""

    Regex("""(\d{4}-\d{2}-\d{2})[T\s]+(\d{1,2}:\d{2}(?::\d{2})?)""").find(normalized)?.let { m ->
        return "${m.groupValues[1]} ${padTime(m.groupValues[2])}"
    }
    Regex("""(\d{4}/\d{1,2}/\d{1,2})[T\s]+(\d{1,2}:\d{2}(?::\d{2})?)""").find(normalized)?.let { m ->
        return "${m.groupValues[1].replace('/', '-')} ${padTime(m.groupValues[2])}"
    }
    Regex("""(\d{4})年(\d{1,2})月(\d{1,2})日[T\s]*(\d{1,2}:\d{2}(?::\d{2})?)?""").find(normalized)?.let { m ->
        val y = m.groupValues[1]
        val mo = m.groupValues[2].padStart(2, '0')
        val d = m.groupValues[3].padStart(2, '0')
        val t = m.groupValues[4].takeIf { it.isNotBlank() }?.let { " ${padTime(it)}" } ?: ""
        return "$y-$mo-$d$t"
    }
    return normalized
}

private fun padTime(time: String): String {
    val parts = time.split(':')
    val h = parts.getOrNull(0)?.padStart(2, '0') ?: "00"
    val m = parts.getOrNull(1)?.padStart(2, '0') ?: "00"
    val s = parts.getOrNull(2)?.padStart(2, '0')
    return if (s != null) "$h:$m:$s" else "$h:$m"
}

private fun extractGpxWpts(input: InputStream): List<RawGpxWpt> {
    val list = mutableListOf<RawGpxWpt>()
    val parser = Xml.newPullParser()
    parser.setInput(input, "UTF-8")

    var event = parser.eventType
    var inWpt = false
    var inExtensions = false
    var currentTag: String? = null
    var seq = 0
    var lat: Double? = null
    var lon: Double? = null
    var ele: Double? = null
    var time = ""
    var name = ""
    var cmt = ""
    var fix = ""

    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> {
                val tag = parser.name
                if (tag == "wpt") {
                    inWpt = true
                    inExtensions = false
                    seq++
                    lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                    lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                    ele = null
                    time = ""
                    name = ""
                    cmt = ""
                    fix = ""
                } else if (inWpt && tag == "extensions") {
                    inExtensions = true
                } else if (inWpt && !inExtensions) {
                    currentTag = tag
                }
            }
            XmlPullParser.TEXT -> {
                if (inWpt && !inExtensions && currentTag != null) {
                    val text = parser.text.trim()
                    if (text.isNotEmpty()) {
                        when (currentTag) {
                            "ele" -> ele = text.toDoubleOrNull()
                            "time" -> time = text
                            "name" -> name = text
                            "cmt" -> cmt = text
                            "fix" -> fix = text
                        }
                    }
                }
            }
            XmlPullParser.END_TAG -> {
                val tag = parser.name
                if (tag == "extensions") {
                    inExtensions = false
                } else if (tag == "wpt") {
                    list.add(
                        RawGpxWpt(
                            seq = seq,
                            name = name,
                            lat = lat,
                            lon = lon,
                            ele = ele,
                            time = time,
                            cmt = cmt,
                            fix = fix
                        )
                    )
                    inWpt = false
                    currentTag = null
                } else if (tag == currentTag) {
                    currentTag = null
                }
            }
        }
        event = parser.next()
    }
    return list
}

private fun mergeGpxRecords(points: List<WptPoint>, rawWpts: List<RawGpxWpt>): List<WptPoint> {
    if (points.isEmpty() || rawWpts.isEmpty()) return points
    val used = BooleanArray(rawWpts.size)

    return points.mapIndexed { idx, pt ->
        var matchIdx = -1
        if (pt.lat != 0.0 || pt.lon != 0.0) {
            var bestScore = Double.MAX_VALUE
            for (i in rawWpts.indices) {
                if (used[i]) continue
                val r = rawWpts[i]
                if (r.lat != null && r.lon != null) {
                    val dist = abs(r.lat - pt.lat) + abs(r.lon - pt.lon)
                    val nameBonus = if (r.name == pt.name) 0.0 else 0.0005
                    val score = dist + nameBonus
                    if (dist < 0.00005 && score < bestScore) {
                        bestScore = score
                        matchIdx = i
                    }
                }
            }
        }
        if (matchIdx < 0) {
            matchIdx = rawWpts.indexOfFirst { !used[it.seq - 1] && it.seq == pt.originalOrder }
        }
        if (matchIdx < 0) {
            matchIdx = rawWpts.indexOfFirst { !used[it.seq - 1] && it.name == pt.name }
        }
        if (matchIdx < 0 && idx < rawWpts.size && !used[idx]) {
            matchIdx = idx
        }

        if (matchIdx >= 0) {
            used[matchIdx] = true
            val r = rawWpts[matchIdx]
            val formattedTime = formatDateTimeLabel(r.time.ifBlank { pt.timeLabel })
            val mergedLat = if (pt.lat != 0.0) pt.lat else (r.lat ?: 0.0)
            val mergedLon = if (pt.lon != 0.0) pt.lon else (r.lon ?: 0.0)
            pt.copy(
                timeLabel = formattedTime,
                lat = mergedLat,
                lon = mergedLon
            )
        } else {
            pt.copy(timeLabel = formatDateTimeLabel(pt.timeLabel))
        }
    }
}

private fun loadSurveyPoints(
    context: Context,
    uri: Uri,
    displayName: String,
    sortMode: SortMode
): List<WptPoint> {
    return if (displayName.endsWith(".gpkg", ignoreCase = true)) {
        GpkgManager.importPoints(context, uri, sortMode).map {
            it.copy(timeLabel = formatDateTimeLabel(it.timeLabel))
        }
    } else {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: ByteArray(0)
        val parsed = ByteArrayInputStream(bytes).use { stream ->
            GeoUtils.parseGpx(stream, excludeLastTwo = true, sortMode = sortMode)
        }
        val rawWpts = ByteArrayInputStream(bytes).use { stream ->
            runCatching { extractGpxWpts(stream) }.getOrDefault(emptyList())
        }
        mergeGpxRecords(parsed, rawWpts)
    }
}

@Composable
fun WptAreaScreen() {
    val context = LocalContext.current
    var fileName by remember { mutableStateOf("未選択") }
    var lastLoadedUri by remember { mutableStateOf<Uri?>(null) }
    var lastExportBaseName by remember { mutableStateOf("points_6676") }
    var sortMode by remember { mutableStateOf(SortMode.GPX_ORDER) }
    var points by remember { mutableStateOf<List<WptPoint>>(emptyList()) }
    var scale by remember { mutableStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var splitRatio by remember { mutableStateOf(0.55f) }
    var showBuffer3m by remember { mutableStateOf(true) }
    val result = remember(points) { GeoUtils.calculate(points) }

    val activePoints = remember(points) { points.filter { !it.excluded } }
    val excludedCount = remember(points) { points.count { it.excluded } }
    val dgpsCount = remember(activePoints) {
        activePoints.count { it.fixType.contains("DGPS", ignoreCase = true) || it.fixType.contains("FIX", ignoreCase = true) }
    }
    val fix3dCount = remember(activePoints) {
        activePoints.count {
            it.fixType.contains("3D", ignoreCase = true) &&
                !it.fixType.contains("DGPS", ignoreCase = true)
        }
    }
    val avgEdgeM = remember(activePoints, result.perimeterM) {
        if (activePoints.size >= 2) result.perimeterM / activePoints.size else 0.0
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val newScale = (scale * zoomChange).coerceIn(0.5f, 8f)
        scale = newScale
        panOffset += panChange
    }

    fun reloadCurrentUri() {
        val uri = lastLoadedUri ?: return
        try {
            val displayName = queryDisplayName(context, uri) ?: fileName.ifBlank { "survey_wpt.gpx" }
            fileName = displayName
            lastExportBaseName = displayName.substringBeforeLast('.') + "_6676"
            points = loadSurveyPoints(context, uri, displayName, sortMode)
            scale = 1f
            panOffset = Offset.Zero
            Toast.makeText(context, "再読込完了: ${points.size}点", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "再読込エラー: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    val gpkgExporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/geopackage+sqlite3")
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val count = GpkgManager.exportActivePoints(context, uri, points)
                Toast.makeText(context, "GPKG出力完了: 有効${count}点", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "GPKG出力エラー: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val displayName = queryDisplayName(context, uri) ?: "survey_wpt.gpx"
                fileName = displayName
                lastLoadedUri = uri
                lastExportBaseName = displayName.substringBeforeLast('.') + "_6676"
                points = loadSurveyPoints(context, uri, displayName, sortMode)
                scale = 1f
                panOffset = Offset.Zero
                Toast.makeText(context, "読込完了: ${points.size}点", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "読込エラー: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        // 1行目: ファイル名 + 読込 + 再読込 + GPKG出力 + 並び替え切替
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = fileName,
                fontSize = 11.sp,
                color = Color(0xFF4B5563),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Text("読込", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            FilledTonalButton(
                onClick = { reloadCurrentUri() },
                enabled = lastLoadedUri != null,
                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Text("再読込", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            FilledTonalButton(
                onClick = { gpkgExporter.launch("$lastExportBaseName.gpkg") },
                enabled = activePoints.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Text("GPKG", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            CompactSortToggle(
                label = "GPX",
                selected = sortMode == SortMode.GPX_ORDER,
                onClick = {
                    sortMode = SortMode.GPX_ORDER
                    if (points.isNotEmpty()) {
                        points = GeoUtils.applySort(points, SortMode.GPX_ORDER)
                    }
                }
            )
            CompactSortToggle(
                label = "点名",
                selected = sortMode == SortMode.NAME_NATURAL,
                onClick = {
                    sortMode = SortMode.NAME_NATURAL
                    if (points.isNotEmpty()) {
                        points = GeoUtils.applySort(points, SortMode.NAME_NATURAL)
                    }
                }
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 2行目: 面積ha(主) / m²・外周長 / 点数・fix内訳・平均辺長 (EPSG:6676)
        val haFloorText = formatFloor(result.areaHa, 4)
        val m2FloorText = formatFloor(result.areaM2, 1)
        val periFloorText = formatFloor(result.perimeterM, 1)
        val avgEdgeText = formatFloor(avgEdgeM, 1)

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1.25f)) {
                        Text(
                            "面積 ha (EPSG:6676)",
                            fontSize = 9.sp,
                            color = Color(0xFF6B7280),
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            "$haFloorText ha",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1B4332),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.End
                    ) {
                        Text(
                            "$m2FloorText m²",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF111827),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "外周 $periFloorText m",
                            fontSize = 10.sp,
                            color = Color(0xFF4B5563),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (result.hasDuplicateName) {
                        Text(
                            "重複",
                            fontSize = 10.sp,
                            color = Color(0xFFB91C1C),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .background(Color(0xFFFEE2E2), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "有効 ${activePoints.size}/${points.size}点 (除外 $excludedCount)  平均辺 $avgEdgeText m",
                        fontSize = 9.sp,
                        color = Color(0xFF4B5563),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "DGPS:$dgpsCount  3D:$fix3dCount",
                        fontSize = 9.sp,
                        color = Color(0xFF374151),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 可変スプリッター領域（図面表示部 + ドラッグ仕切り + 測点一覧）
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val dividerHeight = 20.dp
            val usableHeight = (maxHeight - dividerHeight).coerceAtLeast(120.dp)
            val mapHeight = (usableHeight * splitRatio).coerceIn(60.dp, (usableHeight - 70.dp).coerceAtLeast(60.dp))
            val listHeight = (usableHeight - mapHeight).coerceAtLeast(70.dp)

            Column(modifier = Modifier.fillMaxSize()) {
                // 図面エリア
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(mapHeight),
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .transformable(state = transformState)
                    ) {
                        if (points.isEmpty()) {
                            Text(
                                "右上の「読込」から *_wpt.gpx または *.gpkg を選択",
                                fontSize = 12.sp,
                                color = Color.Gray,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        } else {
                            PolygonPreview(
                                points = points,
                                zoomScale = scale,
                                showBuffer3m = showBuffer3m,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(6.dp)
                                    .graphicsLayer(
                                        scaleX = scale,
                                        scaleY = scale,
                                        translationX = panOffset.x,
                                        translationY = panOffset.y
                                    )
                            )
                            if (scale != 1f || panOffset != Offset.Zero) {
                                Text(
                                    text = "リセット ${String.format(Locale.JAPAN, "%.1f", scale)}x",
                                    fontSize = 10.sp,
                                    color = Color(0xFF1B4332),
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .background(Color(0xE6FFFFFF), RoundedCornerShape(4.dp))
                                        .clickable {
                                            scale = 1f
                                            panOffset = Offset.Zero
                                        }
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                // 手動上下リサイズ用スプリッター
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(dividerHeight)
                        .pointerInput(usableHeight) {
                            detectVerticalDragGestures { change, dragAmount ->
                                change.consume()
                                val totalPx = max(1f, usableHeight.toPx())
                                splitRatio = (splitRatio + dragAmount / totalPx).coerceIn(0.20f, 0.82f)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .background(Color(0xFFE5E7EB), RoundedCornerShape(999.dp))
                            .padding(horizontal = 12.dp, vertical = 2.dp)
                    ) {
                        Text("▲", fontSize = 8.sp, color = Color(0xFF4B5563))
                        Box(
                            modifier = Modifier
                                .width(36.dp)
                                .height(3.dp)
                                .background(Color(0xFF6B7280), RoundedCornerShape(2.dp))
                        )
                        Text("▼", fontSize = 8.sp, color = Color(0xFF4B5563))
                    }
                }

                // 測点一覧ヘッダ + 3mバッファ有効/解除チェック
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "測点一覧（タップ除外 / 有効 ${result.activeCount}/${points.size}）",
                        fontSize = 10.sp,
                        color = Color(0xFF374151),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .background(
                                if (showBuffer3m) Color(0xFFE6F4EA) else Color(0xFFF3F4F6),
                                RoundedCornerShape(6.dp)
                            )
                            .clickable { showBuffer3m = !showBuffer3m }
                            .padding(end = 6.dp)
                    ) {
                        Checkbox(
                            checked = showBuffer3m,
                            onCheckedChange = { showBuffer3m = it },
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            "3m円",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (showBuffer3m) Color(0xFF1B4332) else Color(0xFF6B7280),
                            maxLines = 1
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "DGPS:緑 3D:赤",
                        fontSize = 9.sp,
                        color = Color(0xFF6B7280),
                        maxLines = 1
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                // 測点一覧
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height((listHeight - 18.dp).coerceAtLeast(48.dp))
                        .background(Color.White, RoundedCornerShape(8.dp))
                ) {
                    itemsIndexed(points) { idx, pt ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    points = points.toMutableList().apply {
                                        this[idx] = pt.copy(excluded = !pt.excluded)
                                    }
                                }
                                .padding(start = 2.dp, end = 2.dp, top = 1.dp, bottom = 1.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = !pt.excluded,
                                onCheckedChange = { checked ->
                                    points = points.toMutableList().apply {
                                        this[idx] = pt.copy(excluded = !checked)
                                    }
                                },
                                modifier = Modifier.size(32.dp)
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "${pt.index}.${pt.name}",
                                        fontSize = 12.sp,
                                        color = if (pt.excluded) Color(0xFF9CA3AF) else Color(0xFF111827),
                                        fontWeight = if (pt.excluded) FontWeight.Normal else FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (pt.isDuplicateName) {
                                        Text(
                                            "重複",
                                            fontSize = 9.sp,
                                            color = Color(0xFFB91C1C),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    if (pt.excluded) {
                                        Text(
                                            "除外",
                                            fontSize = 9.sp,
                                            color = Color(0xFFD97706),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val fixColor = when {
                                        pt.fixType.contains("DGPS", ignoreCase = true) -> Color(0xFF1B4332)
                                        pt.fixType.contains("3D", ignoreCase = true) -> Color(0xFFB91C1C)
                                        pt.fixType.contains("FLOAT", ignoreCase = true) -> Color(0xFFD97706)
                                        pt.fixType.contains("FIX", ignoreCase = true) -> Color(0xFF1B4332)
                                        else -> Color(0xFF888888)
                                    }
                                    Text(
                                        text = pt.fixType,
                                        fontSize = 10.sp,
                                        color = fixColor,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = formatDateTimeLabel(pt.timeLabel),
                                        fontSize = 10.sp,
                                        color = Color(0xFF6B7280),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .size(width = 36.dp, height = 38.dp)
                                    .clickable(enabled = idx > 0) {
                                        val list = points.toMutableList()
                                        val tmp = list[idx - 1]
                                        list[idx - 1] = list[idx]
                                        list[idx] = tmp
                                        points = list.mapIndexed { i, p -> p.copy(index = i + 1) }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "↑",
                                    fontSize = 16.sp,
                                    color = if (idx > 0) Color(0xFF1B4332) else Color(0xFFD1D5DB),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(width = 36.dp, height = 38.dp)
                                    .clickable(enabled = idx < points.lastIndex) {
                                        val list = points.toMutableList()
                                        val tmp = list[idx + 1]
                                        list[idx + 1] = list[idx]
                                        list[idx] = tmp
                                        points = list.mapIndexed { i, p -> p.copy(index = i + 1) }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "↓",
                                    fontSize = 16.sp,
                                    color = if (idx < points.lastIndex) Color(0xFF1B4332) else Color(0xFFD1D5DB),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        HorizontalDivider(color = Color(0xFFF3F4F6), thickness = 0.6.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSortToggle(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) Color(0xFF1B4332) else Color(0xFFE5E7EB)
    val fg = if (selected) Color.White else Color(0xFF374151)
    Box(
        modifier = Modifier
            .height(30.dp)
            .background(bg, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = fg,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun PolygonPreview(
    points: List<WptPoint>,
    zoomScale: Float = 1f,
    showBuffer3m: Boolean = false,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val xs = points.map { it.y }
        val ys = points.map { it.x }
        val minX = xs.minOrNull() ?: return@Canvas
        val maxX = xs.maxOrNull() ?: return@Canvas
        val minY = ys.minOrNull() ?: return@Canvas
        val maxY = ys.maxOrNull() ?: return@Canvas

        val spanX = max(1.0, maxX - minX)
        val spanY = max(1.0, maxY - minY)
        val pad = 28f
        val drawW = max(1f, size.width - pad * 2)
        val drawH = max(1f, size.height - pad * 2)
        val baseScale = min(drawW / spanX.toFloat(), drawH / spanY.toFloat())

        val offsetX = (size.width - spanX.toFloat() * baseScale) / 2f
        val offsetY = (size.height - spanY.toFloat() * baseScale) / 2f

        fun toScreen(pt: WptPoint): Offset {
            val sx = offsetX + (pt.y - minX).toFloat() * baseScale
            val sy = size.height - (offsetY + (pt.x - minY).toFloat() * baseScale)
            return Offset(sx, sy)
        }

        val invZoom = if (zoomScale > 1f) (1f / zoomScale).pow(0.75f) else 1f
        val strokeWidth = (4.5f * invZoom).coerceAtLeast(1.2f)
        val pointRadius = (7f * invZoom).coerceAtLeast(2.5f)
        val crossHalf = (9f * invZoom).coerceAtLeast(3f)
        val labelOffsetX = (9f * invZoom).coerceAtLeast(3f)
        val labelOffsetY = (7f * invZoom).coerceAtLeast(3f)

        val active = points.filter { !it.excluded }

        if (showBuffer3m && active.isNotEmpty()) {
            val radius3mPx = (3.0 * baseScale).toFloat().coerceAtLeast(2f)
            val ringStroke = (2.0f * invZoom).coerceAtLeast(0.8f)
            active.forEach { pt ->
                val center = toScreen(pt)
                drawCircle(
                    color = Color(0x221D4ED8),
                    radius = radius3mPx,
                    center = center
                )
                drawCircle(
                    color = Color(0xAA1D4ED8),
                    radius = radius3mPx,
                    center = center,
                    style = Stroke(width = ringStroke)
                )
            }
        }

        val drawTargets = if (active.size >= 3) active else points
        if (drawTargets.size >= 2) {
            val path = androidx.compose.ui.graphics.Path().apply {
                val first = toScreen(drawTargets[0])
                moveTo(first.x, first.y)
                for (i in 1 until drawTargets.size) {
                    val p = toScreen(drawTargets[i])
                    lineTo(p.x, p.y)
                }
                if (drawTargets.size >= 3) close()
            }
            if (drawTargets.size >= 3) {
                drawPath(path = path, color = Color(0x332E6F40))
            }
            drawPath(path = path, color = Color(0xFF1B4332), style = Stroke(width = strokeWidth))
        }

        val textPaint = Paint().apply {
            color = AndroidColor.BLACK
            textSize = (24f * invZoom).coerceAtLeast(9f)
            isAntiAlias = true
        }
        val exTextPaint = Paint().apply {
            color = AndroidColor.rgb(217, 119, 6)
            textSize = (22f * invZoom).coerceAtLeast(9f)
            isAntiAlias = true
        }

        points.forEach { pt ->
            val pos = toScreen(pt)
            if (pt.excluded) {
                drawLine(Color(0xFFD97706), Offset(pos.x - crossHalf, pos.y - crossHalf), Offset(pos.x + crossHalf, pos.y + crossHalf), strokeWidth = 3.5f * invZoom)
                drawLine(Color(0xFFD97706), Offset(pos.x - crossHalf, pos.y + crossHalf), Offset(pos.x + crossHalf, pos.y - crossHalf), strokeWidth = 3.5f * invZoom)
                drawContext.canvas.nativeCanvas.drawText("${pt.name}(除)", pos.x + labelOffsetX + 2f * invZoom, pos.y - labelOffsetY, exTextPaint)
            } else {
                drawCircle(color = Color(0xFF1B4332), radius = pointRadius, center = pos)
                drawContext.canvas.nativeCanvas.drawText(pt.name, pos.x + labelOffsetX, pos.y - labelOffsetY, textPaint)
            }
        }
    }
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) return c.getString(0)
    }
    return null
}

private fun saveDiagramPng(context: android.content.Context, sourceName: String, result: SurveyResult): Boolean {
    return try {
        val w = 1200
        val h = 1400
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        canvas.drawColor(AndroidColor.WHITE)

        val titlePaint = Paint().apply {
            color = AndroidColor.BLACK
            textSize = 36f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val infoPaint = Paint().apply {
            color = AndroidColor.DKGRAY
            textSize = 28f
            isAntiAlias = true
        }
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.JAPAN).format(Date())
        canvas.drawText("測量確認図: $sourceName", 50f, 70f, titlePaint)
        canvas.drawText(
            "面積: ${formatFloor(result.areaHa, 4)} ha (${formatFloor(result.areaM2, 1)} m²) / 外周: ${formatFloor(result.perimeterM, 1)} m",
            50f, 120f, infoPaint
        )
        canvas.drawText("出力日時: $dateStr  (EPSG:6676)", 50f, 165f, infoPaint)

        val pts = result.points
        if (pts.isNotEmpty()) {
            val minX = pts.minOf { it.y }
            val maxX = pts.maxOf { it.y }
            val minY = pts.minOf { it.x }
            val maxY = pts.maxOf { it.x }
            val spanX = max(1.0, maxX - minX)
            val spanY = max(1.0, maxY - minY)
            val areaTop = 220f
            val areaBottom = 1320f
            val pad = 90f
            val drawW = w - pad * 2
            val drawH = (areaBottom - areaTop) - pad * 2
            val scale = min(drawW / spanX.toFloat(), drawH / spanY.toFloat())
            val offX = (w - spanX.toFloat() * scale) / 2f
            val offY = areaTop + ((areaBottom - areaTop) - spanY.toFloat() * scale) / 2f

            fun px(pt: WptPoint) = offX + (pt.y - minX).toFloat() * scale
            fun py(pt: WptPoint) = areaBottom - (offY - areaTop) - (pt.x - minY).toFloat() * scale

            val active = pts.filter { !it.excluded }
            val drawTargets = if (active.size >= 3) active else pts
            if (drawTargets.size >= 3) {
                val path = Path().apply {
                    moveTo(px(drawTargets[0]), py(drawTargets[0]))
                    for (i in 1 until drawTargets.size) lineTo(px(drawTargets[i]), py(drawTargets[i]))
                    close()
                }
                val fillPaint = Paint().apply {
                    color = AndroidColor.argb(45, 46, 111, 64)
                    style = Paint.Style.FILL
                }
                val strokePaint = Paint().apply {
                    color = AndroidColor.rgb(27, 67, 50)
                    style = Paint.Style.STROKE
                    strokeWidth = 6f
                    isAntiAlias = true
                }
                canvas.drawPath(path, fillPaint)
                canvas.drawPath(path, strokePaint)
            }

            val ptPaint = Paint().apply { color = AndroidColor.rgb(27, 67, 50); isAntiAlias = true }
            val exPaint = Paint().apply { color = AndroidColor.rgb(217, 119, 6); strokeWidth = 5f; isAntiAlias = true }
            val lblPaint = Paint().apply { color = AndroidColor.BLACK; textSize = 24f; isAntiAlias = true }

            pts.forEach { pt ->
                val x = px(pt)
                val y = py(pt)
                if (pt.excluded) {
                    canvas.drawLine(x - 10f, y - 10f, x + 10f, y + 10f, exPaint)
                    canvas.drawLine(x - 10f, y + 10f, x + 10f, y - 10f, exPaint)
                    canvas.drawText("${pt.name}(除外)", x + 14f, y - 10f, lblPaint)
                } else {
                    canvas.drawCircle(x, y, 8f, ptPaint)
                    canvas.drawText(pt.name, x + 12f, y - 10f, lblPaint)
                }
            }
        }

        val outName = "WPT_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date())}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, outName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/WptArea")
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        context.contentResolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        true
    } catch (e: Exception) {
        false
    }
}
