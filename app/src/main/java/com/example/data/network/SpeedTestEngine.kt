package com.example.data.network

import com.example.data.model.ClientMeta
import com.example.data.model.ConnectionMode
import com.example.data.model.MatchedServer
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.Locale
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

/** Ultra-light zero-dependency speedtest engine with automatic ISP/network server matching. */
class SpeedTestEngine {

  private val uploadBlock: ByteArray = ByteArray(64 * 1024).also { Random(42).nextBytes(it) }
  private val activeConnections = CopyOnWriteArrayList<HttpURLConnection>()
  private val activeSockets = CopyOnWriteArrayList<Socket>()

  fun abortActiveConnections() {
    for (conn in activeConnections) {
      runCatching { conn.disconnect() }
    }
    activeConnections.clear()
    for (sock in activeSockets) {
      runCatching { sock.close() }
    }
    activeSockets.clear()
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

  /** Automatically selects the best Ookla server matching the user's connected ISP and location. */
  fun resolveBestServerForIsp(meta: ClientMeta): MatchedServer {
    val edgeFallback =
      MatchedServer(
        id = EDGE_ID,
        sponsor = EDGE_SPONSOR,
        name = if (meta.colo != "-" && meta.colo.isNotBlank()) meta.colo else EDGE_NAME,
        country = if (meta.country != "-" && meta.country.isNotBlank()) meta.country else EDGE_COUNTRY,
        host = "speed.cloudflare.com",
        isIspMatch = false,
        isOoklaNode = false,
      )

    val candidates = mutableListOf<MatchedServer>()
    val ispTokens = extractIspTokens(meta.isp)

    try {
      val raw = httpGetString(OOKLA_SERVERS_API, 6500)
      val arr = JSONArray(raw)
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val id = obj.optString("id", "").ifBlank { continue }
        val host = obj.optString("host", "").ifBlank { continue }
        val sponsor = obj.optString("sponsor", "").ifBlank { "Speedtest Node" }
        val name = obj.optString("name", "").ifBlank { meta.city }
        val country = obj.optString("country", "").ifBlank { meta.country }
        val distance = obj.optDouble("distance", -1.0).takeIf { it >= 0.0 }?.toInt()
        val matched = isSponsorMatchingIsp(sponsor, ispTokens)
        candidates.add(
          MatchedServer(
            id = id,
            sponsor = sponsor,
            name = name,
            country = country,
            host = host,
            distanceKm = distance,
            isIspMatch = matched,
            isOoklaNode = true,
          )
        )
      }
    } catch (_: Exception) {
      return edgeFallback
    }

    if (candidates.isEmpty()) return edgeFallback

    // Prioritize servers matching the connected ISP first, then closest distance
    val ordered =
      candidates
        .sortedWith(
          compareBy<MatchedServer> { !it.isIspMatch }
            .thenBy { it.distanceKm ?: Int.MAX_VALUE }
        )
        .take(5)

    // Probe TCP RTT quickly in parallel (pre-resolved DNS, 1 true network RTT without TLS/HTTP overhead)
    val pool = Executors.newFixedThreadPool(ordered.size.coerceAtMost(4))
    val results = Collections.synchronizedList(mutableListOf<MatchedServer>())
    val latch = CountDownLatch(ordered.size)

    for (srv in ordered) {
      pool.execute {
        try {
          val target = resolveReachableEndpoint(srv, 1800)
          val bestRtt =
            if (target != null && !target.usedFallbackEdge) {
              // Warmup ARP/route with first connect, then record second connect as true RTT
              measureTcpRttMs(target.address, target.port, 1600) ?: target.firstRttMs
            } else {
              null
            }
          results.add(srv.copy(pingMs = bestRtt))
        } finally {
          latch.countDown()
        }
      }
    }
    runCatching { latch.await(4000L, TimeUnit.MILLISECONDS) }
    pool.shutdownNow()

    val reachableIsp =
      results.filter { it.isIspMatch && it.pingMs != null }.minByOrNull { it.pingMs!! }
    if (reachableIsp != null) return reachableIsp

    val bestReachable = results.filter { it.pingMs != null }.minByOrNull { it.pingMs!! }
    if (bestReachable != null) return bestReachable

    // Even if direct TCP probe is blocked by firewall, still surface the best ISP metadata match
    return ordered.firstOrNull() ?: edgeFallback
  }

  fun measurePingStats(
    server: MatchedServer,
    cancelled: AtomicBoolean,
    onProgress: (progress: Float, latestMs: Double?) -> Unit,
  ): PingStats {
    val totalProbes = 10
    val samples = mutableListOf<Double>()
    var failures = 0

    // Pre-resolve DNS once and find a reachable port before timing RTT (avoids DNS/TLS/redirect bloat)
    val target = resolveReachableEndpoint(server, 2200)
    val usedFallback = target?.usedFallbackEdge ?: true

    if (target == null) {
      // Fallback to HTTPS keep-alive probe only if raw TCP sockets are completely blocked
      val url = "$CF_DOWN?bytes=0"
      measureSingleRttMs("$url&t=${System.nanoTime()}", 3500)
      for (i in 1..totalProbes) {
        if (cancelled.get()) break
        val rtt = measureSingleRttMs("$url&t=${System.nanoTime()}", 3500)
        if (rtt != null) samples.add(rtt) else failures++
        onProgress(i.toFloat() / totalProbes.toFloat(), rtt)
        if (i < totalProbes && !cancelled.get()) runCatching { Thread.sleep(60L) }
      }
    } else {
      // Extra warmup probe already ran in resolveReachableEndpoint; now measure pure TCP SYN/SYN-ACK RTT
      for (i in 1..totalProbes) {
        if (cancelled.get()) break
        val rtt = measureTcpRttMs(target.address, target.port, 2500)
        if (rtt != null) samples.add(rtt) else failures++
        onProgress(i.toFloat() / totalProbes.toFloat(), rtt)
        if (i < totalProbes && !cancelled.get()) runCatching { Thread.sleep(60L) }
      }
    }

    if (samples.isEmpty()) {
      return PingStats(0.0, 0.0, 0.0, 0.0, 100.0, usedFallback)
    }

    val sorted = samples.sorted()
    val low = sorted.first()
    val high = sorted.last()
    // Trim the single worst outlier when we have enough samples (closer to Ookla CLI idle latency)
    val trimmed = if (sorted.size >= 5) sorted.dropLast(1) else sorted
    val avg = trimmed.average()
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

    pool.execute {
      val edgeAddr = runCatching { InetAddress.getByName(EDGE_HOST) }.getOrNull()
      runCatching { Thread.sleep(600L) }
      while (!stopFlag.get() && !cancelled.get()) {
        val rtt =
          if (edgeAddr != null) measureTcpRttMs(edgeAddr, 443, 2500)
          else measureSingleRttMs("$CF_DOWN?bytes=0&p=${System.nanoTime()}", 3000)
        if (rtt != null) loadedPings.add(rtt)
        runCatching { Thread.sleep(700L) }
      }
    }

    for (w in 0 until mode.streams) {
      pool.execute {
        try {
          val buffer = ByteArray(64 * 1024)
          var chunkIdx = w.coerceAtMost(1)
          while (!stopFlag.get() && !cancelled.get()) {
            val bytes = chunkLadder[chunkIdx.coerceAtMost(chunkLadder.lastIndex)]
            val conn =
              openConnection("$CF_DOWN?bytes=$bytes&r=${System.nanoTime()}", "GET", 6000, 10000)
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
      val avgMbps =
        (currentBytes * 8.0) /
          (((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.1) * 1_000_000.0)
      val displayMbps = if (samples.size < 2) avgMbps else instantMbps * 0.65 + avgMbps * 0.35

      if (currentBytes > 0L) {
        synchronized(samples) {
          samples.add(displayMbps)
          if (samples.size > 60) samples.removeAt(0)
        }
      }

      val snapshot = synchronized(samples) { samples.toList() }
      onProgress(
        (elapsedMs.toFloat() / DOWNLOAD_DURATION_MS).coerceIn(0f, 1f),
        displayMbps,
        currentBytes,
        snapshot,
      )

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

    val loadedAvg =
      synchronized(loadedPings) { if (loadedPings.isNotEmpty()) loadedPings.average() else 0.0 }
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
      val edgeAddr = runCatching { InetAddress.getByName(EDGE_HOST) }.getOrNull()
      runCatching { Thread.sleep(600L) }
      while (!stopFlag.get() && !cancelled.get()) {
        val rtt =
          if (edgeAddr != null) measureTcpRttMs(edgeAddr, 443, 2500)
          else measureSingleRttMs("$CF_DOWN?bytes=0&up=${System.nanoTime()}", 3000)
        if (rtt != null) loadedPings.add(rtt)
        runCatching { Thread.sleep(700L) }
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
      val avgMbps =
        (currentBytes * 8.0) /
          (((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.1) * 1_000_000.0)
      val displayMbps = if (samples.size < 2) avgMbps else instantMbps * 0.65 + avgMbps * 0.35

      if (currentBytes > 0L) {
        synchronized(samples) {
          samples.add(displayMbps)
          if (samples.size > 60) samples.removeAt(0)
        }
      }

      val snapshot = synchronized(samples) { samples.toList() }
      onProgress(
        (elapsedMs.toFloat() / UPLOAD_DURATION_MS).coerceIn(0f, 1f),
        displayMbps,
        currentBytes,
        snapshot,
      )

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

    val loadedAvg =
      synchronized(loadedPings) { if (loadedPings.isNotEmpty()) loadedPings.average() else 0.0 }
    return ThroughputResult(finalMbps.coerceAtLeast(0.0), finalBytes, finalSamples, loadedAvg)
  }

  private fun extractIspTokens(isp: String): List<String> {
    val stopWords =
      setOf(
        "pt", "tbk", "inc", "ltd", "llc", "corp", "corporation", "co", "com", "net",
        "network", "networks", "telecom", "telecommunications", "telekomunikasi",
        "communications", "indonesia", "persero", "internet", "isp", "services", "group",
      )
    return isp
      .lowercase(Locale.US)
      .split(Regex("[^a-z0-9]+"))
      .filter { it.length >= 3 && it !in stopWords }
      .distinct()
  }

  private fun isSponsorMatchingIsp(sponsor: String, ispTokens: List<String>): Boolean {
    if (ispTokens.isEmpty()) return false
    val norm = sponsor.lowercase(Locale.US)
    return ispTokens.any { token -> norm.contains(token) }
  }

  private data class ResolvedTarget(
    val address: InetAddress,
    val port: Int,
    val usedFallbackEdge: Boolean,
    val firstRttMs: Double,
  )

  private fun parseHostPort(rawHost: String, defaultPort: Int): Pair<String, Int> {
    val stripped =
      rawHost
        .removePrefix("https://")
        .removePrefix("http://")
        .substringBefore('/')
        .trim()
    val colonIdx = stripped.lastIndexOf(':')
    return if (colonIdx > 0 && colonIdx < stripped.lastIndex && !stripped.contains(']')) {
      val h = stripped.substring(0, colonIdx)
      val p = stripped.substring(colonIdx + 1).toIntOrNull() ?: defaultPort
      h to p
    } else {
      stripped to defaultPort
    }
  }

  private fun resolveReachableEndpoint(server: MatchedServer, timeoutMs: Int): ResolvedTarget? {
    if (server.isOoklaNode) {
      val (host, declaredPort) = parseHostPort(server.host, 8080)
      val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
      if (addr != null) {
        val ports = listOf(declaredPort, 443, 80).distinct()
        for (port in ports) {
          val rtt = measureTcpRttMs(addr, port, timeoutMs)
          if (rtt != null) {
            return ResolvedTarget(addr, port, usedFallbackEdge = false, firstRttMs = rtt)
          }
        }
      }
    }

    val edgeAddr = runCatching { InetAddress.getByName(EDGE_HOST) }.getOrNull() ?: return null
    val edgeRtt = measureTcpRttMs(edgeAddr, 443, timeoutMs) ?: return null
    return ResolvedTarget(
      edgeAddr,
      443,
      usedFallbackEdge = server.isOoklaNode,
      firstRttMs = edgeRtt,
    )
  }

  private fun measureTcpRttMs(address: InetAddress, port: Int, timeoutMs: Int): Double? {
    val socket = Socket()
    activeSockets.add(socket)
    return try {
      socket.tcpNoDelay = true
      val endpoint = InetSocketAddress(address, port)
      val startNs = System.nanoTime()
      socket.connect(endpoint, timeoutMs)
      (System.nanoTime() - startNs) / 1_000_000.0
    } catch (_: Exception) {
      null
    } finally {
      activeSockets.remove(socket)
      runCatching { socket.close() }
    }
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

  private fun openConnection(
    url: String,
    method: String,
    connectMs: Int,
    readMs: Int,
  ): HttpURLConnection {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = method
    conn.connectTimeout = connectMs
    conn.readTimeout = readMs
    conn.useCaches = false
    conn.setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate")
    conn.setRequestProperty("Pragma", "no-cache")
    conn.setRequestProperty("User-Agent", "NetCLI-Speed/2.0")
    conn.instanceFollowRedirects = true
    return conn
  }

  companion object {
    const val EDGE_ID = "edge-auto"
    const val EDGE_SPONSOR = "Cloudflare Edge"
    const val EDGE_NAME = "Otomatis Terdekat"
    const val EDGE_COUNTRY = "Global Anycast"
    private const val EDGE_HOST = "speed.cloudflare.com"
    private const val CF_BASE = "https://$EDGE_HOST"
    private const val CF_META = "$CF_BASE/meta"
    private const val CF_DOWN = "$CF_BASE/__down"
    private const val CF_UP = "$CF_BASE/__up"
    private const val OOKLA_SERVERS_API =
      "https://www.speedtest.net/api/js/servers?engine=js&limit=15&https_functional=true"
    private const val DOWNLOAD_DURATION_MS = 6500L
    private const val UPLOAD_DURATION_MS = 6500L
    private const val SAMPLE_INTERVAL_MS = 120L
  }
}
