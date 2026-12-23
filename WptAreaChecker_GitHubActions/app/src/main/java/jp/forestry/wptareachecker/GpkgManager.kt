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

    fun exportActivePoints(context: Context, uri: Uri, points: List<WptPoint>): Int {
        val activePoints = points.filter { !it.excluded }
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
            // GPX(<wpt>)の属性順に合わせたテーブル定義
            db.execSQL(
                """
                CREATE TABLE $TABLE_NAME (
                    fid INTEGER PRIMARY KEY AUTOINCREMENT,
                    geom BLOB,
                    point_number INTEGER,
                    name TEXT,
                    cmt TEXT,
                    ele DOUBLE,
                    time TEXT,
                    geoidheight DOUBLE,
                    fix TEXT,
                    fix_mode TEXT,
                    sat INTEGER,
                    hdop DOUBLE,
                    vdop DOUBLE,
                    pdop DOUBLE,
                    x_north DOUBLE,
                    y_east DOUBLE,
                    lat DOUBLE,
                    lon DOUBLE
                );
                """.trimIndent()
            )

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

            db.beginTransaction()
            try {
                val stmt = db.compileStatement(
                    """
                    INSERT INTO $TABLE_NAME (
                        geom, point_number, name, cmt, ele, time, geoidheight,
                        fix, fix_mode, sat, hdop, vdop, pdop,
                        x_north, y_east, lat, lon
                    ) VALUES (?, ?, ?, ?, NULL, ?, NULL, ?, ?, NULL, NULL, NULL, NULL, ?, ?, ?, ?)
                    """.trimIndent()
                )
                activePoints.forEachIndexed { i, pt ->
                    val blob = encodePointBlob(srsId = SRS_ID, eastingY = pt.y, northingX = pt.x)
                    val fixLower = pt.fixType.lowercase(Locale.ROOT)
                    val fixTag = when {
                        fixLower.contains("dgps") || fixLower.contains("dgnss") -> "dgps"
                        fixLower.contains("3d") -> "3d"
                        else -> pt.fixType
                    }
                    val fixModeTag = when {
                        fixLower.contains("dgps") || fixLower.contains("dgnss") -> "3D DGNSS"
                        fixLower.contains("3d") -> "3D"
                        else -> pt.fixType
                    }
                    val cmtText = "orig=${pt.originalOrder} lat=${pt.lat} lon=${pt.lon}"

                    stmt.clearBindings()
                    stmt.bindBlob(1, blob)
                    stmt.bindLong(2, (i + 1).toLong())
                    stmt.bindString(3, pt.name)
                    stmt.bindString(4, cmtText)
                    stmt.bindString(5, pt.timeLabel)
                    stmt.bindString(6, fixTag)
                    stmt.bindString(7, fixModeTag)
                    stmt.bindDouble(8, pt.x)
                    stmt.bindDouble(9, pt.y)
                    stmt.bindDouble(10, pt.lat)
                    stmt.bindDouble(11, pt.lon)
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
        return activePoints.size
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
