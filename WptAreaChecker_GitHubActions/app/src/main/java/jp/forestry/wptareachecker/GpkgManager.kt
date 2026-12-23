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
            db.execSQL(
                """
                CREATE TABLE $TABLE_NAME (
                    fid INTEGER PRIMARY KEY AUTOINCREMENT,
                    geom BLOB,
                    seq INTEGER,
                    name TEXT,
                    fix_type TEXT,
                    time_label TEXT,
                    x_north DOUBLE,
                    y_east DOUBLE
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
                    "INSERT INTO $TABLE_NAME (geom, seq, name, fix_type, time_label, x_north, y_east) VALUES (?, ?, ?, ?, ?, ?, ?)"
                )
                activePoints.forEachIndexed { i, pt ->
                    val blob = encodePointBlob(srsId = SRS_ID, eastingY = pt.y, northingX = pt.x)
                    stmt.clearBindings()
                    stmt.bindBlob(1, blob)
                    stmt.bindLong(2, (i + 1).toLong())
                    stmt.bindString(3, pt.name)
                    stmt.bindString(4, pt.fixType)
                    stmt.bindString(5, pt.timeLabel)
                    stmt.bindDouble(6, pt.x)
                    stmt.bindDouble(7, pt.y)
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
        val tempFile = File(context.cacheDir
