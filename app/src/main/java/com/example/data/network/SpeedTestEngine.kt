package com.example.data.network

import com.example.data.model.ClientMeta
import com.example.data.model.ConnectionMode
import com.example.data.model.ServerSource
import com.example.data.model.SpeedServer
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

data class PingStats(
  val avgMs: Double,
  val lowMs: Double,
  val highMs: Double,
  val jitterMs: Double,
  val packetLossPct: Double,
  val usedFallbackEdge: Boolean,
)

data class ThroughputResult(
  val mbps: Double,
  val totalBytes: Long,
  val samples: List<Double>,
  val loadedPingMs: Double,
)

/** Zero-dependency pure Android HTTPS speedtest engine modeled on Ookla CLI workflow. */
class SpeedTestEngine {

  private val uploadBlock: ByteArray = ByteArray(64 * 1024).also { Random(42).nextBytes(it) }
  private val activeConnections = CopyOnWriteArrayList<HttpURLConnection>()

  fun abortActiveConnections() {
    for (conn in activeConnections) {
      runCatching { conn.disconnect() }
    }
    activeConnections.clear()
  }

  fun fetchClientMeta(): ClientMeta {
    try {
      val json = JSONObject(httpGetString(CF_META, 6000))
      val ip = json.optString("clientIp", "").ifBlank { "-" }
      val isp =
        json.optString("asOrganization", "").ifBlank {
          json.optString("asn", "").ifBlank { "ISP Tidak Diketahui" }
        }
      return ClientMeta(
        ip = ip,
        isp = isp,
        city = json.optString("city", "-").ifBlank { "-" },
        country = json.optString("country", "-").ifBlank { "-" },
        colo = json.optString("colo", "-").ifBlank { "-" },
      )
    } catch (_: Exception) {
      // fallback below
    }

    return try {
      val json = JSONObject(httpGetString("https://api.ipify.org?format=json", 5000))
      ClientMeta(ip = json.optString("ip", "-"), isp = "Terdeteksi via ipify")
    } catch (_: Exception) {
      ClientMeta(ip = "-", isp = "Offline / Gagal memuat")
    }
  }

  fun fetchServers(): Pair<List<SpeedServer>, Boolean> {
    val list = mutableListOf(DEFAULT_EDGE_SERVERS.first())
    var fetchedOokla = false

    try {
      val raw = httpGetString(OOKLA_SERVERS_API, 7000)
      val arr = JSONArray(raw)
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val id = obj.optString("id", "").ifBlank { continue }
        val host = obj.optString("host", "").ifBlank { continue }
        val sponsor = obj.optString("sponsor", "").ifBlank { "Ookla Node" }
        val name = obj.optString("name", "").ifBlank { "Server" }
        val country = obj.optString("country", "").ifBlank { "-" }
        val distance = obj.optDouble("distance", -1.0).takeIf { it >= 0.0 }?.toInt()
        list.add(
          SpeedServer(
            id = id,
            sponsor = sponsor,
            name = name,
            country = country,
            host = host,
            distanceKm = distance,
            source = ServerSource.OOKLA_LIST,
          )
        )
      }
      fetchedOokla = list.size > 1
    } catch (_: Exception) {
      fetchedOokla = false
    }

    if (!fetchedOokla) {
      list.addAll(DEFAULT_EDGE_SERVERS.drop(1))
    }

    return list to fetchedOokla
  }

  fun probeSinglePing(server: SpeedServer): Double? {
    val targets =
      if (server.source == ServerSource.EDGE_CDN) {
        listOf("$CF_DOWN?bytes=0&p=${System.nanoTime()}")
      } else {
        val h = cleanHost(server.host)
        listOf("https://$h/", "http://$h/")
      }
    for (url in targets) {
      val ms = measureSingleRttMs(url, 4000)
      if (ms != null) return ms
    }
    return null
  }

  fun measurePingStats(
    server: SpeedServer,
    cancelled: AtomicBoolean,
    onProgress: (progress: Float, latestMs: Double?) -> Unit,
  ): PingStats {
    val totalProbes = 8
    val samples = mutableListOf<Double>()
    var failures = 0
    var usedFallback = false

    var activeUrl =
      if (server.source == ServerSource.OOKLA_LIST) {
        "https://${cleanHost(server.host)}/"
      } else {
        "$CF_DOWN?bytes=0"
      }

    // Warmup DNS + TLS
    val warmup = measureSingleRttMs(activeUrl, 4500)
    if (warmup == null && server.source == ServerSource.OOKLA_LIST && !cancelled.get()) {
      activeUrl = "$CF_DOWN?bytes=0"
      usedFallback = true
      measureSingleRttMs(activeUrl, 4500)
    }

    for (i in 1..totalProbes) {
      if (cancelled.get()) break
      val probeUrl = if (activeUrl.contains('?')) "$activeUrl&t=${System.nanoTime()}" else activeUrl
      val rtt = measureSingleRttMs(probeUrl, 4000)
      if (rtt != null) {
        samples.add(rtt)
      } else {
        failures++
      }
      onProgress(i.toFloat() / totalProbes.toFloat(), rtt)
      if (i < totalProbes && !cancelled.get()) {
        runCatching { Thread.sleep(85L) }
      }
    }

    if (samples.isEmpty()) {
      return PingStats(0.0, 0.0, 0.0, 0.0, 100.0, usedFallback)
    }

    val avg = samples.average()
    val low = samples.minOrNull() ?: avg
    val high = samples.maxOrNull() ?: avg
    val jitter =
      if (samples.size >= 2) {
        var sum = 0.0
        for (i in 1 until samples.size) sum += abs(samples[i] - samples[i - 1])
        sum / (samples.size - 1)
      } else {
        0.0
      }

    return PingStats(
      avgMs = avg,
      lowMs = low,
      highMs = high,
      jitterMs = jitter,
      packetLossPct = (failures.toDouble() / totalProbes.toDouble()) * 100.0,
      usedFallbackEdge = usedFallback,
    )
  }

  fun measureDownload(
    mode: ConnectionMode,
    cancelled: AtomicBoolean,
    onProgress: (progress: Float, mbps: Double, totalBytes: Long, samples: List<Double>) -> Unit,
  ): ThroughputResult {
    val chunkLadder = longArrayOf(262_144L, 1_048_576L, 4_194_304L, 10_485_760L, 26_214_400L)
    val totalBytes = AtomicLong(0L)
    val stopFlag = AtomicBoolean(false)
    val startNs = System.nanoTime()
    val samples = Collections.synchronizedList(mutableListOf<Double>())
    val loadedPings = Collections.synchronizedList(mutableListOf<Double>())

    val pool = Executors.newFixedThreadPool(mode.streams + 1)
    val doneLatch = CountDownLatch(mode.streams)

    // Loaded latency probe thread
    pool.execute {
      runCatching { Thread.sleep(650L) }
      while (!stopFlag.get() && !cancelled.get()) {
        val rtt = measureSingleRttMs("$CF_DOWN?bytes=0&p=${System.nanoTime()}", 3000)
        if (rtt != null) loadedPings.add(rtt)
        runCatching { Thread.sleep(850L) }
      }
    }

    // Download stream workers
    for (w in 0 until mode.streams) {
      pool.execute {
        try {
          val buffer = ByteArray(64 * 1024)
          var chunkIdx = w.coerceAtMost(1)
          while (!stopFlag.get() && !cancelled.get()) {
            val bytes = chunkLadder[chunkIdx.coerceAtMost(chunkLadder.lastIndex)]
            val conn = openConnection("$CF_DOWN?bytes=$bytes&r=${System.nanoTime()}", "GET", 6000, 10000)
            activeConnections.add(conn)
            try {
              if (conn.responseCode in 200..299) {
                conn.inputStream.use { stream ->
                  while (!stopFlag.get() && !cancelled.get()) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    totalBytes.addAndGet(read.toLong())
                  }
                }
              }
            } catch (_: Exception) {
              if (stopFlag.get() || cancelled.get()) break
              runCatching { Thread.sleep(80L) }
            } finally {
              activeConnections.remove(conn)
              runCatching { conn.disconnect() }
            }
            chunkIdx++
          }
        } finally {
          doneLatch.countDown()
        }
      }
    }

    // Sampler loop on caller background thread
    var prevBytes = 0L
    var prevNs = startNs
    while (!cancelled.get()) {
      runCatching { Thread.sleep(SAMPLE_INTERVAL_MS) }
      if (cancelled.get()) break

      val nowNs = System.nanoTime()
      val elapsedMs = (nowNs - startNs) / 1_000_000L
      val currentBytes = totalBytes.get()
      val dtSec = ((nowNs - prevNs) / 1_000_000_000.0).coerceAtLeast(0.05)
      val dBytes = (currentBytes - prevBytes).coerceAtLeast(0L)
      val instantMbps = (dBytes * 8.0) / (dtSec * 1_000_000.0)
      val avgMbps = (currentBytes * 8.0) / (((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.1) * 1_000_000.0)
      val displayMbps = if (samples.size < 2) avgMbps else instantMbps * 0.65 + avgMbps * 0.35

      if (currentBytes > 0L) {
        synchronized(samples) {
          samples.add(displayMbps)
          if (samples.size > 60) samples.removeAt(0)
        }
      }

      val snapshot = synchronized(samples) { samples.toList() }
      onProgress((elapsedMs.toFloat() / DOWNLOAD_DURATION_MS).coerceIn(0f, 1f), displayMbps, currentBytes, snapshot)

      prevBytes = currentBytes
      prevNs = nowNs
      if (elapsedMs >= DOWNLOAD_DURATION_MS) break
    }

    stopFlag.set(true)
    abortActiveConnections()
    doneLatch.await(1200L, TimeUnit.MILLISECONDS)
    pool.shutdownNow()

    val finalElapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.1)
    val finalBytes = totalBytes.get()
    val finalSamples = synchronized(samples) { samples.toList() }
    val finalMbps =
      if (finalSamples.size >= 6) {
        finalSamples.drop((finalSamples.size * 0.25).toInt()).average()
      } else {
        (finalBytes * 8.0) / (finalElapsedSec * 1_000_000.0)
      }

    val loadedAvg = synchronized(loadedPings) { if (loadedPings.isNotEmpty()) loadedPings.average() else 0.0 }
    return ThroughputResult(finalMbps.coerceAtLeast(0.0), finalBytes, finalSamples, loadedAvg)
  }

  fun measureUpload(
    mode: ConnectionMode,
    cancelled: AtomicBoolean,
    onProgress: (progress: Float, mbps: Double, totalBytes: Long, samples: List<Double>) -> Unit,
  ): ThroughputResult {
    val uploadSizes = longArrayOf(524_288L, 1_572_864L, 4_194_304L, 8_388_608L)
    val streamCount = mode.streams.coerceAtMost(3)
    val totalBytes = AtomicLong(0L)
    val stopFlag = AtomicBoolean(false)
    val startNs = System.nanoTime()
    val samples = Collections.synchronizedList(mutableListOf<Double>())
    val loadedPings = Collections.synchronizedList(mutableListOf<Double>())

    val pool = Executors.newFixedThreadPool(streamCount + 1)
    val doneLatch = CountDownLatch(streamCount)

    pool.execute {
      runCatching { Thread.sleep(650L) }
      while (!stopFlag.get() && !cancelled.get()) {
        val rtt = measureSingleRttMs("$CF_DOWN?bytes=0&up=${System.nanoTime()}", 3000)
        if (rtt != null) loadedPings.add(rtt)
        runCatching { Thread.sleep(850L) }
      }
    }

    for (w in 0 until streamCount) {
      pool.execute {
        try {
          var chunkIdx = w.coerceAtMost(1)
          while (!stopFlag.get() && !cancelled.get()) {
            val targetBytes = uploadSizes[chunkIdx.coerceAtMost(uploadSizes.lastIndex)]
            val conn = openConnection("$CF_UP?r=${System.nanoTime()}", "POST", 6000, 12000)
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setFixedLengthStreamingMode(targetBytes)
            activeConnections.add(conn)
            try {
              conn.outputStream.use { out ->
                var remaining = targetBytes
                while (remaining > 0L && !stopFlag.get() && !cancelled.get()) {
                  val toWrite = minOf(remaining, uploadBlock.size.toLong()).toInt()
                  out.write(uploadBlock, 0, toWrite)
                  remaining -= toWrite
                  totalBytes.addAndGet(toWrite.toLong())
                }
                out.flush()
              }
              runCatching { conn.responseCode }
            } catch (_: Exception) {
              if (stopFlag.get() || cancelled.get()) break
              runCatching { Thread.sleep(80L) }
            } finally {
              activeConnections.remove(conn)
              runCatching { conn.disconnect() }
            }
            chunkIdx++
          }
        } finally {
          doneLatch.countDown()
        }
      }
    }

    var prevBytes = 0L
    var prevNs = startNs
    while (!cancelled.get()) {
      runCatching { Thread.sleep(SAMPLE_INTERVAL_MS) }
      if (cancelled.get()) break

      val nowNs = System.nanoTime()
      val elapsedMs = (nowNs - startNs) / 1_000_000L
      val currentBytes = totalBytes.get()
      val dtSec = ((nowNs - prevNs) / 1_000_000_000.0).coerceAtLeast(0.05)
      val dBytes = (currentBytes - prevBytes).coerceAtLeast(0L)
      val instantMbps = (dBytes * 8.0) / (dtSec * 1_000_000.0)
      val avgMbps = (currentBytes * 8.0) / (((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.1) * 1_000_000.0)
      val displayMbps = if (samples.size < 2) avgMbps else instantMbps * 0.65 + avgMbps * 0.35

      if (currentBytes > 0L) {
        synchronized(samples) {
          samples.add(displayMbps)
          if (samples.size > 60) samples.removeAt(0)
        }
      }

      val snapshot = synchronized(samples) { samples.toList() }
      onProgress((elapsedMs.toFloat() / UPLOAD_DURATION_MS).coerceIn(0f, 1f), displayMbps, currentBytes, snapshot)

      prevBytes = currentBytes
      prevNs = nowNs
      if (elapsedMs >= UPLOAD_DURATION_MS) break
    }

    stopFlag.set(true)
    abortActiveConnections()
    doneLatch.await(1200L, TimeUnit.MILLISECONDS)
    pool.shutdownNow()

    val finalElapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.1)
    val finalBytes = totalBytes.get()
    val finalSamples = synchronized(samples) { samples.toList() }
    val finalMbps =
      if (finalSamples.size >= 6) {
        finalSamples.drop((finalSamples.size * 0.25).toInt()).average()
      } else {
        (finalBytes * 8.0) / (finalElapsedSec * 1_000_000.0)
      }

    val loadedAvg = synchronized(loadedPings) { if (loadedPings.isNotEmpty()) loadedPings.average() else 0.0 }
    return ThroughputResult(finalMbps.coerceAtLeast(0.0), finalBytes, finalSamples, loadedAvg)
  }

  private fun measureSingleRttMs(url: String, timeoutMs: Int): Double? {
    val startNs = System.nanoTime()
    val conn =
      try {
        openConnection(url, "GET", timeoutMs, timeoutMs)
      } catch (_: Exception) {
        return null
      }
    activeConnections.add(conn)
    return try {
      val code = conn.responseCode
      val ms = (System.nanoTime() - startNs) / 1_000_000.0
      if (code in 200..499) ms else null
    } catch (_: Exception) {
      null
    } finally {
      activeConnections.remove(conn)
      runCatching { conn.disconnect() }
    }
  }

  private fun httpGetString(url: String, timeoutMs: Int): String {
    val conn = openConnection(url, "GET", timeoutMs, timeoutMs)
    try {
      if (conn.responseCode !in 200..299) throw RuntimeException("HTTP ${conn.responseCode}")
      BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
        return reader.readText()
      }
    } finally {
      runCatching { conn.disconnect() }
    }
  }

  private fun openConnection(url: String, method: String, connectMs: Int, readMs: Int): HttpURLConnection {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = method
    conn.connectTimeout = connectMs
    conn.readTimeout = readMs
    conn.useCaches = false
    conn.setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate")
    conn.setRequestProperty("Pragma", "no-cache")
    conn.setRequestProperty("User-Agent", "NetCLI-Speed/1.0")
    conn.instanceFollowRedirects = true
    return conn
  }

  private fun cleanHost(host: String): String =
    host.removePrefix("https://").removePrefix("http://").trimEnd('/')

  companion object {
    const val EDGE_AUTO_ID = "edge-auto"
    private const val CF_BASE = "https://speed.cloudflare.com"
    private const val CF_META = "$CF_BASE/meta"
    private const val CF_DOWN = "$CF_BASE/__down"
    private const val CF_UP = "$CF_BASE/__up"
    private const val OOKLA_SERVERS_API =
      "https://www.speedtest.net/api/js/servers?engine=js&limit=15&https_functional=true"
    private const val DOWNLOAD_DURATION_MS = 6500L
    private const val UPLOAD_DURATION_MS = 6500L
    private const val SAMPLE_INTERVAL_MS = 120L

    val DEFAULT_EDGE_SERVERS: List<SpeedServer> =
      listOf(
        SpeedServer(
          id = EDGE_AUTO_ID,
          sponsor = "Cloudflare Edge",
          name = "Otomatis Terdekat",
          country = "Global Anycast",
          host = "speed.cloudflare.com",
          source = ServerSource.EDGE_CDN,
          isAuto = true,
        ),
        SpeedServer(
          id = "edge-http2",
          sponsor = "Cloudflare",
          name = "Speed Edge HTTPS",
          country = "Anycast CDN",
          host = "speed.cloudflare.com",
          source = ServerSource.EDGE_CDN,
        ),
      )
  }
}
