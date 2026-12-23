package com.example.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.data.model.SpeedResult

class SpeedHistoryStore(context: Context) :
  SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE $TABLE (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        timestamp_ms INTEGER NOT NULL,
        download_mbps REAL NOT NULL,
        upload_mbps REAL NOT NULL,
        ping_ms REAL NOT NULL,
        ping_low_ms REAL NOT NULL,
        ping_high_ms REAL NOT NULL,
        jitter_ms REAL NOT NULL,
        packet_loss_pct REAL NOT NULL,
        loaded_dl_ms REAL NOT NULL,
        loaded_ul_ms REAL NOT NULL,
        downloaded_bytes INTEGER NOT NULL,
        uploaded_bytes INTEGER NOT NULL,
        server_id TEXT NOT NULL,
        server_name TEXT NOT NULL,
        server_sponsor TEXT NOT NULL,
        server_country TEXT NOT NULL,
        isp TEXT NOT NULL,
        external_ip TEXT NOT NULL,
        transport TEXT NOT NULL,
        connection_mode TEXT NOT NULL
      )
      """.trimIndent()
    )
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("DROP TABLE IF EXISTS $TABLE")
    onCreate(db)
  }

  fun insert(result: SpeedResult): Long {
    val cv =
      ContentValues().apply {
        put("timestamp_ms", result.timestampMs)
        put("download_mbps", result.downloadMbps)
        put("upload_mbps", result.uploadMbps)
        put("ping_ms", result.pingMs)
        put("ping_low_ms", result.pingLowMs)
        put("ping_high_ms", result.pingHighMs)
        put("jitter_ms", result.jitterMs)
        put("packet_loss_pct", result.packetLossPct)
        put("loaded_dl_ms", result.loadedDownloadPingMs)
        put("loaded_ul_ms", result.loadedUploadPingMs)
        put("downloaded_bytes", result.downloadedBytes)
        put("uploaded_bytes", result.uploadedBytes)
        put("server_id", result.serverId)
        put("server_name", result.serverName)
        put("server_sponsor", result.serverSponsor)
        put("server_country", result.serverCountry)
        put("isp", result.isp)
        put("external_ip", result.externalIp)
        put("transport", result.transport)
        put("connection_mode", result.connectionMode)
      }
    return writableDatabase.insert(TABLE, null, cv)
  }

  fun getAll(): List<SpeedResult> {
    val list = mutableListOf<SpeedResult>()
    readableDatabase
      .rawQuery("SELECT * FROM $TABLE ORDER BY timestamp_ms DESC", null)
      .use { c ->
        while (c.moveToNext()) {
          list.add(
            SpeedResult(
              id = c.getLong(c.getColumnIndexOrThrow("id")),
              timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
              downloadMbps = c.getDouble(c.getColumnIndexOrThrow("download_mbps")),
              uploadMbps = c.getDouble(c.getColumnIndexOrThrow("upload_mbps")),
              pingMs = c.getDouble(c.getColumnIndexOrThrow("ping_ms")),
              pingLowMs = c.getDouble(c.getColumnIndexOrThrow("ping_low_ms")),
              pingHighMs = c.getDouble(c.getColumnIndexOrThrow("ping_high_ms")),
              jitterMs = c.getDouble(c.getColumnIndexOrThrow("jitter_ms")),
              packetLossPct = c.getDouble(c.getColumnIndexOrThrow("packet_loss_pct")),
              loadedDownloadPingMs = c.getDouble(c.getColumnIndexOrThrow("loaded_dl_ms")),
              loadedUploadPingMs = c.getDouble(c.getColumnIndexOrThrow("loaded_ul_ms")),
              downloadedBytes = c.getLong(c.getColumnIndexOrThrow("downloaded_bytes")),
              uploadedBytes = c.getLong(c.getColumnIndexOrThrow("uploaded_bytes")),
              serverId = c.getString(c.getColumnIndexOrThrow("server_id")),
              serverName = c.getString(c.getColumnIndexOrThrow("server_name")),
              serverSponsor = c.getString(c.getColumnIndexOrThrow("server_sponsor")),
              serverCountry = c.getString(c.getColumnIndexOrThrow("server_country")),
              isp = c.getString(c.getColumnIndexOrThrow("isp")),
              externalIp = c.getString(c.getColumnIndexOrThrow("external_ip")),
              transport = c.getString(c.getColumnIndexOrThrow("transport")),
              connectionMode = c.getString(c.getColumnIndexOrThrow("connection_mode")),
            )
          )
        }
      }
    return list
  }

  fun deleteById(id: Long) {
    writableDatabase.delete(TABLE, "id = ?", arrayOf(id.toString()))
  }

  fun clearAll() {
    writableDatabase.delete(TABLE, null, null)
  }

  companion object {
    private const val DB_NAME = "netcli_speed.db"
    private const val DB_VERSION = 2
    private const val TABLE = "speed_results"
  }
}
