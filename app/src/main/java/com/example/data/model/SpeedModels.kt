package com.example.data.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class AppTab {
  TEST,
  HISTORY,
}

enum class TestPhase {
  IDLE,
  DISCOVERING,
  PING,
  DOWNLOAD,
  UPLOAD,
  DONE,
  CANCELLED,
  ERROR,
}

enum class ConnectionMode(val streams: Int, val cliFlag: String) {
  MULTI(streams = 4, cliFlag = "--multi"),
  SINGLE(streams = 1, cliFlag = "--single"),
}

enum class CliOutputFormat(val flagValue: String) {
  HUMAN("human-readable"),
  JSON("json"),
  CSV("csv"),
}

enum class TransportType {
  WIFI,
  CELLULAR,
  ETHERNET,
  VPN,
  OFFLINE,
  UNKNOWN,
}

data class NetworkInfo(
  val isConnected: Boolean = true,
  val transportLabel: String = "Jaringan",
  val transportType: TransportType = TransportType.UNKNOWN,
  val isVpn: Boolean = false,
  val networkKey: String = "",
)

data class ClientMeta(
  val ip: String = "-",
  val isp: String = "Mendeteksi…",
  val city: String = "-",
  val country: String = "-",
  val colo: String = "-",
  val lat: Double? = null,
  val lon: Double? = null,
)

data class MatchedServer(
  val id: String = "edge-auto",
  val sponsor: String = "Cloudflare Edge",
  val name: String = "Otomatis Terdekat",
  val country: String = "Global Anycast",
  val host: String = "speed.cloudflare.com",
  val distanceKm: Int? = null,
  val isIspMatch: Boolean = false,
  val isOoklaNode: Boolean = false,
  val pingMs: Double? = null,
) {
  val displayLabel: String
    get() =
      if (isOoklaNode) "$sponsor · $name"
      else if (name.isNotBlank() && name != "-") "$sponsor · $name"
      else "$sponsor · Otomatis"

  val matchBadge: String
    get() =
      when {
        isIspMatch -> "Sesuai ISP"
        isOoklaNode -> "Terdekat"
        else -> "Auto Edge"
      }
}

data class SpeedResult(
  val id: Long = 0L,
  val timestampMs: Long = System.currentTimeMillis(),
  val downloadMbps: Double,
  val uploadMbps: Double,
  val pingMs: Double,
  val pingLowMs: Double,
  val pingHighMs: Double,
  val jitterMs: Double,
  val packetLossPct: Double,
  val loadedDownloadPingMs: Double,
  val loadedUploadPingMs: Double,
  val downloadedBytes: Long,
  val uploadedBytes: Long,
  val serverId: String,
  val serverName: String,
  val serverSponsor: String,
  val serverCountry: String,
  val isp: String,
  val externalIp: String,
  val transport: String,
  val connectionMode: String,
)

object CliFormatter {

  fun formatSpeed(mbps: Double): String =
    when {
      mbps <= 0.0 -> "0.00"
      mbps < 10.0 -> String.format(Locale.US, "%.2f", mbps)
      else -> String.format(Locale.US, "%.1f", mbps)
    }

  fun formatMs(ms: Double): String =
    when {
      ms <= 0.0 -> "--"
      ms < 10.0 -> String.format(Locale.US, "%.2f", ms)
      else -> String.format(Locale.US, "%.1f", ms)
    }

  fun formatBytesMB(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
  }

  fun formatTimestampShort(timestampMs: Long): String {
    val sdf = SimpleDateFormat("dd MMM · HH:mm", Locale.forLanguageTag("id-ID"))
    return sdf.format(Date(timestampMs))
  }

  fun formatIsoUtc(timestampMs: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
    sdf.timeZone = TimeZone.getTimeZone("UTC")
    return sdf.format(Date(timestampMs))
  }

  fun formatHuman(result: SpeedResult): String {
    val downMBs = result.downloadMbps / 8.0
    val upMBs = result.uploadMbps / 8.0
    return buildString {
      appendLine("   NetCLI Speed v3.0 (Ookla-CLI Style)")
      appendLine()
      appendLine("      Server: ${result.serverSponsor} - ${result.serverName} (id: ${result.serverId})")
      appendLine("         ISP: ${result.isp}")
      appendLine("          IP: ${result.externalIp} [${result.transport}]")
      appendLine(
        "     Latency: ${formatMs(result.pingMs)} ms (jitter: ${formatMs(result.jitterMs)}ms, low: ${formatMs(result.pingLowMs)}ms, high: ${formatMs(result.pingHighMs)}ms)"
      )
      appendLine(
        "    Download: ${formatSpeed(result.downloadMbps)} Mbps (${String.format(Locale.US, "%.2f", downMBs)} MB/s, data: ${formatBytesMB(result.downloadedBytes)})"
      )
      if (result.loadedDownloadPingMs > 0.0) {
        appendLine("              Loaded ping: ${formatMs(result.loadedDownloadPingMs)} ms")
      }
      appendLine(
        "      Upload: ${formatSpeed(result.uploadMbps)} Mbps (${String.format(Locale.US, "%.2f", upMBs)} MB/s, data: ${formatBytesMB(result.uploadedBytes)})"
      )
      if (result.loadedUploadPingMs > 0.0) {
        appendLine("              Loaded ping: ${formatMs(result.loadedUploadPingMs)} ms")
      }
      appendLine(" Packet Loss: ${String.format(Locale.US, "%.1f", result.packetLossPct)}%")
      appendLine("        Mode: ${result.connectionMode}")
      append("   Timestamp: ${formatIsoUtc(result.timestampMs)}")
    }
  }

  fun formatJson(result: SpeedResult): String {
    val downBytesPerSec = ((result.downloadMbps * 1_000_000.0) / 8.0).toLong()
    val upBytesPerSec = ((result.uploadMbps * 1_000_000.0) / 8.0).toLong()
    return buildString {
      appendLine("{")
      appendLine("  \"type\": \"result\",")
      appendLine("  \"version\": \"3.0\",")
      appendLine("  \"timestamp\": \"${formatIsoUtc(result.timestampMs)}\",")
      appendLine("  \"ping\": {")
      appendLine("    \"jitter\": ${String.format(Locale.US, "%.2f", result.jitterMs)},")
      appendLine("    \"latency\": ${String.format(Locale.US, "%.2f", result.pingMs)},")
      appendLine("    \"low\": ${String.format(Locale.US, "%.2f", result.pingLowMs)},")
      appendLine("    \"high\": ${String.format(Locale.US, "%.2f", result.pingHighMs)}")
      appendLine("  },")
      appendLine("  \"download\": {")
      appendLine("    \"bandwidth\": $downBytesPerSec,")
      appendLine("    \"mbps\": ${String.format(Locale.US, "%.2f", result.downloadMbps)},")
      appendLine("    \"bytes\": ${result.downloadedBytes},")
      appendLine("    \"latency\": { \"iqm\": ${String.format(Locale.US, "%.2f", result.loadedDownloadPingMs)} }")
      appendLine("  },")
      appendLine("  \"upload\": {")
      appendLine("    \"bandwidth\": $upBytesPerSec,")
      appendLine("    \"mbps\": ${String.format(Locale.US, "%.2f", result.uploadMbps)},")
      appendLine("    \"bytes\": ${result.uploadedBytes},")
      appendLine("    \"latency\": { \"iqm\": ${String.format(Locale.US, "%.2f", result.loadedUploadPingMs)} }")
      appendLine("  },")
      appendLine("  \"packetLoss\": ${String.format(Locale.US, "%.1f", result.packetLossPct)},")
      appendLine("  \"isp\": \"${escapeJson(result.isp)}\",")
      appendLine("  \"interface\": {")
      appendLine("    \"externalIp\": \"${escapeJson(result.externalIp)}\",")
      appendLine("    \"transport\": \"${escapeJson(result.transport)}\",")
      appendLine("    \"mode\": \"${escapeJson(result.connectionMode)}\"")
      appendLine("  },")
      appendLine("  \"server\": {")
      appendLine("    \"id\": \"${escapeJson(result.serverId)}\",")
      appendLine("    \"name\": \"${escapeJson(result.serverSponsor)} - ${escapeJson(result.serverName)}\",")
      appendLine("    \"country\": \"${escapeJson(result.serverCountry)}\"")
      appendLine("  }")
      append("}")
    }
  }

  fun formatCsv(result: SpeedResult): String {
    val header =
      "timestamp,server_id,server_name,isp,external_ip,transport,ping_ms,jitter_ms,packet_loss_pct,download_mbps,upload_mbps,loaded_dl_ms,loaded_ul_ms,mode"
    val row =
      listOf(
        formatIsoUtc(result.timestampMs),
        csvCell(result.serverId),
        csvCell("${result.serverSponsor} - ${result.serverName}"),
        csvCell(result.isp),
        csvCell(result.externalIp),
        csvCell(result.transport),
        String.format(Locale.US, "%.2f", result.pingMs),
        String.format(Locale.US, "%.2f", result.jitterMs),
        String.format(Locale.US, "%.1f", result.packetLossPct),
        String.format(Locale.US, "%.2f", result.downloadMbps),
        String.format(Locale.US, "%.2f", result.uploadMbps),
        String.format(Locale.US, "%.2f", result.loadedDownloadPingMs),
        String.format(Locale.US, "%.2f", result.loadedUploadPingMs),
        csvCell(result.connectionMode),
      ).joinToString(",")
    return "$header\n$row"
  }

  fun formatByOption(result: SpeedResult, format: CliOutputFormat): String =
    when (format) {
      CliOutputFormat.HUMAN -> formatHuman(result)
      CliOutputFormat.JSON -> formatJson(result)
      CliOutputFormat.CSV -> formatCsv(result)
    }

  private fun escapeJson(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")

  private fun csvCell(value: String): String = "\"${value.replace("\"", "\"\"")}\""
}
