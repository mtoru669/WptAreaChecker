package jp.forestry.wptareachecker

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.*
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

@Composable
fun WptAreaScreen() {
    val context = LocalContext.current
    var fileName by remember { mutableStateOf("未選択") }
    var sortMode by remember { mutableStateOf(SortMode.GPX_ORDER) }
    var points by remember { mutableStateOf<List<WptPoint>>(emptyList()) }
    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    val result = remember(points) { GeoUtils.calculate(points) }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val newScale = (scale * zoomChange).coerceIn(0.5f, 8f)
        scale = newScale
        panOffset += panChange
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                fileName = queryDisplayName(context, uri) ?: "survey_wpt.gpx"
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    points = GeoUtils.parseGpx(stream, excludeLastTwo = true, sortMode = sortMode)
                }
                scale = 1f
                panOffset = Offset.Zero
                Toast.makeText(context, "読み込み完了: ${points.size}点", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "読込エラー: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f)
            ) {
                Text("GPX読込")
            }
            OutlinedButton(
                onClick = { points = GeoUtils.applyTailExclusion(points) },
                enabled = points.size >= 5
            ) {
                Text("末尾2点除外")
            }
            Button(
                onClick = {
                    val saved = saveDiagramPng(context, fileName, result)
                    if (saved) {
                        Toast.makeText(context, "画像を保存しました（Pictures/WptArea）", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "画像保存に失敗しました", Toast.LENGTH_SHORT).show()
                    }
                },
                enabled = points.size >= 3,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E6F40))
            ) {
                Text("PNG保存")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "ファイル: $fileName",
                fontSize = 12.sp,
                color = Color(0xFF555555),
                modifier = Modifier.weight(1f)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = sortMode == SortMode.GPX_ORDER,
                    onClick = {
                        sortMode = SortMode.GPX_ORDER
                        if (points.isNotEmpty()) {
                            points = GeoUtils.applySort(points, SortMode.GPX_ORDER)
                        }
                    },
                    label = { Text("GPX順", fontSize = 11.sp) }
                )
                FilterChip(
                    selected = sortMode == SortMode.NAME_NATURAL,
                    onClick = {
                        sortMode = SortMode.NAME_NATURAL
                        if (points.isNotEmpty()) {
                            points = GeoUtils.applySort(points, SortMode.NAME_NATURAL)
                        }
                    },
                    label = { Text("点名順", fontSize = 11.sp) }
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            shape = RoundedCornerShape(10.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("面積 (EPSG:6676)", fontSize = 11.sp, color = Color.Gray)
                        Text(
                            String.format(Locale.JAPAN, "%.2f m²", result.areaM2),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1B4332)
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("ha換算 / 周囲長", fontSize = 11.sp, color = Color.Gray)
                        Text(
                            String.format(Locale.JAPAN, "%.4f ha  (%.1f m)", result.areaHa, result.perimeterM),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (result.hasDuplicateName) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "重複点名あり",
                        fontSize = 12.sp,
                        color = Color(0xFFB91C1C),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = RoundedCornerShape(10.dp),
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
                        "「GPX読込」から *_wpt.gpx を選択してください",
                        color = Color.Gray,
                        modifier = Modifier.align(Alignment.Center)
                    )
                } else {
                    PolygonPreview(
                        points = points,
                        zoomScale = scale,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = panOffset.x,
                                translationY = panOffset.y
                            )
                    )
                    if (scale != 1f || panOffset != Offset.Zero) {
                        TextButton(
                            onClick = {
                                scale = 1f
                                panOffset = Offset.Zero
                            },
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                        ) {
                            Text("リセット (${String.format(Locale.JAPAN, "%.1f", scale)}x)", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            "測点一覧（タップで除外切替 / ↑↓で順番調整 / 有効 ${result.activeCount} 点）",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth().height(165.dp).background(Color.White, RoundedCornerShape(8.dp))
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
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = !pt.excluded,
                        onCheckedChange = { checked ->
                            points = points.toMutableList().apply {
                                this[idx] = pt.copy(excluded = !checked)
                            }
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${pt.index}. ${pt.name}",
                            fontSize = 13.sp,
                            color = if (pt.excluded) Color(0xFF999999) else Color.Black,
                            fontWeight = if (pt.excluded) FontWeight.Normal else FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val fixColor = when {
                                pt.fixType.contains("DGPS", ignoreCase = true) -> Color(0xFF1B4332)
                                pt.fixType.contains("3D", ignoreCase = true) -> Color(0xFFB91C1C)
                                pt.fixType.contains("FLOAT", ignoreCase = true) -> Color(0xFFD97706)
                                pt.fixType.contains("FIX", ignoreCase = true) -> Color(0xFF1B4332)
                                else -> Color(0xFF888888)
                            }
                            Text(
                                text = pt.fixType,
                                fontSize = 11.sp,
                                color = fixColor,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = pt.timeLabel,
                                fontSize = 11.sp,
                                color = Color(0xFF6B7280)
                            )
                        }
                    }
                    if (pt.isDuplicateName) {
                        Text("重複 ", fontSize = 11.sp, color = Color(0xFFB91C1C))
                    }
                    if (pt.excluded) {
                        Text("除外 ", fontSize = 11.sp, color = Color(0xFFD97706))
                    }
                    Text(
                        text = "↑",
                        modifier = Modifier
                            .clickable(enabled = idx > 0) {
                                val list = points.toMutableList()
                                val tmp = list[idx - 1]
                                list[idx - 1] = list[idx]
                                list[idx] = tmp
                                points = list.mapIndexed { i, p -> p.copy(index = i + 1) }
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        color = if (idx > 0) Color(0xFF1B4332) else Color(0xFFCCCCCC),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "↓",
                        modifier = Modifier
                            .clickable(enabled = idx < points.lastIndex) {
                                val list = points.toMutableList()
                                val tmp = list[idx + 1]
                                list[idx + 1] = list[idx]
                                list[idx] = tmp
                                points = list.mapIndexed { i, p -> p.copy(index = i + 1) }
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        color = if (idx < points.lastIndex) Color(0xFF1B4332) else Color(0xFFCCCCCC),
                        fontWeight = FontWeight.Bold
                    )
                }
                HorizontalDivider(color = Color(0xFFEEEEEE))
            }
        }
    }
}

@Composable
fun PolygonPreview(points: List<WptPoint>, zoomScale: Float = 1f, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val xs = points.map { it.y }
        val ys = points.map { it.x }
        val minX = xs.minOrNull() ?: return@Canvas
        val maxX = xs.maxOrNull() ?: return@Canvas
        val minY = ys.minOrNull() ?: return@Canvas
        val maxY = ys.maxOrNull() ?: return@Canvas

        val spanX = max(1.0, maxX - minX)
        val spanY = max(1.0, maxY - minY)
        val pad = 36f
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
        val strokeWidth = 5f * invZoom
        val pointRadius = 8f * invZoom
        val crossHalf = 10f * invZoom
        val labelOffsetX = (10f * invZoom).coerceAtLeast(3f)
        val labelOffsetY = (8f * invZoom).coerceAtLeast(3f)

        val active = points.filter { !it.excluded }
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
            textSize = (28f * invZoom).coerceAtLeast(10f)
            isAntiAlias = true
        }
        val exTextPaint = Paint().apply {
            color = AndroidColor.rgb(217, 119, 6)
            textSize = (26f * invZoom).coerceAtLeast(10f)
            isAntiAlias = true
        }

        points.forEach { pt ->
            val pos = toScreen(pt)
            if (pt.excluded) {
                drawLine(Color(0xFFD97706), Offset(pos.x - crossHalf, pos.y - crossHalf), Offset(pos.x + crossHalf, pos.y + crossHalf), strokeWidth = 4f * invZoom)
                drawLine(Color(0xFFD97706), Offset(pos.x - crossHalf, pos.y + crossHalf), Offset(pos.x + crossHalf, pos.y - crossHalf), strokeWidth = 4f * invZoom)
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
            String.format(Locale.JAPAN, "面積: %.2f m² (%.4f ha) / 周囲長: %.1f m", result.areaM2, result.areaHa, result.perimeterM),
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
