package com.example.data.network

import com.example.data.model.ClientMeta
import com.example.data.model.ConnectionMode
import com.example.data.model.MatchedServer
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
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
  val protocol: String = "TCP",
)

data class ThroughputResult(
  val mbps: Double,
  val totalBytes: Long,
  val samples: List<Double>,
  val loadedPingMs: Double,
)

/** Ultra-light zero-dependency speedtest engine using Ookla Speedtest.net public protocol. */
class SpeedTestEngine {

  private val uploadBlock: ByteArray = ByteArray(64 * 1024).also { Random(42).nextBytes(it) }
  private val activeConnections = CopyOnWriteArrayList<HttpURLConnection>()
  private val activeSockets = CopyOnWriteArrayList<Socket>()
  private val activePingProcesses = CopyOnWriteArrayList<Process>()

  fun abortActiveConnections() {
    for (proc in activePingProcesses) {
      runCatching { proc.destroy() }
    }
    activePingProcesses.clear()
    for (conn in activeConnections) {
      runCatching { conn.disconnect() }
    }
    activeConnections.clear()
    for (sock in activeSockets) {
      runCatching { sock.close() }
    }
    activeSockets.clear()
  }

  /** Fetches the exact ISP name, public IP, and coordinates from Ookla's speedtest-config.php first. */
  fun fetchClientMeta(): ClientMeta {
    try {
      val xml = httpGetString(OOKLA_CONFIG_URL, 6000)
      val clientTag = Regex("""<client\b[^>]*>""").find(xml)?.value
      if (clientTag != null) {
        val ip = extractXmlAttr(clientTag, "ip")?.let(::unescapeXml).orEmpty().ifBlank { "-" }
        val isp =
          extractXmlAttr(clientTag, "isp")?.let(::unescapeXml).orEmpty().ifBlank { "ISP Tidak Diketahui" }
        val country = extractXmlAttr(clientTag, "country")?.let(::unescapeXml).orEmpty().ifBlank { "-" }
        val lat = extractXmlAttr(clientTag, "lat")?.toDoubleOrNull()
        val lon = extractXmlAttr(clientTag, "lon")?.toDoubleOrNull()
        if (ip != "-" || isp != "ISP Tidak Diketahui") {
          return ClientMeta(
            ip = ip,
            isp = isp,
            city = "-",
            country = country,
            colo = "-",
            lat = lat,
            lon = lon,
          )
        }
      }
    } catch (_: Exception) {
      // fallback to Cloudflare meta below
    }

    try {
      val json = JSONObject(httpGetString(CF_META, 6000))
      val ip = json.optString("clientIp", "").ifBlank { "-" }
      val isp =
        json.optString("asOrganization", "").ifBlank {
          json.optString("asn", "").ifBlank { "ISP Tidak Diketahui" }
        }
      val lat = json.optString("latitude", "").toDoubleOrNull()
      val lon = json.optString("longitude", "").toDoubleOrNull()
      return ClientMeta(
        ip = ip,
        isp = isp,
        city = json.optString("city", "-").ifBlank { "-" },
        country = json.optString("country", "-").ifBlank { "-" },
        colo = json.optString("colo", "-").ifBlank { "-" },
        lat = lat,
        lon = lon,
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

  /** Automatically selects the best Ookla server matching the connected ISP and lowest real PING/PONG RTT. */
  fun resolveBestServerForIsp(meta: ClientMeta): MatchedServer {
    val edgeFallback =
      MatchedServer(
        id = EDGE_ID,
        sponsor = EDGE_SPONSOR,
        name = if (meta.colo != "-" && meta.colo.isNotBlank()) meta.colo else EDGE_NAME,
        country = if (meta.country != "-" && meta.country.isNotBlank()) meta.country else EDGE_COUNTRY,
        host = EDGE_HOST,
        isIspMatch = false,
        isOoklaNode = false,
      )

    val ispTokens = extractIspTokens(meta.isp)
    val byId = LinkedHashMap<String, MatchedServer>()

    fun ingestJsonArray(raw: String) {
      val arr = JSONArray(raw)
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val id = obj.optString("id", "").ifBlank { continue }
        if (byId.containsKey(id)) continue
        val host = obj.optString("host", "").ifBlank { continue }
        val sponsor = obj.optString("sponsor", "").ifBlank { "Speedtest Node" }
        val name = obj.optString("name", "").ifBlank { meta.city }
        val country = obj.optString("country", "").ifBlank { meta.country }
        val srvLat = obj.optString("lat", "").toDoubleOrNull()
        val srvLon = obj.optString("lon", "").toDoubleOrNull()
        val distance =
          if (meta.lat != null && meta.lon != null && srvLat != null && srvLon != null) {
            haversineKm(meta.lat, meta.lon, srvLat, srvLon)
          } else {
            obj.optDouble("distance", -1.0).takeIf { it >= 0.0 }?.toInt()
          }
        val matched = isSponsorMatchingIsp(sponsor, ispTokens)
        byId[id] =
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
      }
    }

    // 1. Fetch nearby Ookla servers
    runCatching { ingestJsonArray(httpGetString(OOKLA_SERVERS_API, 6500)) }

    // 2. Also search directly by primary ISP keyword so local ISP servers aren't missed
    val primarySearch = pickPrimarySearchTerm(meta.isp, ispTokens)
    if (primarySearch != null) {
      val encoded = runCatching { URLEncoder.encode(primarySearch, "UTF-8") }.getOrNull()
      if (encoded != null) {
        val searchUrl =
          "https://www.speedtest.net/api/js/servers?engine=js&search=$encoded&limit=10&https_functional=true"
        runCatching { ingestJsonArray(httpGetString(searchUrl, 5000)) }
      }
    }

    if (byId.isEmpty()) return edgeFallback

    val allCandidates = byId.values.toList()
    val ispClosest =
      allCandidates.filter { it.isIspMatch }.sortedBy { it.distanceKm ?: Int.MAX_VALUE }.take(4)
    val overallClosest =
      allCandidates.sortedBy { it.distanceKm ?: Int.MAX_VALUE }.take(3)
    val toProbe = (ispClosest + overallClosest).distinctBy { it.id }.take(6)

    // Probe using persistent Ookla TCP HI/PING/PONG (same protocol as Ookla CLI)
    val pool = Executors.newFixedThreadPool(toProbe.size.coerceAtMost(4))
    val results = Collections.synchronizedList(mutableListOf<MatchedServer>())
    val latch = CountDownLatch(toProbe.size)

    for (srv in toProbe) {
      pool.execute {
        try {
          val rtt = probeServerBestRttMs(srv, 1800)
          results.add(srv.copy(pingMs = rtt))
        } finally {
          latch.countDown()
        }
      }
    }
    runCatching { latch.await(4800L, TimeUnit.MILLISECONDS) }
    pool.shutdownNow()

    val bestOverall = results.filter { it.pingMs != null }.minByOrNull { it.pingMs!! }
    val bestIsp = results.filter { it.isIspMatch && it.pingMs != null }.minByOrNull { it.pingMs!! }

    // Prefer matching ISP node only if within 5 ms of the fastest local node (prevents inflated ping)
    if (bestIsp != null && (bestOverall == null || bestIsp.pingMs!! <= bestOverall.pingMs!! + 5.0)) {
      return bestIsp
    }
    if (bestOverall != null) return bestOverall

    return toProbe.firstOrNull() ?: edgeFallback
  }

  /**
   * Measures true low-overhead idle ping, jitter, and packet loss:
   * Tier 0: native kernel ICMP /system/bin/ping (exact L3 RTT, zero Java/TCP/TLS overhead)
   * Tier 1: persistent OoklaServer TCP HI -> PING/PONG on port 8080
   * Tier 2: pre-resolved single-RTT TCP connect probe
   * Tier 3: HTTPS probe fallback
   */
  fun measurePingStats(
    server: MatchedServer,
    cancelled: AtomicBoolean,
    onProgress: (progress: Float, latestMs: Double?) -> Unit,
  ): PingStats {
    val totalProbes = 8
    val samples = mutableListOf<Double>()
    var failures = 0
    var usedFallback = false
    var protocolLabel = "ICMP Ping"

    val (host, declaredPort) = parseHostPort(server.host, if (server.isOoklaNode) 8080 else 443)
    val resolvedAddr = runCatching { InetAddress.getByName(host) }.getOrNull()
    val ipLiteral = resolvedAddr?.hostAddress

    // Tier 0: Native Android kernel ICMP ping (lowest true latency when allowed by network)
    if (ipLiteral != null && isValidIpLiteral(ipLiteral) && !cancelled.get()) {
      val icmp = runIcmpPingBatch(ipLiteral, totalProbes, cancelled, onProgress)
      if (icmp.samples.isNotEmpty()) {
        samples.addAll(icmp.samples)
        failures = icmp.failures
        protocolLabel = "ICMP Ping ($ipLiteral)"
      }
    }

    // Tier 1: Persistent OoklaServer TCP HI / PING / PONG
    if (samples.isEmpty() && !cancelled.get()) {
      val session =
        if (server.isOoklaNode && resolvedAddr != null) {
          openOoklaPingSession(resolvedAddr, declaredPort, 2000)
        } else {
          null
        }

      if (session != null) {
        protocolLabel = "Ookla TCP PONG ($declaredPort)"
        session.use { s ->
          // 3 warmup probes discarded to eliminate Wi-Fi radio wake-up latency
          repeat(3) {
            if (!cancelled.get()) s.pingOnce()
          }
          for (i in 1..totalProbes) {
            if (cancelled.get()) break
            val rtt = s.pingOnce()
            if (rtt != null) samples.add(rtt) else failures++
            onProgress(i.toFloat() / totalProbes.toFloat(), rtt)
            if (i < totalProbes && !cancelled.get()) runCatching { Thread.sleep(45L) }
          }
        }
      } else {
        // Tier 2: Pre-resolved single-RTT TCP connect probe
        val target = resolveReachableEndpoint(server, 2000)
        usedFallback = target?.usedFallbackEdge ?: true
        if (target != null) {
          protocolLabel =
            if (usedFallback) "Edge TCP RTT (443)" else "Server TCP RTT (${target.port})"
          repeat(2) {
            if (!cancelled.get()) measureTcpRttMs(target.address, target.port, 1800)
          }
          for (i in 1..totalProbes) {
            if (cancelled.get()) break
            val rtt = measureTcpRttMs(target.address, target.port, 2000)
            if (rtt != null) samples.add(rtt) else failures++
            onProgress(i.toFloat() / totalProbes.toFloat(), rtt)
            if (i < totalProbes && !cancelled.get()) runCatching { Thread.sleep(45L) }
          }
        } else {
          // Tier 3: HTTPS probe fallback only if ICMP and raw TCP sockets are blocked
          protocolLabel = "HTTPS Fallback"
          val url = "$CF_DOWN?bytes=0"
          measureSingleRttMs("$url&t=${System.nanoTime()}", 3000)
          for (i in 1..totalProbes) {
            if (cancelled.get()) break
            val rtt = measureSingleRttMs("$url&t=${System.nanoTime()}", 3000)
            if (rtt != null) samples.add(rtt) else failures++
            onProgress(i.toFloat() / totalProbes.toFloat(), rtt)
            if (i < totalProbes && !cancelled.get()) runCatching { Thread.sleep(50L) }
          }
        }
      }
    }

    if (samples.isEmpty()) {
      return PingStats(0.0, 0.0, 0.0, 0.0, 100.0, usedFallback, protocolLabel)
    }

    val sorted = samples.sorted()
    val low = sorted.first()
    val high = sorted.last()
    // Use lower-half mean (floor RTT) so Wi-Fi beacon/power-save spikes don't inflate reported ping
    val floorCount = (sorted.size / 2).coerceAtLeast(1)
    val avg = sorted.take(floorCount).average()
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
      protocol = protocolLabel,
    )
  }

  fun measureDownload(
    mode: ConnectionMode,
    server: MatchedServer,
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

    pool.execute { runLoadedPingLoop(server, stopFlag, cancelled, loadedPings) }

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
    server: MatchedServer,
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

    pool.execute { runLoadedPingLoop(server, stopFlag, cancelled, loadedPings) }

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

  private fun runLoadedPingLoop(
    server: MatchedServer,
    stopFlag: AtomicBoolean,
    cancelled: AtomicBoolean,
    loadedPings: MutableList<Double>,
  ) {
    val (host, declaredPort) = parseHostPort(server.host, if (server.isOoklaNode) 8080 else 443)
    val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
    val session =
      if (server.isOoklaNode && addr != null) openOoklaPingSession(addr, declaredPort, 2000)
      else null
    if (session != null) {
      session.use { s ->
        runCatching { Thread.sleep(500L) }
        while (!stopFlag.get() && !cancelled.get()) {
          val rtt = s.pingOnce()
          if (rtt != null) loadedPings.add(rtt)
          runCatching { Thread.sleep(650L) }
        }
      }
      return
    }
    val edgeAddr = runCatching { InetAddress.getByName(EDGE_HOST) }.getOrNull()
    runCatching { Thread.sleep(500L) }
    while (!stopFlag.get() && !cancelled.get()) {
      val rtt =
        if (edgeAddr != null) measureTcpRttMs(edgeAddr, 443, 2500)
        else measureSingleRttMs("$CF_DOWN?bytes=0&lp=${System.nanoTime()}", 3000)
      if (rtt != null) loadedPings.add(rtt)
      runCatching { Thread.sleep(650L) }
    }
  }

  private fun extractIspTokens(isp: String): List<String> {
    val stopWords =
      setOf(
        "pt", "tbk", "inc", "ltd", "llc", "corp", "corporation", "co", "com", "net",
        "persero", "group", "services", "international", "global", "networks", "network",
      )
    val base =
      isp
        .lowercase(Locale.US)
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 2 && it !in stopWords }
        .toMutableSet()

    // Expand common Indonesian & satellite ISP aliases so Speedtest sponsors match accurately
    val norm = isp.lowercase(Locale.US)
    val compact = norm.replace(Regex("[^a-z0-9]"), "")
    if (norm.contains("telekomunikasi") || norm.contains("indihome") || norm.contains("telkom")) {
      base.add("telkom")
      base.add("indihome")
      base.add("telkomsel")
    }
    if (norm.contains("linknet") || norm.contains("first media") || compact.contains("firstmedia")) {
      base.add("first media")
      base.add("linknet")
      base.add("firstmedia")
    }
    if (norm.contains("indosat") || norm.contains("ooredoo") || norm.contains("hifi") || Regex("""\bioh\b""").containsMatchIn(norm)) {
      base.add("indosat")
      base.add("ioh")
    }
    if (Regex("""\bxl\b""").containsMatchIn(norm) || norm.contains("axiata")) {
      base.add("xl")
      base.add("axiata")
    }
    if (norm.contains("starlink") || norm.contains("spacex")) {
      base.add("starlink")
      base.add("spacex")
    }
    if (compact.contains("starlite")) base.add("starlite")
    if (Regex("""\bira\b""").containsMatchIn(norm) || compact.contains("iranet") || compact.contains("iraset")) {
      base.add("ira")
    }
    if (norm.contains("biznet")) base.add("biznet")
    if (norm.contains("myrepublic") || norm.contains("republic")) base.add("myrepublic")
    if (Regex("""\bmnc\b""").containsMatchIn(norm)) base.add("mnc")
    if (Regex("""\bcbn\b""").containsMatchIn(norm) || norm.contains("cyberindo")) base.add("cbn")
    if (norm.contains("oxygen") || norm.contains("moratel")) base.add("moratel")
    if (norm.contains("icon") || norm.contains("indonesia comnets") || Regex("""\bpln\b""").containsMatchIn(norm)) {
      base.add("icon")
    }
    if (norm.contains("smartfren")) base.add("smartfren")
    if (compact.contains("balifiber")) base.add("balifiber")
    if (norm.contains("iforte")) base.add("iforte")
    if (compact.contains("fiberstar")) base.add("fiberstar")
    if (norm.contains("hypernet")) base.add("hypernet")
    if (norm.contains("lintasarta")) base.add("lintasarta")
    if (norm.contains("nusanet")) base.add("nusanet")
    if (norm.contains("citranet")) base.add("citranet")
    if (norm.contains("maxindo")) base.add("maxindo")
    if (norm.contains("radnet")) base.add("radnet")
    return base.toList()
  }

  private fun pickPrimarySearchTerm(isp: String, tokens: List<String>): String? {
    val norm = isp.lowercase(Locale.US)
    val compact = norm.replace(Regex("[^a-z0-9]"), "")
    val genericSkip =
      setOf(
        "indonesia", "internet", "telecom", "telecommunications", "communications",
        "media", "digital", "provider", "data", "solusi", "solution", "solutions",
        "teknologi", "technology", "jaringan", "akses", "sarana", "mandiri", "utama",
      )
    return when {
      norm.contains("telekomunikasi") || norm.contains("indihome") || norm.contains("telkomsel") ->
        "Telkom"
      norm.contains("starlink") || norm.contains("spacex") -> "Starlink"
      compact.contains("starlite") -> "Starlite"
      Regex("""\bira\b""").containsMatchIn(norm) -> "IRA"
      norm.contains("biznet") -> "Biznet"
      norm.contains("myrepublic") -> "MyRepublic"
      norm.contains("first media") || norm.contains("linknet") -> "First Media"
      norm.contains("indosat") || norm.contains("ooredoo") -> "Indosat"
      norm.contains("axiata") || Regex("""\bxl\b""").containsMatchIn(norm) -> "XL"
      Regex("""\bcbn\b""").containsMatchIn(norm) || norm.contains("cyberindo") -> "CBN"
      norm.contains("oxygen") || norm.contains("moratel") -> "Moratelindo"
      norm.contains("icon") || norm.contains("indonesia comnets") -> "Icon"
      norm.contains("smartfren") -> "Smartfren"
      compact.contains("balifiber") -> "BaliFiber"
      norm.contains("iforte") -> "iForte"
      compact.contains("fiberstar") -> "FiberStar"
      norm.contains("hypernet") -> "Hypernet"
      norm.contains("lintasarta") -> "Lintasarta"
      else -> tokens.firstOrNull { it.length >= 3 && it !in genericSkip }
    }
  }

  private fun isSponsorMatchingIsp(sponsor: String, ispTokens: List<String>): Boolean {
    if (ispTokens.isEmpty()) return false
    val norm = sponsor.lowercase(Locale.US)
    val compactSponsor = norm.replace(Regex("[^a-z0-9]"), "")
    val genericSkip =
      setOf(
        "indonesia", "internet", "telecom", "telecommunications", "communications",
        "media", "digital", "provider", "data", "solusi", "solution", "solutions",
        "teknologi", "technology", "jaringan", "akses", "sarana", "mandiri", "utama",
      )
    return ispTokens.any { token ->
      if (token in genericSkip) {
        false
      } else if (token.length <= 4) {
        Regex("""\b${Regex.escape(token)}\b""").containsMatchIn(norm)
      } else {
        val compactToken = token.replace(Regex("[^a-z0-9]"), "")
        norm.contains(token) || (compactToken.length >= 5 && compactSponsor.contains(compactToken))
      }
    }
  }

  private class OoklaPingSession(
    private val socket: Socket,
    private val writer: BufferedWriter,
    private val reader: BufferedReader,
    private val activeSockets: CopyOnWriteArrayList<Socket>,
  ) : Closeable {
    fun pingOnce(): Double? =
      try {
        val ts = System.currentTimeMillis()
        val startNs = System.nanoTime()
        writer.write("PING $ts\n")
        writer.flush()
        val line = reader.readLine() ?: return null
        val rtt = (System.nanoTime() - startNs) / 1_000_000.0
        if (line.startsWith("PONG", ignoreCase = true)) rtt else null
      } catch (_: Exception) {
        null
      }

    override fun close() {
      runCatching {
        writer.write("QUIT\n")
        writer.flush()
      }
      activeSockets.remove(socket)
      runCatching { socket.close() }
    }
  }

  private fun openOoklaPingSession(
    address: InetAddress,
    port: Int,
    timeoutMs: Int,
  ): OoklaPingSession? {
    val socket = Socket()
    activeSockets.add(socket)
    return try {
      socket.tcpNoDelay = true
      socket.soTimeout = timeoutMs
      socket.connect(InetSocketAddress(address, port), timeoutMs)
      val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.US_ASCII))
      val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
      writer.write("HI\n")
      writer.flush()
      val greeting = reader.readLine()
      if (greeting != null && greeting.startsWith("HELLO", ignoreCase = true)) {
        OoklaPingSession(socket, writer, reader, activeSockets)
      } else {
        activeSockets.remove(socket)
        runCatching { socket.close() }
        null
      }
    } catch (_: Exception) {
      activeSockets.remove(socket)
      runCatching { socket.close() }
      null
    }
  }

  private data class IcmpBatchResult(val samples: List<Double>, val failures: Int)

  private fun isValidIpLiteral(value: String): Boolean =
    Regex("""^[0-9a-fA-F.:]+$""").matches(value) && value.length <= 45

  private fun runIcmpPingBatch(
    ipLiteral: String,
    count: Int,
    cancelled: AtomicBoolean,
    onProgress: ((progress: Float, latestMs: Double?) -> Unit)?,
  ): IcmpBatchResult {
    val samples = mutableListOf<Double>()
    val timeRegex = Regex("""time[=<]\s*([\d.]+)\s*ms""")
    val proc =
      try {
        val bin = if (ipLiteral.contains(':')) "/system/bin/ping6" else "/system/bin/ping"
        ProcessBuilder(bin, "-n", "-c", count.toString(), "-i", "0.2", "-W", "1", ipLiteral)
          .redirectErrorStream(true)
          .start()
      } catch (_: Exception) {
        return IcmpBatchResult(emptyList(), count)
      }
    activePingProcesses.add(proc)
    var seen = 0
    try {
      BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
        while (!cancelled.get()) {
          val line = reader.readLine() ?: break
          val match = timeRegex.find(line)
          if (match != null) {
            val ms = match.groupValues[1].toDoubleOrNull()
            if (ms != null && ms >= 0.0) {
              samples.add(ms)
              seen++
              onProgress?.invoke(
                (seen.toFloat() / count.toFloat()).coerceIn(0f, 1f),
                ms,
              )
            }
          }
        }
      }
      if (cancelled.get()) {
        runCatching { proc.destroy() }
      } else {
        runCatching { proc.waitFor(2500L, TimeUnit.MILLISECONDS) }
      }
    } catch (_: Exception) {
      // handled cleanly by caller
    } finally {
      activePingProcesses.remove(proc)
      runCatching { proc.destroy() }
    }
    val failures = (count - samples.size).coerceAtLeast(0)
    return IcmpBatchResult(samples, failures)
  }

  private fun probeServerBestRttMs(srv: MatchedServer, timeoutMs: Int): Double? {
    val (host, declaredPort) = parseHostPort(srv.host, 8080)
    val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
    val ip = addr.hostAddress
    if (ip != null && isValidIpLiteral(ip)) {
      val icmp = runIcmpPingBatch(ip, 2, AtomicBoolean(false), null)
      val minIcmp = icmp.samples.minOrNull()
      if (minIcmp != null) return minIcmp
    }
    val session = openOoklaPingSession(addr, declaredPort, timeoutMs)
    if (session != null) {
      return session.use { s ->
        // Warmup then measure twice, keeping the lower true RTT
        s.pingOnce()
        val r1 = s.pingOnce()
        val r2 = s.pingOnce()
        listOfNotNull(r1, r2).minOrNull()
      }
    }
    val ports = listOf(declaredPort, 443, 80).distinct()
    for (p in ports) {
      val warm = measureTcpRttMs(addr, p, timeoutMs) ?: continue
      return measureTcpRttMs(addr, p, timeoutMs) ?: warm
    }
    return null
  }

  private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
    val r = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a =
      sin(dLat / 2.0).pow(2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2.0).pow(2)
    return (2.0 * r * asin(sqrt(a))).toInt()
  }

  private fun extractXmlAttr(tag: String, attr: String): String? =
    Regex("""\b${Regex.escape(attr)}="([^"]*)"""").find(tag)?.groupValues?.getOrNull(1)

  private fun unescapeXml(value: String): String =
    value
      .replace("&amp;", "&")
      .replace("&quot;", "\"")
      .replace("&apos;", "'")
      .replace("&lt;", "<")
      .replace("&gt;", ">")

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
    conn.setRequestProperty("User-Agent", "NetCLI-Speed/4.0")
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
    private const val OOKLA_CONFIG_URL = "https://www.speedtest.net/speedtest-config.php"
    private const val OOKLA_SERVERS_API =
      "https://www.speedtest.net/api/js/servers?engine=js&limit=25&https_functional=true"
    private const val DOWNLOAD_DURATION_MS = 6500L
    private const val UPLOAD_DURATION_MS = 6500L
    private const val SAMPLE_INTERVAL_MS = 120L
  }
}
