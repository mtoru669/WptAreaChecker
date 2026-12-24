package jp.forestry.wptareachecker

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

object GpkgManager {
    private const val TABLE_NAME = "points_6676"
    private const val SRS_ID = 6676

    private const val WKT_6676 =
        """PROJCS["JGD2011 / Japan Plane Rectangular CS VIII",GEOGCS["JGD2011",DATUM["Japanese_Geodetic_Datum_2011",SPHEROID["GRS 1980",6378137,298.257222101]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]],PROJECTION["Transverse_Mercator"],PARAMETER["latitude_of_origin",36],PARAMETER["central_meridian",138.5],PARAMETER["scale_factor",0.9999],PARAMETER["false_easting",0],PARAMETER["false_northing",0],UNIT["metre",1]]"""

    data class GpxPointMeta(
        val seq: Int,
        val lat: Double? = null,
        val lon: Double? = null,
        val ele: Double? = null,
        val time: String = "",
        val geoidheight: Double? = null,
        val name: String = "",
        val cmt: String = "",
        val fix: String = "",
        val sat: Int? = null,
        val hdop: Double? = null,
        val vdop: Double? = null,
        val pdop: Double? = null,
        val pointNumber: Int? = null,
        val coordGeneration: String = "",
        val coordType: String = "",
        val coordX: Double? = null,
        val coordY: Double? = null,
        val geoidSystem: String = "",
        val starttime: String = "",
        val endtime: String = "",
        val epochs: Int? = null,
        val epochInterval: Double? = null,
        val satMinEle: Double? = null,
        val stddevDistanceMeter: Double? = null,
        val stddevHeightMeter: Double? = null,
        val lastHacc: Double? = null,
        val lastVacc: Double? = null,
        val fixMode: String = "",
        val enableTiltCorrection: String = "",
        val tiltAntHeight: Double? = null,
        val antennaHeightNote: Double? = null,
        val antennaHeightConst: Double? = null,
        val antennaHeightMesure: Double? = null,
        val groupNo: Int? = null,
        val indexNo: Int? = null,
        val signals: String = ""
    )

    fun exportActivePoints(context: Context, uri: Uri, points: List<WptPoint>): Int {
        return exportActivePointsWithMeta(context, uri, points, emptyList())
    }

    fun exportActivePointsWithMeta(
        context: Context,
        uri: Uri,
        points: List<WptPoint>,
        metaList: List<GpxPointMeta>
    ): Int {
        val activePairs = points.mapIndexedNotNull { idx, pt ->
            if (pt.excluded) null else Pair(idx, pt)
        }
        val tempFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.gpkg")

        SQLiteDatabase.openOrCreateDatabase(tempFile, null).use { db ->
            db.execSQL("PRAGMA application_id = 1196444487;")
            db.execSQL("PRAGMA user_version = 10200;")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS gpkg_spatial_ref_sys (
                    srs_name TEXT NOT NULL,
                    srs_id INTEGER NOT NULL PRIMARY KEY,
                    organization TEXT NOT NULL,
                    organization_coordsys_id INTEGER NOT NULL,
                    definition TEXT NOT NULL,
                    description TEXT
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS gpkg_contents (
                    table_name TEXT NOT NULL PRIMARY KEY,
                    data_type TEXT NOT NULL,
                    identifier TEXT UNIQUE,
                    description TEXT DEFAULT '',
                    last_change DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
                    min_x DOUBLE,
                    min_y DOUBLE,
                    max_x DOUBLE,
                    max_y DOUBLE,
                    srs_id INTEGER,
                    CONSTRAINT fk_gc_r_srs_id FOREIGN KEY (srs_id) REFERENCES gpkg_spatial_ref_sys(srs_id)
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS gpkg_geometry_columns (
                    table_name TEXT NOT NULL,
                    column_name TEXT NOT NULL,
                    geometry_type_name TEXT NOT NULL,
                    srs_id INTEGER NOT NULL,
                    z TINYINT NOT NULL,
                    m TINYINT NOT NULL,
                    CONSTRAINT pk_geom_cols PRIMARY KEY (table_name, column_name),
                    CONSTRAINT fk_gc_tn FOREIGN KEY (table_name) REFERENCES gpkg_contents(table_name),
                    CONSTRAINT fk_gc_srs FOREIGN KEY (srs_id) REFERENCES gpkg_spatial_ref_sys(srs_id)
                );
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT OR REPLACE INTO gpkg_spatial_ref_sys
                (srs_name, srs_id, organization, organization_coordsys_id, definition, description)
                VALUES (?, ?, 'EPSG', ?, ?, 'Japan Plane Rectangular CS VIII');
                """.trimIndent(),
                arrayOf("JGD2011 / Japan Plane Rectangular CS VIII", SRS_ID, SRS_ID, WKT_6676)
            )

            db.execSQL("DROP TABLE IF EXISTS $TABLE_NAME;")
            // Drogger GPX (<wpt> -> <extensions>) の属性順に合わせたテーブル定義
            db.execSQL(
                """
                CREATE TABLE $TABLE_NAME (
                    fid INTEGER PRIMARY KEY AUTOINCREMENT,
                    geom BLOB,
                    lat DOUBLE,
                    lon DOUBLE,
                    ele DOUBLE,
                    time TEXT,
                    geoidheight DOUBLE,
                    name TEXT,
                    cmt TEXT,
                    fix TEXT,
                    sat INTEGER,
                    hdop DOUBLE,
                    vdop DOUBLE,
                    pdop DOUBLE,
                    point_number INTEGER,
                    coord_genaration TEXT,
                    coord_type TEXT,
                    coord_x DOUBLE,
                    coord_y DOUBLE,
                    geoid_system TEXT,
                    starttime TEXT,
                    endtime TEXT,
                    epochs INTEGER,
                    epoch_interval DOUBLE,
                    sat_min_ele DOUBLE,
                    stddev_distance_meter DOUBLE,
                    stddev_height_meter DOUBLE,
                    last_hacc DOUBLE,
                    last_vacc DOUBLE,
                    fix_mode TEXT,
                    enable_tilt_correction TEXT,
                    tilt_ant_height DOUBLE,
                    antenna_height_note DOUBLE,
                    antenna_height_const DOUBLE,
                    antenna_height_mesure DOUBLE,
                    group_no INTEGER,
                    index_no INTEGER,
                    signals TEXT,
                    export_seq INTEGER
                );
                """.trimIndent()
            )

            val activePoints = activePairs.map { it.second }
            val minX = activePoints.minOfOrNull { it.y } ?: 0.0
            val maxX = activePoints.maxOfOrNull { it.y } ?: 0.0
            val minY = activePoints.minOfOrNull { it.x } ?: 0.0
            val maxY = activePoints.maxOfOrNull { it.x } ?: 0.0

            db.execSQL(
                """
                INSERT OR REPLACE INTO gpkg_contents
                (table_name, data_type, identifier, description, min_x, min_y, max_x, max_y, srs_id)
                VALUES (?, 'features', ?, 'Exported active WPT points (EPSG:6676)', ?, ?, ?, ?, ?);
                """.trimIndent(),
                arrayOf(TABLE_NAME, TABLE_NAME, minX, minY, maxX, maxY, SRS_ID)
            )
            db.execSQL(
                """
                INSERT OR REPLACE INTO gpkg_geometry_columns
                (table_name, column_name, geometry_type_name, srs_id, z, m)
                VALUES (?, 'geom', 'POINT', ?, 0, 0);
                """.trimIndent(),
                arrayOf(TABLE_NAME, SRS_ID)
            )

            val usedMeta = BooleanArray(metaList.size)

            db.beginTransaction()
            try {
                val sql = """
                    INSERT INTO $TABLE_NAME (
                        geom, lat, lon, ele, time, geoidheight,
                        name, cmt, fix, sat, hdop, vdop, pdop,
                        point_number, coord_genaration, coord_type, coord_x, coord_y,
                        geoid_system, starttime, endtime, epochs, epoch_interval, sat_min_ele,
                        stddev_distance_meter, stddev_height_meter, last_hacc, last_vacc,
                        fix_mode, enable_tilt_correction, tilt_ant_height,
                        antenna_height_note, antenna_height_const, antenna_height_mesure,
                        group_no, index_no, signals, export_seq
                    ) VALUES (
                        ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?,
                        ?, ?, ?,
                        ?, ?, ?,
                        ?, ?, ?, ?
                    )
                """.trimIndent()
                val stmt = db.compileStatement(sql)

                activePairs.forEachIndexed { outIdx, (_, pt) ->
                    val meta = matchMeta(pt, metaList, usedMeta)
                    val blob = encodePointBlob(srsId = SRS_ID, eastingY = pt.y, northingX = pt.x)

                    val latVal = meta?.lat ?: pt.lat.takeIf { it != 0.0 }
                    val lonVal = meta?.lon ?: pt.lon.takeIf { it != 0.0 }
                    val timeVal = meta?.time?.ifBlank { pt.timeLabel } ?: pt.timeLabel
                    val fixLower = (meta?.fix ?: pt.fixType).lowercase(Locale.ROOT)
                    val fixVal = meta?.fix?.ifBlank {
                        when {
                            fixLower.contains("dgps") || fixLower.contains("dgnss") -> "dgps"
                            fixLower.contains("3d") -> "3d"
                            else -> pt.fixType
                        }
                    } ?: pt.fixType
                    val fixModeVal = meta?.fixMode?.ifBlank {
                        when {
                            fixLower.contains("dgps") || fixLower.contains("dgnss") -> "3D DGNSS"
                            fixLower.contains("3d") -> "3D"
                            else -> pt.fixType
                        }
                    } ?: pt.fixType
                    val cmtVal = meta?.cmt?.ifBlank {
                        "Raw-data lat=${latVal ?: 0.0} lon=${lonVal ?: 0.0}"
                    } ?: "Raw-data lat=${latVal ?: 0.0} lon=${lonVal ?: 0.0}"

                    stmt.clearBindings()
                    stmt.bindBlob(1, blob)
                    bindNullableDouble(stmt, 2, latVal)
                    bindNullableDouble(stmt, 3, lonVal)
                    bindNullableDouble(stmt, 4, meta?.ele)
                    stmt.bindString(5, timeVal)
                    bindNullableDouble(stmt, 6, meta?.geoidheight)
                    stmt.bindString(7, pt.name)
                    stmt.bindString(8, cmtVal)
                    stmt.bindString(9, fixVal)
                    bindNullableLong(stmt, 10, meta?.sat?.toLong())
                    bindNullableDouble(stmt, 11, meta?.hdop)
                    bindNullableDouble(stmt, 12, meta?.vdop)
                    bindNullableDouble(stmt, 13, meta?.pdop)
                    bindNullableLong(stmt, 14, (meta?.pointNumber ?: (outIdx + 1)).toLong())
                    stmt.bindString(15, meta?.coordGeneration ?: "")
                    stmt.bindString(16, meta?.coordType?.ifBlank { "JPN8" } ?: "JPN8")
                    bindNullableDouble(stmt, 17, meta?.coordX ?: pt.x)
                    bindNullableDouble(stmt, 18, meta?.coordY ?: pt.y)
                    stmt.bindString(19, meta?.geoidSystem ?: "")
                    stmt.bindString(20, meta?.starttime ?: "")
                    stmt.bindString(21, meta?.endtime ?: "")
                    bindNullableLong(stmt, 22, meta?.epochs?.toLong())
                    bindNullableDouble(stmt, 23, meta?.epochInterval)
                    bindNullableDouble(stmt, 24, meta?.satMinEle)
                    bindNullableDouble(stmt, 25, meta?.stddevDistanceMeter)
                    bindNullableDouble(stmt, 26, meta?.stddevHeightMeter)
                    bindNullableDouble(stmt, 27, meta?.lastHacc)
                    bindNullableDouble(stmt, 28, meta?.lastVacc)
                    stmt.bindString(29, fixModeVal)
                    stmt.bindString(30, meta?.enableTiltCorrection ?: "")
                    bindNullableDouble(stmt, 31, meta?.tiltAntHeight)
                    bindNullableDouble(stmt, 32, meta?.antennaHeightNote)
                    bindNullableDouble(stmt, 33, meta?.antennaHeightConst)
                    bindNullableDouble(stmt, 34, meta?.antennaHeightMesure)
                    bindNullableLong(stmt, 35, meta?.groupNo?.toLong())
                    bindNullableLong(stmt, 36, meta?.indexNo?.toLong())
                    stmt.bindString(37, meta?.signals ?: "")
                    stmt.bindLong(38, (outIdx + 1).toLong())
                    stmt.executeInsert()
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            tempFile.inputStream().use { input -> input.copyTo(out) }
        } ?: throw IllegalStateException("出力ストリームを開けません")
        tempFile.delete()
        return activePairs.size
    }

    private fun matchMeta(
        pt: WptPoint,
        metaList: List<GpxPointMeta>,
        used: BooleanArray
    ): GpxPointMeta? {
        if (metaList.isEmpty()) return null

        // 1. 緯度経度が一致（または近傍）かつ点名一致の未割当
        if (pt.lat != 0.0 || pt.lon != 0.0) {
            var bestIdx = -1
            var bestScore = Double.MAX_VALUE
            for (i in metaList.indices) {
                if (used[i]) continue
                val m = metaList[i]
                if (m.lat != null && m.lon != null) {
                    val dist = kotlin.math.abs(m.lat - pt.lat) + kotlin.math.abs(m.lon - pt.lon)
                    val score = dist + if (m.name == pt.name) 0.0 else 0.0005
                    if (dist < 0.00005 && score < bestScore) {
                        bestScore = score
                        bestIdx = i
                    }
                }
            }
            if (bestIdx >= 0) {
                used[bestIdx] = true
                return metaList[bestIdx]
            }
        }

        // 2. originalOrder 一致の未割当
        val bySeq = metaList.indexOfFirst { !used[metaList.indexOf(it)] && it.seq == pt.originalOrder }
        if (bySeq >= 0) {
            used[bySeq] = true
            return metaList[bySeq]
        }

        // 3. name 一致の未割当
        val byName = metaList.indexOfFirst { !used[metaList.indexOf(it)] && it.name == pt.name }
        if (byName >= 0) {
            used[byName] = true
            return metaList[byName]
        }

        return null
    }

    private fun bindNullableDouble(stmt: android.database.sqlite.SQLiteStatement, idx: Int, v: Double?) {
        if (v != null && v.isFinite()) stmt.bindDouble(idx, v) else stmt.bindNull(idx)
    }

    private fun bindNullableLong(stmt: android.database.sqlite.SQLiteStatement, idx: Int, v: Long?) {
        if (v != null) stmt.bindLong(idx, v) else stmt.bindNull(idx)
    }

    fun importPoints(context: Context, uri: Uri, sortMode: SortMode): List<WptPoint> {
        val tempFile = File(context.cacheDir, "import_${System.currentTimeMillis()}.gpkg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { out -> input.copyTo(out) }
        } ?: throw IllegalStateException("入力ストリームを開けません")

        val rawList = mutableListOf<WptPoint>()
        try {
            SQLiteDatabase.openDatabase(tempFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val geomMeta = findGeometryColumn(db) ?: throw IllegalStateException("ジオメトリテーブルが見つかりません")
                val table = geomMeta.tableName
                val geomCol = geomMeta.columnName

                val columns = getColumnNames(db, table)
                val orderCol = when {
                    "export_seq" in columns -> "export_seq"
                    "point_number" in columns -> "point_number"
                    "seq" in columns -> "seq"
                    else -> null
                }
                val fixCol = when {
                    "fix_mode" in columns -> "fix_mode"
                    "fix" in columns -> "fix"
                    "fix_type" in columns -> "fix_type"
                    else -> null
                }
                val timeCol = when {
                    "time" in columns -> "time"
                    "time_label" in columns -> "time_label"
                    else -> null
                }
                val hasName = "name" in columns
                val hasLat = "lat" in columns
                val hasLon = "lon" in columns

                val orderBy = if (orderCol != null) "ORDER BY $orderCol ASC, rowid ASC" else "ORDER BY rowid ASC"
                val selectCols = buildList {
                    add(geomCol)
                    if (hasName) add("name")
                    if (fixCol != null) add(fixCol)
                    if (timeCol != null) add(timeCol)
                    if (hasLat) add("lat")
                    if (hasLon) add("lon")
                }.joinToString(", ")

                db.rawQuery("SELECT $selectCols FROM $table $orderBy", null).use { cursor ->
                    val geomIdx = cursor.getColumnIndexOrThrow(geomCol)
                    val nameIdx = if (hasName) cursor.getColumnIndex("name") else -1
                    val fixIdx = if (fixCol != null) cursor.getColumnIndex(fixCol) else -1
                    val timeIdx = if (timeCol != null) cursor.getColumnIndex(timeCol) else -1
                    val latIdx = if (hasLat) cursor.getColumnIndex("lat") else -1
                    val lonIdx = if (hasLon) cursor.getColumnIndex("lon") else -1

                    var rowNum = 1
                    while (cursor.moveToNext()) {
                        val blob = cursor.getBlob(geomIdx) ?: continue
                        val coord = decodePointBlob(blob) ?: continue
                        val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            cursor.getString(nameIdx).ifBlank { "P$rowNum" }
                        } else {
                            "P$rowNum"
                        }
                        val fixType = if (fixIdx >= 0 && !cursor.isNull(fixIdx)) {
                            cursor.getString(fixIdx).ifBlank { "GPKG" }
                        } else {
                            "GPKG"
                        }
                        val timeLabel = if (timeIdx >= 0 && !cursor.isNull(timeIdx)) {
                            cursor.getString(timeIdx) ?: ""
                        } else {
                            ""
                        }
                        val lat = if (latIdx >= 0 && !cursor.isNull(latIdx)) cursor.getDouble(latIdx) else 0.0
                        val lon = if (lonIdx >= 0 && !cursor.isNull(lonIdx)) cursor.getDouble(lonIdx) else 0.0

                        rawList.add(
                            WptPoint(
                                index = rowNum,
                                name = name,
                                x = coord.second,
                                y = coord.first,
                                fixType = fixType,
                                timeLabel = timeLabel,
                                excluded = false,
                                isDuplicateName = false,
                                originalOrder = rowNum,
                                lat = lat,
                                lon = lon
                            )
                        )
                        rowNum++
                    }
                }
            }
        } finally {
            tempFile.delete()
        }

        val nameCounts = rawList.groupingBy { it.name }.eachCount()
        val marked = rawList.map { it.copy(isDuplicateName = (nameCounts[it.name] ?: 0) > 1) }
        return GeoUtils.applySort(marked, sortMode)
    }

    private data class GeomMeta(val tableName: String, val columnName: String)

    private fun findGeometryColumn(db: SQLiteDatabase): GeomMeta? {
        db.rawQuery(
            "SELECT table_name, column_name FROM gpkg_geometry_columns LIMIT 1",
            null
        ).use { c ->
            if (c.moveToFirst()) {
                return GeomMeta(c.getString(0), c.getString(1))
            }
        }
        return null
    }

    private fun getColumnNames(db: SQLiteDatabase, table: String): Set<String> {
        val cols = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) cols.add(c.getString(nameIdx).lowercase(Locale.ROOT))
            }
        }
        return cols
    }

    private fun encodePointBlob(srsId: Int, eastingY: Double, northingX: Double): ByteArray {
        val buf = ByteBuffer.allocate(29).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('G'.code.toByte())
        buf.put('P'.code.toByte())
        buf.put(0.toByte())
        buf.put(0x01.toByte())
        buf.putInt(srsId)
        buf.put(0x01.toByte())
        buf.putInt(1)
        buf.putDouble(eastingY)
        buf.putDouble(northingX)
        return buf.array()
    }

    private fun decodePointBlob(blob: ByteArray): Pair<Double, Double>? {
        if (blob.size < 8) return null
        if (blob[0] != 'G'.code.toByte() || blob[1] != 'P'.code.toByte()) return null
        val flags = blob[3].toInt()
        val envIndicator = (flags shr 1) and 0x07
        val envSize = when (envIndicator) {
            0 -> 0
            1 -> 32
            2, 3 -> 48
            4 -> 64
            else -> return null
        }
        val wkbOffset = 8 + envSize
        if (blob.size < wkbOffset + 21) return null

        val buf = ByteBuffer.wrap(blob, wkbOffset, blob.size - wkbOffset)
        val wkbOrder = if (buf.get().toInt() == 1) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        buf.order(wkbOrder)
        val wkbType = buf.int and 0xFF
        if (wkbType != 1) return null
        val x = buf.double
        val y = buf.double
        return Pair(x, y)
    }
}
