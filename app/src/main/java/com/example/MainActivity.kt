package com.example

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.data.local.SpeedHistoryStore
import com.example.data.model.AppTab
import com.example.data.model.CliFormatter
import com.example.data.model.CliOutputFormat
import com.example.data.model.ClientMeta
import com.example.data.model.ConnectionMode
import com.example.data.model.MatchedServer
import com.example.data.model.NetworkInfo
import com.example.data.model.SpeedResult
import com.example.data.model.TestPhase
import com.example.data.network.NetworkMonitor
import com.example.data.network.SpeedTestEngine
import com.example.ui.AOSP_MONO
import com.example.ui.AOSP_SANS
import com.example.ui.AOSP_SANS_MEDIUM
import com.example.ui.AospPalette
import com.example.ui.SparklineView
import com.example.ui.SpeedGaugeView
import com.example.ui.applyMinTouchTarget
import com.example.ui.buildAospPalette
import com.example.ui.dp
import com.example.ui.dpF
import com.example.ui.rippleRounded
import com.example.ui.roundedCard
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {

  private val mainHandler = Handler(Looper.getMainLooper())
  private val ioPool = Executors.newCachedThreadPool()
  private val engine = SpeedTestEngine()
  private lateinit var historyStore: SpeedHistoryStore
  private lateinit var networkMonitor: NetworkMonitor

  // State
  private var isDarkTheme = false
  private lateinit var palette: AospPalette
  private var currentTab = AppTab.TEST
  private var connectionMode = ConnectionMode.MULTI
  private var cliFormat = CliOutputFormat.HUMAN
  private var networkInfo = NetworkInfo()
  private var clientMeta = ClientMeta()
  private var matchedServer = MatchedServer()
  private var lastNetworkKey = ""
  private var isMatchingServer = false
  private var refreshRunnable: Runnable? = null
  private val refreshSeq = AtomicInteger(0)
  private var history: List<SpeedResult> = emptyList()

  // Live speedtest state
  private var phase = TestPhase.IDLE
  private var phaseProgress = 0f
  private var currentSpeedMbps = 0.0
  private var downloadMbps = 0.0
  private var uploadMbps = 0.0
  private var pingMs = 0.0
  private var jitterMs = 0.0
  private var packetLossPct = 0.0
  private var loadedDlPingMs = 0.0
  private var loadedUlPingMs = 0.0
  private var downloadedBytes = 0L
  private var uploadedBytes = 0L
  private var downloadSamples: List<Double> = emptyList()
  private var uploadSamples: List<Double> = emptyList()
  private var cliLogs: List<String> = emptyList()
  private var lastResult: SpeedResult? = null
  private val testCancelled = AtomicBoolean(false)

  // Dynamic UI refs
  private lateinit var contentHost: FrameLayout
  private lateinit var rootLayout: LinearLayout
  private lateinit var topNetBadge: TextView
  private lateinit var navViews: MutableMap<AppTab, Triple<LinearLayout, FrameLayout, ImageView>>
  private lateinit var navLabels: MutableMap<AppTab, TextView>

  // Test screen live views
  private var gaugeView: SpeedGaugeView? = null
  private var edgeTitleTv: TextView? = null
  private var edgeSubTv: TextView? = null
  private var edgeBadgeTv: TextView? = null
  private var startBtnTv: TextView? = null
  private var startBtnBox: LinearLayout? = null
  private var modeFlagTv: TextView? = null
  private var modeSubTv: TextView? = null
  private var dlValueTv: TextView? = null
  private var dlBytesTv: TextView? = null
  private var dlSpark: SparklineView? = null
  private var ulValueTv: TextView? = null
  private var ulBytesTv: TextView? = null
  private var ulSpark: SparklineView? = null
  private var metricPingTv: TextView? = null
  private var metricJitterTv: TextView? = null
  private var metricLossTv: TextView? = null
  private var metricLoadedTv: TextView? = null
  private var cliStripBodyTv: TextView? = null
  private var offlineBanner: TextView? = null

  // History list container
  private var historyContentBox: LinearLayout? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    isDarkTheme =
      (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    palette = buildAospPalette(this, isDarkTheme)
    historyStore = SpeedHistoryStore(this)
    networkMonitor = NetworkMonitor(this)
    networkInfo = networkMonitor.currentInfo()
    lastNetworkKey = networkInfo.networkKey

    buildShell()

    networkMonitor.start { info ->
      mainHandler.post {
        val keyChanged = info.networkKey != lastNetworkKey
        networkInfo = info
        lastNetworkKey = info.networkKey
        updateTopBadgeAndBanner()
        if (keyChanged) {
          if (info.isConnected) {
            if (!isTestRunning()) {
              scheduleNetworkRefresh(450L)
            }
          } else {
            cancelScheduledRefresh()
            isMatchingServer = false
            clientMeta = ClientMeta(ip = "-", isp = "Offline")
            matchedServer = MatchedServer(name = "Tidak ada koneksi")
            refreshTestViews()
          }
        }
      }
    }
    loadHistoryAsync()
    if (networkInfo.isConnected) {
      refreshNetworkAndServerAsync()
    }
  }

  override fun onDestroy() {
    cancelScheduledRefresh()
    testCancelled.set(true)
    engine.abortActiveConnections()
    networkMonitor.stop()
    ioPool.shutdownNow()
    historyStore.close()
    super.onDestroy()
  }

  @Suppress("DEPRECATION")
  override fun onBackPressed() {
    if (currentTab != AppTab.TEST) {
      switchTab(AppTab.TEST)
    } else {
      super.onBackPressed()
    }
  }

  @Suppress("DEPRECATION")
  private fun configureEdgeToEdge() {
    if (window.peekDecorView() == null) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      window.setDecorFitsSystemWindows(false)
      val ctrl = window.insetsController ?: return
      if (isDarkTheme) {
        ctrl.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        ctrl.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
      } else {
        ctrl.setSystemBarsAppearance(
          WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
          WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
        )
        ctrl.setSystemBarsAppearance(
          WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
          WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
      }
    } else {
      var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
      if (!isDarkTheme && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
      }
      window.decorView.systemUiVisibility = flags
    }
    window.statusBarColor = Color.TRANSPARENT
    window.navigationBarColor = Color.TRANSPARENT
  }

  private fun buildShell() {
    palette = buildAospPalette(this, isDarkTheme)

    rootLayout =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(palette.background)
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          )
      }

    val topBar = buildTopBar()
    contentHost = FrameLayout(this)
    val bottomBar = buildBottomNav()

    rootLayout.addView(
      topBar,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )
    rootLayout.addView(
      contentHost,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
    )
    rootLayout.addView(
      bottomBar,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )

    rootLayout.setOnApplyWindowInsetsListener { _, insets ->
      val (top, bottom, left, right) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          val bars =
            insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
          arrayOf(bars.top, bars.bottom, bars.left, bars.right)
        } else {
          @Suppress("DEPRECATION")
          arrayOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, 0, 0)
        }
      topBar.setPadding(dp(16f) + left, top + dp(8f), dp(12f) + right, dp(8f))
      bottomBar.setPadding(dp(12f) + left, dp(6f), dp(12f) + right, bottom + dp(6f))
      insets
    }

    setContentView(rootLayout)
    rootLayout.post { configureEdgeToEdge() }
    rootLayout.requestApplyInsets()
    renderActiveTab()
  }

  private fun buildTopBar(): LinearLayout {
    return LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(16f), dp(12f), dp(12f), dp(8f))

      val iconBadge =
        FrameLayout(this@MainActivity).apply {
          background = roundedCard(this@MainActivity, palette.primaryContainer, 10f)
          val iv =
            ImageView(this@MainActivity).apply {
              setImageResource(R.drawable.ic_terminal)
              setColorFilter(palette.primary)
            }
          addView(iv, FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        }
      addView(iconBadge, LinearLayout.LayoutParams(dp(32f), dp(32f)))

      val titleRow =
        LinearLayout(this@MainActivity).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          setPadding(dp(10f), 0, 0, 0)
          addView(
            TextView(this@MainActivity).apply {
              text = getString(R.string.app_name)
              setTextColor(palette.onBackground)
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
              typeface = AOSP_SANS_MEDIUM
            }
          )
          addView(
            TextView(this@MainActivity).apply {
              text = "v2.0"
              setTextColor(palette.onPrimaryContainer)
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
              typeface = AOSP_MONO
              background = roundedCard(this@MainActivity, palette.primaryContainer, 8f)
              setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            },
            LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8f) },
          )
        }
      addView(titleRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

      topNetBadge =
        TextView(this@MainActivity).apply {
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
          typeface = AOSP_SANS_MEDIUM
          setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
          gravity = Gravity.CENTER
        }
      addView(
        topNetBadge,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
      )

      val themeBtn =
        FrameLayout(this@MainActivity).apply {
          applyMinTouchTarget(48f)
          background = rippleRounded(this@MainActivity, Color.TRANSPARENT, palette.ripple, 24f)
          contentDescription = getString(R.string.action_toggle_theme)
          val iv =
            ImageView(this@MainActivity).apply {
              setImageResource(R.drawable.ic_theme)
              setColorFilter(palette.onSurfaceVariant)
            }
          addView(iv, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
          setOnClickListener {
            isDarkTheme = !isDarkTheme
            buildShell()
          }
        }
      addView(themeBtn, LinearLayout.LayoutParams(dp(48f), dp(48f)))

      updateTopBadgeAndBanner()
    }
  }

  private fun buildBottomNav(): LinearLayout {
    navViews = mutableMapOf()
    navLabels = mutableMapOf()

    return LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      setBackgroundColor(palette.surface)
      elevation = dpF(2f)

      val items =
        listOf(
          Triple(AppTab.TEST, R.drawable.ic_speed, R.string.nav_test),
          Triple(AppTab.HISTORY, R.drawable.ic_history, R.string.nav_history),
        )

      for ((tab, iconRes, labelRes) in items) {
        val pill =
          FrameLayout(this@MainActivity).apply {
            val iv = ImageView(this@MainActivity).apply { setImageResource(iconRes) }
            addView(iv, FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.CENTER))
            tag = iv
          }
        val label =
          TextView(this@MainActivity).apply {
            text = getString(labelRes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = AOSP_SANS_MEDIUM
            gravity = Gravity.CENTER
            setPadding(0, dp(3f), 0, 0)
          }
        val itemBox =
          LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            applyMinTouchTarget(48f)
            setPadding(dp(4f), dp(6f), dp(4f), dp(4f))
            background = rippleRounded(this@MainActivity, Color.TRANSPARENT, palette.ripple, 16f)
            addView(pill, LinearLayout.LayoutParams(dp(64f), dp(30f)))
            addView(
              label,
              LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              ),
            )
            setOnClickListener { switchTab(tab) }
          }
        navViews[tab] = Triple(itemBox, pill, pill.tag as ImageView)
        navLabels[tab] = label
        addView(itemBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
      }

      updateNavSelection()
    }
  }

  private fun updateNavSelection() {
    for ((tab, triple) in navViews) {
      val active = tab == currentTab
      val (_, pill, icon) = triple
      pill.background = if (active) roundedCard(this, palette.primaryContainer, 16f) else null
      icon.setColorFilter(if (active) palette.onPrimaryContainer else palette.onSurfaceVariant)
      navLabels[tab]?.setTextColor(if (active) palette.onSurface else palette.onSurfaceVariant)
    }
  }

  private fun switchTab(tab: AppTab) {
    if (currentTab == tab) return
    currentTab = tab
    updateNavSelection()
    renderActiveTab()
  }

  private fun renderActiveTab() {
    contentHost.removeAllViews()
    gaugeView = null
    edgeTitleTv = null
    edgeSubTv = null
    edgeBadgeTv = null
    historyContentBox = null

    val view =
      when (currentTab) {
        AppTab.TEST -> buildTestScreen()
        AppTab.HISTORY -> buildHistoryScreen()
      }
    contentHost.addView(
      view,
      FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
      ),
    )
  }

  // -------------------- TEST SCREEN --------------------

  private fun buildTestScreen(): View {
    val scroll = ScrollView(this)
    val col =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(16f), dp(6f), dp(16f), dp(16f))
      }

    // Offline banner
    offlineBanner =
      TextView(this).apply {
        text = getString(R.string.label_offline_warning)
        setTextColor(palette.error)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = AOSP_SANS_MEDIUM
        background = roundedCard(this@MainActivity, palette.errorContainer, 14f)
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        visibility = if (networkInfo.isConnected) View.GONE else View.VISIBLE
      }
    col.addView(offlineBanner, matchWrap(bottomMargin = 10f))

    // Compact Auto-Matched ISP Server Card (tap to re-detect)
    val infoCard =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(12f), dp(12f), dp(12f))
        background =
          rippleRounded(this@MainActivity, palette.surface, palette.ripple, 20f, palette.outline, 1f)
        contentDescription = "Server otomatis sesuai ISP dan jaringan. Ketuk untuk deteksi ulang."
        setOnClickListener {
          if (!isTestRunning() && networkInfo.isConnected) {
            refreshNetworkAndServerAsync()
          }
        }

        val iconBox =
          FrameLayout(this@MainActivity).apply {
            background = roundedCard(this@MainActivity, palette.primaryContainer, 12f)
            val iv =
              ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_speed)
                setColorFilter(palette.primary)
              }
            addView(iv, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
          }
        addView(iconBox, LinearLayout.LayoutParams(dp(40f), dp(40f)))

        val textCol =
          LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), 0, dp(8f), 0)
            edgeTitleTv =
              TextView(this@MainActivity).apply {
                setTextColor(palette.onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = AOSP_SANS_MEDIUM
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
              }
            edgeSubTv =
              TextView(this@MainActivity).apply {
                setTextColor(palette.onSurfaceVariant)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = AOSP_MONO
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2f), 0, 0)
              }
            addView(edgeTitleTv)
            addView(edgeSubTv)
          }
        addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        edgeBadgeTv =
          TextView(this@MainActivity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = AOSP_SANS_MEDIUM
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            maxLines = 1
          }
        addView(
          edgeBadgeTv,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ),
        )
      }
    col.addView(infoCard, matchWrap(bottomMargin = 6f))

    // Center AOSP Canvas Gauge
    gaugeView = SpeedGaugeView(this).apply { setPalette(palette) }
    col.addView(
      gaugeView,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        bottomMargin = dp(8f)
      },
    )

    // Mode toggle + Start/Stop Pill row
    val actionRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }

    val modeBtn =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
        background = rippleRounded(this@MainActivity, palette.surfaceVariant, palette.ripple, 26f)
        modeFlagTv =
          TextView(this@MainActivity).apply {
            setTextColor(palette.onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = AOSP_MONO
          }
        modeSubTv =
          TextView(this@MainActivity).apply {
            setTextColor(palette.onSurfaceVariant)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = AOSP_SANS
          }
        addView(modeFlagTv)
        addView(modeSubTv)
        setOnClickListener {
          if (!isTestRunning()) {
            connectionMode =
              if (connectionMode == ConnectionMode.MULTI) ConnectionMode.SINGLE
              else ConnectionMode.MULTI
            refreshTestViews()
          }
        }
      }
    actionRow.addView(
      modeBtn,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52f)).apply {
        marginEnd = dp(10f)
      },
    )

    startBtnBox =
      LinearLayout(this).apply {
        gravity = Gravity.CENTER
        startBtnTv =
          TextView(this@MainActivity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = AOSP_SANS_MEDIUM
          }
        addView(startBtnTv)
        setOnClickListener { startOrStopTest() }
      }
    actionRow.addView(startBtnBox, LinearLayout.LayoutParams(0, dp(52f), 1f))
    col.addView(actionRow, matchWrap(bottomMargin = 12f))

    // Download & Upload cards with sparklines
    val dlUlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    val dlRefs = buildThroughputCard("↓ UNDUH", palette.primary)
    dlValueTv = dlRefs.valueTv
    dlBytesTv = dlRefs.bytesTv
    dlSpark = dlRefs.spark
    dlUlRow.addView(
      dlRefs.card,
      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(6f)
      },
    )

    val ulRefs = buildThroughputCard("↑ UNGGAH", palette.secondary)
    ulValueTv = ulRefs.valueTv
    ulBytesTv = ulRefs.bytesTv
    ulSpark = ulRefs.spark
    dlUlRow.addView(
      ulRefs.card,
      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(6f)
      },
    )
    col.addView(dlUlRow, matchWrap(bottomMargin = 10f))

    // 4-Metric latency strip
    val metricsRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = roundedCard(this@MainActivity, palette.surface, 18f, palette.outline, 1f)
        setPadding(dp(4f), dp(10f), dp(4f), dp(10f))
      }
    metricPingTv = addMetricCell(metricsRow, "Ping", "ms")
    metricJitterTv = addMetricCell(metricsRow, "Jitter", "ms")
    metricLossTv = addMetricCell(metricsRow, "Loss", "%")
    metricLoadedTv = addMetricCell(metricsRow, "Beban", "ms")
    col.addView(metricsRow, matchWrap(bottomMargin = 12f))

    // Live CLI strip
    val cliCard =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        background =
          rippleRounded(this@MainActivity, palette.surface, palette.ripple, 18f, palette.outline, 1f)
        setOnClickListener {
          showCliDialog(getString(R.string.label_cli_console), lastResult, cliLogs, null)
        }

        val head =
          LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
              TextView(this@MainActivity).apply {
                text = ">_ ${getString(R.string.label_cli_console)}"
                setTextColor(palette.onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = AOSP_MONO
              },
              LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
              TextView(this@MainActivity).apply {
                text = getString(R.string.action_view_cli)
                setTextColor(palette.primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = AOSP_SANS_MEDIUM
              }
            )
          }
        addView(head, matchWrap(bottomMargin = 6f))

        cliStripBodyTv =
          TextView(this@MainActivity).apply {
            setTextColor(palette.onSurfaceVariant)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = AOSP_MONO
            setLineSpacing(dpF(2f), 1f)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
          }
        addView(cliStripBodyTv)
      }
    col.addView(cliCard, matchWrap(bottomMargin = 8f))

    col.addView(
      TextView(this).apply {
        text = "NetCLI Speed v2.0 · Auto ISP Server"
        setTextColor(palette.onSurfaceVariant)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        gravity = Gravity.CENTER
      },
      matchWrap(),
    )

    scroll.addView(col)
    refreshTestViews()
    return scroll
  }

  private data class ThroughputCardRefs(
    val card: LinearLayout,
    val valueTv: TextView,
    val bytesTv: TextView,
    val spark: SparklineView,
  )

  private fun buildThroughputCard(title: String, accent: Int): ThroughputCardRefs {
    lateinit var valTv: TextView
    lateinit var bytesTv: TextView
    lateinit var spark: SparklineView

    val card =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedCard(this@MainActivity, palette.surface, 18f, palette.outline, 1f)
        setPadding(dp(12f), dp(12f), dp(12f), dp(10f))

        val header =
          LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
              TextView(this@MainActivity).apply {
                text = title
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = AOSP_MONO
              },
              LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            bytesTv =
              TextView(this@MainActivity).apply {
                setTextColor(palette.onSurfaceVariant)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = AOSP_MONO
              }
            addView(bytesTv)
          }
        addView(header, matchWrap(bottomMargin = 4f))

        val valueRow =
          LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            valTv =
              TextView(this@MainActivity).apply {
                text = "--"
                setTextColor(palette.onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                typeface = AOSP_SANS_MEDIUM
                fontFeatureSettings = "tnum"
              }
            addView(valTv)
            addView(
              TextView(this@MainActivity).apply {
                text = " Mbps"
                setTextColor(palette.onSurfaceVariant)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(0, 0, 0, dp(2f))
              }
            )
          }
        addView(valueRow, matchWrap(bottomMargin = 6f))

        spark = SparklineView(this@MainActivity)
        addView(spark, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26f)))
      }
    return ThroughputCardRefs(card, valTv, bytesTv, spark)
  }

  private fun addMetricCell(parent: LinearLayout, label: String, unit: String): TextView {
    lateinit var valTv: TextView
    val cell =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(
          TextView(this@MainActivity).apply {
            text = label
            setTextColor(palette.onSurfaceVariant)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = AOSP_SANS
          }
        )
        valTv =
          TextView(this@MainActivity).apply {
            text = "--"
            setTextColor(palette.onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = AOSP_SANS_MEDIUM
            fontFeatureSettings = "tnum"
            setPadding(0, dp(2f), 0, 0)
          }
        addView(valTv)
        addView(
          TextView(this@MainActivity).apply {
            text = unit
            setTextColor(palette.onSurfaceVariant)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = AOSP_MONO
          }
        )
      }
    parent.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    return valTv
  }

  private fun refreshTestViews() {
    val g = gaugeView ?: return
    val running = isTestRunning()

    edgeTitleTv?.text =
      when {
        !networkInfo.isConnected -> "Tidak ada koneksi"
        isMatchingServer -> "Mencari server ISP…"
        else -> {
          val distPart = matchedServer.distanceKm?.let { " · $it km" } ?: ""
          val pingPart = matchedServer.pingMs?.let { " · ${CliFormatter.formatMs(it)} ms" } ?: ""
          "${matchedServer.displayLabel}$distPart$pingPart"
        }
      }
    edgeSubTv?.text = "${clientMeta.isp} · ${clientMeta.ip} · ${networkInfo.transportLabel}"

    edgeBadgeTv?.let { badge ->
      val (label, bg, fg) =
        when {
          !networkInfo.isConnected -> Triple("Offline", palette.errorContainer, palette.error)
          isMatchingServer -> Triple("Mencari…", palette.surfaceVariant, palette.onSurfaceVariant)
          matchedServer.isIspMatch ->
            Triple(matchedServer.matchBadge, palette.secondaryContainer, palette.secondary)
          matchedServer.isOoklaNode ->
            Triple(matchedServer.matchBadge, palette.primaryContainer, palette.primary)
          else ->
            Triple(matchedServer.matchBadge, palette.surfaceVariant, palette.onSurfaceVariant)
        }
      badge.text = label
      badge.background = roundedCard(this, bg, 10f)
      badge.setTextColor(fg)
    }

    modeFlagTv?.text = "$ ${connectionMode.cliFlag}"
    modeSubTv?.text = "${connectionMode.streams} stream"

    startBtnBox?.background =
      rippleRounded(
        this,
        if (running) palette.error else palette.primary,
        palette.ripple,
        26f,
      )
    startBtnTv?.setTextColor(if (running) Color.WHITE else palette.onPrimary)
    startBtnTv?.text =
      when {
        running -> getString(R.string.action_stop)
        phase == TestPhase.DONE -> getString(R.string.action_retry)
        else -> getString(R.string.action_start)
      }

    val gaugeSpeed = if (phase == TestPhase.DONE) downloadMbps else currentSpeedMbps
    g.updateState(phase, gaugeSpeed, phaseProgress, pingMs)

    dlValueTv?.text = if (downloadMbps > 0.0) CliFormatter.formatSpeed(downloadMbps) else "--"
    dlBytesTv?.text = if (downloadedBytes > 0L) CliFormatter.formatBytesMB(downloadedBytes) else ""
    dlSpark?.update(downloadSamples, palette.primary, palette.outline)

    ulValueTv?.text = if (uploadMbps > 0.0) CliFormatter.formatSpeed(uploadMbps) else "--"
    ulBytesTv?.text = if (uploadedBytes > 0L) CliFormatter.formatBytesMB(uploadedBytes) else ""
    ulSpark?.update(uploadSamples, palette.secondary, palette.outline)

    metricPingTv?.text = if (pingMs > 0.0) CliFormatter.formatMs(pingMs) else "--"
    metricJitterTv?.text = if (jitterMs > 0.0) CliFormatter.formatMs(jitterMs) else "--"
    metricLossTv?.text =
      if (phase == TestPhase.IDLE || phase == TestPhase.DISCOVERING) "--"
      else String.format(Locale.US, "%.1f", packetLossPct)
    val loaded = if (loadedDlPingMs > 0.0) loadedDlPingMs else loadedUlPingMs
    metricLoadedTv?.text = if (loaded > 0.0) CliFormatter.formatMs(loaded) else "--"

    cliStripBodyTv?.text =
      if (cliLogs.isNotEmpty()) cliLogs.takeLast(4).joinToString("\n")
      else "$ speedtest ${connectionMode.cliFlag}\n> Menunggu perintah pengujian..."
  }

  private fun updateTopBadgeAndBanner() {
    topNetBadge.text = networkInfo.transportLabel
    topNetBadge.background =
      roundedCard(
        this,
        if (networkInfo.isConnected) palette.secondaryContainer else palette.errorContainer,
        14f,
      )
    topNetBadge.setTextColor(if (networkInfo.isConnected) palette.secondary else palette.error)
    offlineBanner?.visibility = if (networkInfo.isConnected) View.GONE else View.VISIBLE
  }

  // -------------------- HISTORY SCREEN --------------------

  private fun buildHistoryScreen(): View {
    val col =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(4f), dp(16f), 0)
      }

    val header =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val tCol =
          LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(
              TextView(this@MainActivity).apply {
                text = getString(R.string.history_title)
                setTextColor(palette.onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = AOSP_SANS_MEDIUM
              }
            )
            addView(
              TextView(this@MainActivity).apply {
                text = getString(R.string.history_subtitle)
                setTextColor(palette.onSurfaceVariant)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
              }
            )
          }
        addView(tCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val clearBtn =
          FrameLayout(this@MainActivity).apply {
            applyMinTouchTarget(48f)
            background = rippleRounded(this@MainActivity, Color.TRANSPARENT, palette.ripple, 24f)
            val iv =
              ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_delete)
                setColorFilter(palette.error)
              }
            addView(iv, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
            setOnClickListener {
              if (history.isEmpty()) return@setOnClickListener
              AlertDialog.Builder(this@MainActivity)
                .setTitle(R.string.history_clear_title)
                .setMessage(R.string.history_clear_desc)
                .setPositiveButton(R.string.action_clear) { _, _ -> clearHistoryAsync() }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
            }
          }
        addView(clearBtn, LinearLayout.LayoutParams(dp(48f), dp(48f)))
      }
    col.addView(header, matchWrap(bottomMargin = 10f))

    val scroll = ScrollView(this)
    historyContentBox =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, dp(16f))
      }
    scroll.addView(historyContentBox)
    col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    refreshHistoryList()
    return col
  }

  private fun refreshHistoryList() {
    val box = historyContentBox ?: return
    box.removeAllViews()

    if (history.isEmpty()) {
      box.addView(
        TextView(this).apply {
          text =
            "${getString(R.string.history_empty_title)}\n\n${getString(R.string.history_empty_desc)}"
          setTextColor(palette.onSurfaceVariant)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
          gravity = Gravity.CENTER
          setPadding(dp(20f), dp(64f), dp(20f), dp(20f))
        }
      )
      return
    }

    val avgDown = history.map { it.downloadMbps }.average()
    val maxDown = history.maxOf { it.downloadMbps }
    val avgPing =
      history.map { it.pingMs }.filter { it > 0.0 }.average().takeIf { !it.isNaN() } ?: 0.0

    val summaryRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = roundedCard(this@MainActivity, palette.surface, 18f, palette.outline, 1f)
        setPadding(dp(4f), dp(12f), dp(4f), dp(12f))
      }
    addMetricCell(summaryRow, "Total", "tes").text = history.size.toString()
    addMetricCell(summaryRow, "Rata ↓", "Mbps").text = CliFormatter.formatSpeed(avgDown)
    addMetricCell(summaryRow, "Puncak", "Mbps").text = CliFormatter.formatSpeed(maxDown)
    addMetricCell(summaryRow, "Ping", "ms").text =
      if (avgPing > 0.0) CliFormatter.formatMs(avgPing) else "--"
    box.addView(summaryRow, matchWrap(bottomMargin = 12f))

    for (item in history) {
      val card =
        LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(dp(14f), dp(12f), dp(8f), dp(12f))
          background =
            rippleRounded(
              this@MainActivity,
              palette.surface,
              palette.ripple,
              16f,
              palette.outline,
              1f,
            )
          setOnClickListener {
            showCliDialog(
              getString(R.string.history_detail_title),
              item,
              emptyList(),
              onDelete = { deleteHistoryAsync(item.id) },
            )
          }

          val top =
            LinearLayout(this@MainActivity).apply {
              orientation = LinearLayout.HORIZONTAL
              gravity = Gravity.CENTER_VERTICAL
              addView(
                TextView(this@MainActivity).apply {
                  text =
                    "${CliFormatter.formatTimestampShort(item.timestampMs)} · ${item.transport}"
                  setTextColor(palette.onSurfaceVariant)
                  setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                  typeface = AOSP_MONO
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
              )
              val delBtn =
                FrameLayout(this@MainActivity).apply {
                  applyMinTouchTarget(40f)
                  val iv =
                    ImageView(this@MainActivity).apply {
                      setImageResource(R.drawable.ic_delete)
                      setColorFilter(palette.onSurfaceVariant)
                    }
                  addView(iv, FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
                  setOnClickListener { deleteHistoryAsync(item.id) }
                }
              addView(delBtn, LinearLayout.LayoutParams(dp(36f), dp(36f)))
            }
          addView(top)

          val mid =
            LinearLayout(this@MainActivity).apply {
              orientation = LinearLayout.HORIZONTAL
              gravity = Gravity.CENTER_VERTICAL
              setPadding(0, dp(2f), dp(8f), 0)
              addView(
                TextView(this@MainActivity).apply {
                  text = "↓ ${CliFormatter.formatSpeed(item.downloadMbps)}"
                  setTextColor(palette.primary)
                  setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                  typeface = AOSP_MONO
                }
              )
              addView(
                TextView(this@MainActivity).apply {
                  text = "   ↑ ${CliFormatter.formatSpeed(item.uploadMbps)}"
                  setTextColor(palette.secondary)
                  setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                  typeface = AOSP_MONO
                }
              )
              addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
              addView(
                TextView(this@MainActivity).apply {
                  text = "${CliFormatter.formatMs(item.pingMs)} ms"
                  setTextColor(palette.tertiary)
                  setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                  typeface = AOSP_MONO
                }
              )
            }
          addView(mid)

          addView(
            TextView(this@MainActivity).apply {
              text = "${item.isp} · ${item.serverSponsor} · ${item.connectionMode}"
              setTextColor(palette.onSurfaceVariant)
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
              maxLines = 1
              ellipsize = TextUtils.TruncateAt.END
              setPadding(0, dp(4f), dp(8f), 0)
            }
          )
        }
      box.addView(card, matchWrap(bottomMargin = 8f))
    }
  }

  // -------------------- CLI OUTPUT DIALOG --------------------

  private fun showCliDialog(
    title: String,
    result: SpeedResult?,
    logs: List<String>,
    onDelete: (() -> Unit)?,
  ) {
    val container =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18f), dp(8f), dp(18f), dp(8f))
      }

    val codeTv =
      TextView(this).apply {
        typeface = AOSP_MONO
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(palette.onSurface)
        setLineSpacing(dpF(2f), 1f)
        setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
        text =
          if (result != null) CliFormatter.formatByOption(result, cliFormat)
          else if (logs.isNotEmpty()) logs.joinToString("\n")
          else "$ speedtest ${connectionMode.cliFlag}\n> Siap."
      }

    if (result != null) {
      val fmtRow =
        LinearLayout(this).apply {
          orientation = LinearLayout.HORIZONTAL
          setPadding(0, 0, 0, dp(10f))
        }
      fun updateFormatChips() {
        fmtRow.removeAllViews()
        CliOutputFormat.entries.forEach { fmt ->
          val active = cliFormat == fmt
          val chip =
            TextView(this).apply {
              text = fmt.name
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
              typeface = AOSP_MONO
              setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
              background =
                rippleRounded(
                  this@MainActivity,
                  if (active) palette.primaryContainer else palette.surfaceVariant,
                  palette.ripple,
                  10f,
                )
              setTextColor(if (active) palette.onPrimaryContainer else palette.onSurfaceVariant)
              setOnClickListener {
                cliFormat = fmt
                codeTv.text = CliFormatter.formatByOption(result, cliFormat)
                updateFormatChips()
              }
            }
          fmtRow.addView(
            chip,
            LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(8f) },
          )
        }
      }
      updateFormatChips()
      container.addView(fmtRow)
    }

    val hScroll = HorizontalScrollView(this).apply { addView(codeTv) }
    val vScroll =
      ScrollView(this).apply {
        background = roundedCard(this@MainActivity, palette.surfaceVariant, 12f)
        addView(hScroll)
      }
    container.addView(
      vScroll,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240f)),
    )

    val builder =
      AlertDialog.Builder(this)
        .setTitle(title)
        .setView(container)
        .setPositiveButton(R.string.action_copy) { _, _ ->
          val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
          cm.setPrimaryClip(ClipData.newPlainText("NetCLI Speed", codeTv.text.toString()))
          Toast.makeText(this, R.string.action_copied, Toast.LENGTH_SHORT).show()
        }
        .setNegativeButton(R.string.action_close, null)
    if (onDelete != null) {
      builder.setNeutralButton(R.string.action_clear) { _, _ -> onDelete() }
    }
    builder.show()
  }

  // -------------------- ASYNC ENGINE ACTIONS --------------------

  private fun isTestRunning(): Boolean =
    phase == TestPhase.DISCOVERING ||
      phase == TestPhase.PING ||
      phase == TestPhase.DOWNLOAD ||
      phase == TestPhase.UPLOAD

  private fun startOrStopTest() {
    if (isTestRunning()) {
      testCancelled.set(true)
      engine.abortActiveConnections()
      phase = TestPhase.CANCELLED
      currentSpeedMbps = 0.0
      cliLogs = (cliLogs + "!! Pengujian dibatalkan.").takeLast(40)
      refreshTestViews()
      return
    }

    if (!networkInfo.isConnected) {
      phase = TestPhase.ERROR
      cliLogs = listOf("!! Error: Tidak ada koneksi jaringan aktif.")
      refreshTestViews()
      return
    }

    testCancelled.set(false)
    val snapMode = connectionMode
    val snapNet = networkInfo

    phase = TestPhase.DISCOVERING
    phaseProgress = 0.08f
    currentSpeedMbps = 0.0
    downloadMbps = 0.0
    uploadMbps = 0.0
    pingMs = 0.0
    jitterMs = 0.0
    packetLossPct = 0.0
    loadedDlPingMs = 0.0
    loadedUlPingMs = 0.0
    downloadedBytes = 0L
    uploadedBytes = 0L
    downloadSamples = emptyList()
    uploadSamples = emptyList()
    lastResult = null
    cliLogs =
      listOf(
        "$ speedtest ${snapMode.cliFlag} --format=${cliFormat.flagValue}",
        "> Mendeteksi IP publik & ISP...",
      )
    refreshTestViews()

    ioPool.execute {
      try {
        val meta = engine.fetchClientMeta()
        if (testCancelled.get()) return@execute
        postUi {
          clientMeta = meta
          isMatchingServer = true
          appendLog("  ISP: ${meta.isp} (${meta.ip}) [${snapNet.transportLabel}]")
          appendLog("> Mencocokkan server sesuai ISP & jaringan...")
          refreshTestViews()
        }

        val matched = engine.resolveBestServerForIsp(meta)
        if (testCancelled.get()) return@execute
        postUi {
          matchedServer = matched
          isMatchingServer = false
          val distInfo = matched.distanceKm?.let { " · $it km" } ?: ""
          appendLog("  Server: ${matched.displayLabel}$distInfo [${matched.matchBadge}]")
          appendLog("> Menguji latency, jitter & packet loss...")
          phase = TestPhase.PING
          phaseProgress = 0f
          refreshTestViews()
        }

        val pingStats =
          engine.measurePingStats(matched, testCancelled) { prog, latest ->
            postUi {
              if (!testCancelled.get()) {
                phaseProgress = prog
                if (latest != null) pingMs = latest
                refreshTestViews()
              }
            }
          }
        if (testCancelled.get()) return@execute

        postUi {
          pingMs = pingStats.avgMs
          jitterMs = pingStats.jitterMs
          packetLossPct = pingStats.packetLossPct
          if (pingStats.usedFallbackEdge) {
            appendLog("  Info: Ping langsung dialihkan ke Edge CDN.")
          }
          appendLog(
            "  Ping: ${CliFormatter.formatMs(pingStats.avgMs)} ms | Jitter: ${CliFormatter.formatMs(pingStats.jitterMs)} ms | Loss: ${String.format(Locale.US, "%.1f", pingStats.packetLossPct)}%"
          )
          appendLog("> Menguji kecepatan unduh (${snapMode.streams} stream)...")
          phase = TestPhase.DOWNLOAD
          phaseProgress = 0f
          currentSpeedMbps = 0.0
          refreshTestViews()
        }

        val dl =
          engine.measureDownload(snapMode, testCancelled) { prog, mbps, bytes, samples ->
            postUi {
              if (!testCancelled.get()) {
                phaseProgress = prog
                currentSpeedMbps = mbps
                downloadMbps = mbps
                downloadedBytes = bytes
                downloadSamples = samples
                refreshTestViews()
              }
            }
          }
        if (testCancelled.get()) return@execute

        postUi {
          downloadMbps = dl.mbps
          downloadedBytes = dl.totalBytes
          downloadSamples = dl.samples
          loadedDlPingMs = dl.loadedPingMs
          appendLog(
            "  Download: ${CliFormatter.formatSpeed(dl.mbps)} Mbps (${CliFormatter.formatBytesMB(dl.totalBytes)})"
          )
          appendLog("> Menguji kecepatan unggah (${snapMode.streams.coerceAtMost(3)} stream)...")
          phase = TestPhase.UPLOAD
          phaseProgress = 0f
          currentSpeedMbps = 0.0
          refreshTestViews()
        }

        val ul =
          engine.measureUpload(snapMode, testCancelled) { prog, mbps, bytes, samples ->
            postUi {
              if (!testCancelled.get()) {
                phaseProgress = prog
                currentSpeedMbps = mbps
                uploadMbps = mbps
                uploadedBytes = bytes
                uploadSamples = samples
                refreshTestViews()
              }
            }
          }
        if (testCancelled.get()) return@execute

        val entity =
          SpeedResult(
            timestampMs = System.currentTimeMillis(),
            downloadMbps = dl.mbps,
            uploadMbps = ul.mbps,
            pingMs = pingStats.avgMs,
            pingLowMs = pingStats.lowMs,
            pingHighMs = pingStats.highMs,
            jitterMs = pingStats.jitterMs,
            packetLossPct = pingStats.packetLossPct,
            loadedDownloadPingMs = dl.loadedPingMs,
            loadedUploadPingMs = ul.loadedPingMs,
            downloadedBytes = dl.totalBytes,
            uploadedBytes = ul.totalBytes,
            serverId = matched.id,
            serverName = matched.name,
            serverSponsor = matched.sponsor,
            serverCountry = matched.country,
            isp = meta.isp,
            externalIp = meta.ip,
            transport = snapNet.transportLabel,
            connectionMode = snapMode.cliFlag,
          )
        val savedId = historyStore.insert(entity)
        val saved = entity.copy(id = savedId)
        val allHistory = historyStore.getAll()

        postUi {
          uploadMbps = ul.mbps
          uploadedBytes = ul.totalBytes
          uploadSamples = ul.samples
          loadedUlPingMs = ul.loadedPingMs
          currentSpeedMbps = dl.mbps
          phaseProgress = 1f
          phase = TestPhase.DONE
          lastResult = saved
          history = allHistory
          appendLog(
            "  Upload: ${CliFormatter.formatSpeed(ul.mbps)} Mbps (${CliFormatter.formatBytesMB(ul.totalBytes)})"
          )
          appendLog("✓ Selesai (#$savedId tersimpan lokal).")
          refreshTestViews()
          refreshHistoryList()
        }
      } catch (e: Exception) {
        if (testCancelled.get()) return@execute
        postUi {
          isMatchingServer = false
          phase = TestPhase.ERROR
          currentSpeedMbps = 0.0
          appendLog("!! Error: ${e.localizedMessage ?: "Koneksi terputus"}")
          refreshTestViews()
        }
      }
    }
  }

  private fun cancelScheduledRefresh() {
    refreshRunnable?.let { mainHandler.removeCallbacks(it) }
    refreshRunnable = null
  }

  private fun scheduleNetworkRefresh(delayMs: Long) {
    cancelScheduledRefresh()
    val r = Runnable {
      if (!isTestRunning() && networkInfo.isConnected) {
        refreshNetworkAndServerAsync()
      }
    }
    refreshRunnable = r
    mainHandler.postDelayed(r, delayMs)
  }

  private fun refreshNetworkAndServerAsync() {
    val seq = refreshSeq.incrementAndGet()
    isMatchingServer = true
    refreshTestViews()
    ioPool.execute {
      val meta = engine.fetchClientMeta()
      if (refreshSeq.get() != seq) return@execute
      postUi {
        if (refreshSeq.get() != seq) return@postUi
        clientMeta = meta
        refreshTestViews()
      }
      val matched = engine.resolveBestServerForIsp(meta)
      if (refreshSeq.get() != seq) return@execute
      postUi {
        if (refreshSeq.get() != seq) return@postUi
        matchedServer = matched
        isMatchingServer = false
        refreshTestViews()
      }
    }
  }

  private fun loadHistoryAsync() {
    ioPool.execute {
      val rows = historyStore.getAll()
      postUi {
        history = rows
        refreshHistoryList()
      }
    }
  }

  private fun deleteHistoryAsync(id: Long) {
    ioPool.execute {
      historyStore.deleteById(id)
      val rows = historyStore.getAll()
      postUi {
        history = rows
        refreshHistoryList()
      }
    }
  }

  private fun clearHistoryAsync() {
    ioPool.execute {
      historyStore.clearAll()
      postUi {
        history = emptyList()
        refreshHistoryList()
      }
    }
  }

  private fun appendLog(line: String) {
    cliLogs = (cliLogs + line).takeLast(40)
  }

  private fun postUi(block: () -> Unit) {
    mainHandler.post(block)
  }

  private fun matchWrap(bottomMargin: Float = 0f): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { this.bottomMargin = dp(bottomMargin) }
}
