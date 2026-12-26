package ai.osmium.terminal

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), TerminalViewClient, TerminalSessionClient {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var terminalView: TerminalView
    private lateinit var tvSessionTitle: TextView
    private lateinit var tvFontSize: TextView
    private lateinit var sessionListContainer: LinearLayout
    private lateinit var extraKeysRow: LinearLayout
    private lateinit var linuxManager: LinuxManager

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sessions = mutableListOf<Pair<String, TerminalSession>>()
    private var activeIndex = -1
    private var fontSizeSp = 14
    private var ctrlArmed = false
    private var altArmed = false
    private var ctrlKeyView: TextView? = null
    private var altKeyView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        linuxManager = LinuxManager(this)
        drawerLayout = findViewById(R.id.drawerLayout)
        terminalView = findViewById(R.id.terminalView)
        tvSessionTitle = findViewById(R.id.tvSessionTitle)
        tvFontSize = findViewById(R.id.tvFontSize)
        sessionListContainer = findViewById(R.id.sessionListContainer)
        extraKeysRow = findViewById(R.id.extraKeysRow)

        // Metallic Cyan shader on drawer brand (OsmiCLI signature)
        val brandTv = findViewById<TextView>(R.id.tvDrawerBrand)
        brandTv.post {
            val w = brandTv.paint.measureText(brandTv.text.toString()).coerceAtLeast(120f)
            brandTv.paint.shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(Color.parseColor("#2DD4BF"), Color.parseColor("#38BDF8"), Color.parseColor("#E6EDF3")),
                null,
                Shader.TileMode.CLAMP
            )
            brandTv.invalidate()
        }

        terminalView.setTerminalViewClient(this)
        terminalView.setTextSize(dpToPx(fontSizeSp))
        terminalView.setTypeface(Typeface.MONOSPACE)
        terminalView.keepScreenOn = true

        findViewById<TextView>(R.id.btnDrawer).setOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }
        findViewById<TextView>(R.id.btnSnipQuick).setOnClickListener {
            showSnippetsDialog()
        }
        findViewById<TextView>(R.id.btnLinuxQuick).setOnClickListener {
            showDistroManagerDialog()
        }
        findViewById<TextView>(R.id.btnNewAndroid).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startAndroidSession()
        }
        findViewById<TextView>(R.id.btnOpenDistros).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showDistroManagerDialog()
        }
        findViewById<TextView>(R.id.btnSnippets).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showSnippetsDialog()
        }
        findViewById<TextView>(R.id.btnFontDown).setOnClickListener { adjustFont(-1) }
        findViewById<TextView>(R.id.btnFontUp).setOnClickListener { adjustFont(1) }

        buildExtraKeys()
        requestStorageIfNeeded()
        startAndroidSession()
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
        sessions.forEach { (_, s) -> runCatching { s.finishIfRunning() } }
    }

    private fun requestStorageIfNeeded() {
        val perm = Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(perm, Manifest.permission.READ_EXTERNAL_STORAGE), 101)
        }
    }

    private fun adjustFont(delta: Int) {
        fontSizeSp = (fontSizeSp + delta).coerceIn(10, 26)
        terminalView.setTextSize(dpToPx(fontSizeSp))
        tvFontSize.text = "${fontSizeSp}sp"
    }

    private fun startAndroidSession() {
        val spec = linuxManager.buildAndroidShellSpec()
        val label = "Android Shell #${sessions.size + 1}"
        addAndAttachSession(label, spec)
    }

    private fun startDistroSession(distro: LinuxDistro) {
        val spec = linuxManager.buildDistroLaunchSpec(distro)
        addAndAttachSession(distro.name, spec)
    }

    private fun addAndAttachSession(label: String, spec: LaunchSpec) {
        val session = TerminalSession(
            spec.executable,
            spec.cwd,
            spec.args,
            spec.env,
            TerminalEmulator.DEFAULT_TERMINAL_TRANSCRIPT_ROWS,
            this
        )
        sessions.add(label to session)
        switchToSession(sessions.lastIndex)
    }

    private fun applyOsmiumColors(session: TerminalSession) {
        val emu = session.emulator ?: return
        val colors = emu.mColors.mCurrentColors
        colors[TextStyle.COLOR_INDEX_BACKGROUND] = Color.parseColor("#07080B")
        colors[TextStyle.COLOR_INDEX_FOREGROUND] = Color.parseColor("#E6EDF3")
        colors[TextStyle.COLOR_INDEX_CURSOR] = Color.parseColor("#2DD4BF")
    }

    private fun switchToSession(index: Int) {
        if (index !in sessions.indices) return
        activeIndex = index
        val (label, session) = sessions[index]
        terminalView.attachSession(session)
        applyOsmiumColors(session)
        tvSessionTitle.text = label
        refreshSessionList()
    }

    private fun refreshSessionList() {
        sessionListContainer.removeAllViews()
        sessions.forEachIndexed { idx, (label, sess) ->
            val isActive = idx == activeIndex
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (isActive) R.drawable.bg_session_active else R.drawable.bg_key_normal)
                setPadding(dpToPx(12), dpToPx(9), dpToPx(8), dpToPx(9))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(6) }
                setOnClickListener {
                    switchToSession(idx)
                    drawerLayout.closeDrawer(GravityCompat.START)
                }
            }

            val titleTv = TextView(this).apply {
                text = label
                typeface = Typeface.MONOSPACE
                textSize = 12f
                setTextColor(if (isActive) Color.parseColor("#2DD4BF") else Color.parseColor("#C5CBD4"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val closeTv = TextView(this).apply {
                text = "×"
                typeface = Typeface.MONOSPACE
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#6E7787"))
                setPadding(dpToPx(8), 0, dpToPx(4), 0)
                setOnClickListener {
                    runCatching { sess.finishIfRunning() }
                }
            }

            row.addView(titleTv)
            if (sessions.size > 1) row.addView(closeTv)
            sessionListContainer.addView(row)
        }
    }

    private fun showDistroManagerDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(18), dpToPx(14), dpToPx(18), dpToPx(10))
            setBackgroundColor(Color.parseColor("#0D1017"))
        }

        val statusTv = TextView(this).apply {
            text = if (linuxManager.isProotReady()) {
                "PRoot arm64: Ready (Rootless · /sdcard mounted)"
            } else {
                "PRoot arm64 (~300 KB) tự động cài ở lần đầu"
            }
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.parseColor("#8B95A5"))
            setPadding(0, 0, 0, dpToPx(12))
        }
        container.addView(statusTv)

        val dialog = AlertDialog.Builder(this, R.style.ThemeOverlay_OsTerminal_Dialog)
            .setTitle("Ubuntu / Linux Distros")
            .setView(container)
            .setNegativeButton("Đóng", null)
            .create()

        DistroCatalog.DISTROS.forEach { distro ->
            val installed = linuxManager.isDistroInstalled(distro.id)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding(dpToPx(14), dpToPx(12), dpToPx(14), dpToPx(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(10) }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(this).apply {
                text = distro.name
                typeface = Typeface.MONOSPACE
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#F3F5F8"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badge = TextView(this).apply {
                text = if (installed) "INSTALLED" else "~${distro.approxSizeMb} MB"
                typeface = Typeface.MONOSPACE
                textSize = 10f
                setPadding(dpToPx(8), dpToPx(2), dpToPx(8), dpToPx(2))
                setBackgroundResource(if (installed) R.drawable.bg_pill_accent else R.drawable.bg_key_normal)
                setTextColor(Color.parseColor(if (installed) "#2DD4BF" else "#8B95A5"))
            }
            topRow.addView(title)
            topRow.addView(badge)

            val sub = TextView(this).apply {
                text = distro.subtitle
                textSize = 11.5f
                setTextColor(Color.parseColor("#8B95A5"))
                setPadding(0, dpToPx(4), 0, dpToPx(10))
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val primaryBtn = TextView(this).apply {
                text = if (installed) "Launch ${distro.id.uppercase()}" else "Install ${distro.id.uppercase()}"
                typeface = Typeface.MONOSPACE
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dpToPx(14), dpToPx(8), dpToPx(14), dpToPx(8))
                setBackgroundResource(if (installed) R.drawable.bg_btn_primary else R.drawable.bg_pill_accent)
                setTextColor(Color.parseColor(if (installed) "#07080B" else "#2DD4BF"))
                setOnClickListener {
                    dialog.dismiss()
                    if (installed) startDistroSession(distro) else runDistroInstall(distro)
                }
            }
            btnRow.addView(primaryBtn)

            if (installed) {
                val removeBtn = TextView(this).apply {
                    text = "Remove"
                    typeface = Typeface.MONOSPACE
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setPadding(dpToPx(12), dpToPx(8), dpToPx(12), dpToPx(8))
                    setBackgroundResource(R.drawable.bg_key_normal)
                    setTextColor(Color.parseColor("#F87171"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dpToPx(8) }
                    setOnClickListener {
                        dialog.dismiss()
                        uiScope.launch {
                            linuxManager.removeDistro(distro.id)
                            Toast.makeText(this@MainActivity, "Đã xóa ${distro.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                btnRow.addView(removeBtn)
            }

            card.addView(topRow)
            card.addView(sub)
            card.addView(btnRow)
            container.addView(card)
        }

        dialog.show()
    }

    private fun runDistroInstall(distro: LinuxDistro) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(20), dpToPx(16), dpToPx(20), dpToPx(16))
            setBackgroundColor(Color.parseColor("#0D1017"))
        }
        val msg = TextView(this).apply {
            text = "Đang chuẩn bị cài ${distro.name}..."
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Color.parseColor("#E6EDF3"))
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            setPadding(0, dpToPx(12), 0, 0)
        }
        box.addView(msg)
        box.addView(bar)

        val progressDialog = AlertDialog.Builder(this, R.style.ThemeOverlay_OsTerminal_Dialog)
            .setTitle("Installing ${distro.name}")
            .setView(box)
            .setCancelable(false)
            .create()
        progressDialog.show()

        uiScope.launch {
            try {
                linuxManager.installDistro(distro) { status ->
                    runOnUiThread { msg.text = status }
                }
                progressDialog.dismiss()
                Toast.makeText(this@MainActivity, "Đã cài ${distro.name}, đang khởi động...", Toast.LENGTH_SHORT).show()
                startDistroSession(distro)
            } catch (e: Exception) {
                progressDialog.dismiss()
                AlertDialog.Builder(this@MainActivity, R.style.ThemeOverlay_OsTerminal_Dialog)
                    .setTitle("Lỗi cài đặt ${distro.name}")
                    .setMessage(e.message ?: e.toString())
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private fun buildExtraKeys() {
        val keys = listOf(
            "ESC" to "\u001b",
            "TAB" to "\t",
            "CTRL" to null,
            "ALT" to null,
            "-" to "-",
            "/" to "/",
            "|" to "|",
            "~" to "~",
            "←" to "\u001b[D",
            "↓" to "\u001b[B",
            "↑" to "\u001b[A",
            "→" to "\u001b[C",
            "PASTE" to "__PASTE__"
        )
        keys.forEach { (label, seq) ->
            val tv = TextView(this).apply {
                text = label
                typeface = Typeface.MONOSPACE
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#D4DAE3"))
                setBackgroundResource(R.drawable.bg_key_normal)
                setPadding(dpToPx(12), dpToPx(5), dpToPx(12), dpToPx(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dpToPx(31)
                ).apply { marginEnd = dpToPx(6) }
                setOnClickListener {
                    when (label) {
                        "CTRL" -> {
                            ctrlArmed = !ctrlArmed
                            updateModifierStyles()
                        }
                        "ALT" -> {
                            altArmed = !altArmed
                            updateModifierStyles()
                        }
                        "PASTE" -> onPasteTextFromClipboard(currentSession())
                        else -> if (seq != null) currentSession()?.write(seq)
                    }
                }
            }
            if (label == "CTRL") ctrlKeyView = tv
            if (label == "ALT") altKeyView = tv
            extraKeysRow.addView(tv)
        }
    }

    private fun updateModifierStyles() {
        ctrlKeyView?.setTextColor(Color.parseColor(if (ctrlArmed) "#07080B" else "#D4DAE3"))
        ctrlKeyView?.setBackgroundResource(if (ctrlArmed) R.drawable.bg_key_active else R.drawable.bg_key_normal)
        altKeyView?.setTextColor(Color.parseColor(if (altArmed) "#07080B" else "#D4DAE3"))
        altKeyView?.setBackgroundResource(if (altArmed) R.drawable.bg_key_active else R.drawable.bg_key_normal)
    }

    private fun showSnippetsDialog() {
        val snippets = listOf(
            "Ubuntu: Cài Desktop XFCE4 + VNC" to "osmi-gui-install\n",
            "Ubuntu: Bật VNC Desktop (:1 -> 127.0.0.1:5901)" to "osmi-vnc-start\n",
            "Ubuntu: Tắt VNC Desktop (:1)" to "osmi-vnc-stop\n",
            "Ubuntu: Cài Dev Pack (git, curl, python3, nano)" to "apt-get update && apt-get install -y git curl wget python3 python3-pip nano\n",
            "Ubuntu: Cài Node.js LTS" to "apt-get update && apt-get install -y nodejs npm\n",
            "Alpine: Cài Dev Pack (git, curl, python3, bash)" to "apk update && apk add git curl python3 bash nano\n",
            "Mở bộ nhớ điện thoại (/sdcard)" to "cd /sdcard && ls -la\n",
            "Xem thông tin hệ thống (uname + RAM)" to "uname -a && free -h\n"
        )
        val titles = snippets.map { it.first }.toTypedArray()
        AlertDialog.Builder(this, R.style.ThemeOverlay_OsTerminal_Dialog)
            .setTitle("Quick Snippets (Chạm để chạy)")
            .setItems(titles) { _, which ->
                currentSession()?.write(snippets[which].second)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun currentSession(): TerminalSession? = sessions.getOrNull(activeIndex)?.second

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    // --- TerminalViewClient ---
    override fun onScale(scale: Float): Float {
        if (scale < 0.9f || scale > 1.1f) {
            adjustFont(if (scale > 1f) 1 else -1)
            return 1.0f
        }
        return scale
    }

    override fun onSingleTapUp(e: MotionEvent?) {
        terminalView.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    override fun shouldEnforceCharBasedInput(): Boolean = true
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false
    override fun onLongPress(event: MotionEvent?): Boolean = false

    override fun readControlKey(): Boolean {
        val v = ctrlArmed
        if (ctrlArmed) {
            ctrlArmed = false
            runOnUiThread { updateModifierStyles() }
        }
        return v
    }

    override fun readAltKey(): Boolean {
        val v = altArmed
        if (altArmed) {
            altArmed = false
            runOnUiThread { updateModifierStyles() }
        }
        return v
    }

    override fun readShiftKey(): Boolean = false
    override fun readFnKey(): Boolean = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean = false
    override fun onEmulatorSet() {
        currentSession()?.let { applyOsmiumColors(it) }
    }

    // --- TerminalSessionClient ---
    override fun onTextChanged(changedSession: TerminalSession) {
        terminalView.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) {
        val t = changedSession.title
        if (!t.isNullOrBlank() && changedSession == currentSession()) {
            runOnUiThread { tvSessionTitle.text = t }
        }
    }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        runOnUiThread {
            val idx = sessions.indexOfFirst { it.second == finishedSession }
            if (idx >= 0) {
                sessions.removeAt(idx)
                if (sessions.isEmpty()) {
                    startAndroidSession()
                } else {
                    switchToSession((idx - 1).coerceAtLeast(0))
                }
            }
        }
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
        if (text.isNullOrEmpty()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("OsTerminal", text))
        Toast.makeText(this, "Đã copy", Toast.LENGTH_SHORT).show()
    }

    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        session?.write(clip)
    }

    override fun onBell(session: TerminalSession) {}
    override fun onColorsChanged(session: TerminalSession) {}
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE

    // --- Logger callbacks ---
    override fun logError(tag: String?, message: String?) { Log.e(tag ?: "OsTerminal", message ?: "") }
    override fun logWarn(tag: String?, message: String?) { Log.w(tag ?: "OsTerminal", message ?: "") }
    override fun logInfo(tag: String?, message: String?) { Log.i(tag ?: "OsTerminal", message ?: "") }
    override fun logDebug(tag: String?, message: String?) { Log.d(tag ?: "OsTerminal", message ?: "") }
    override fun logVerbose(tag: String?, message: String?) { Log.v(tag ?: "OsTerminal", message ?: "") }
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
        Log.e(tag ?: "OsTerminal", message ?: "", e)
    }
    override fun logStackTrace(tag: String?, e: Exception?) {
        Log.e(tag ?: "OsTerminal", "", e)
    }
}
