package ai.osmium.terminal

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Button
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
        sessionListContainer = findViewById(R.id.sessionListContainer)
        extraKeysRow = findViewById(R.id.extraKeysRow)

        terminalView.setTerminalViewClient(this)
        terminalView.setTextSize(dpToPx(fontSizeSp))
        terminalView.setTypeface(Typeface.MONOSPACE)
        terminalView.keepScreenOn = true

        findViewById<TextView>(R.id.btnDrawer).setOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }
        findViewById<TextView>(R.id.btnLinuxQuick).setOnClickListener {
            showDistroManagerDialog()
        }
        findViewById<Button>(R.id.btnNewAndroid).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startAndroidSession()
        }
        findViewById<Button>(R.id.btnOpenDistros).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showDistroManagerDialog()
        }
        findViewById<Button>(R.id.btnSnippets).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showSnippetsDialog()
        }
        findViewById<Button>(R.id.btnFontDown).setOnClickListener { adjustFont(-1) }
        findViewById<Button>(R.id.btnFontUp).setOnClickListener { adjustFont(1) }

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

    private fun switchToSession(index: Int) {
        if (index !in sessions.indices) return
        activeIndex = index
        val (label, session) = sessions[index]
        terminalView.attachSession(session)
        tvSessionTitle.text = "OsTerminal · $label"
        refreshSessionList()
    }

    private fun refreshSessionList() {
        sessionListContainer.removeAllViews()
        sessions.forEachIndexed { idx, (label, _) ->
            val tv = TextView(this).apply {
                text = if (idx == activeIndex) "> $label" else "  $label"
                typeface = Typeface.MONOSPACE
                textSize = 12.5f
                setPadding(dpToPx(10), dpToPx(9), dpToPx(10), dpToPx(9))
                setTextColor(if (idx == activeIndex) Color.parseColor("#2DD4BF") else Color.parseColor("#C5CBD4"))
                setBackgroundColor(if (idx == activeIndex) Color.parseColor("#161920") else Color.TRANSPARENT)
                setOnClickListener {
                    switchToSession(idx)
                    drawerLayout.closeDrawer(GravityCompat.START)
                }
            }
            sessionListContainer.addView(tv)
        }
    }

    private fun showDistroManagerDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(18), dpToPx(14), dpToPx(18), dpToPx(8))
            setBackgroundColor(Color.parseColor("#101216"))
        }

        val statusTv = TextView(this).apply {
            text = if (linuxManager.isProotReady()) {
                "PRoot arm64: Sẵn sàng (không cần Root)"
            } else {
                "PRoot arm64 sẽ tự tải (~300 KB) khi cài distro đầu tiên"
            }
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            setTextColor(Color.parseColor("#8A93A2"))
            setPadding(0, 0, 0, dpToPx(12))
        }
        container.addView(statusTv)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Ubuntu / Linux Distro Manager")
            .setView(container)
            .setNegativeButton("Đóng", null)
            .create()

        DistroCatalog.DISTROS.forEach { distro ->
            val installed = linuxManager.isDistroInstalled(distro.id)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#161920"))
                setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(10) }
            }

            val title = TextView(this).apply {
                text = "${distro.name}  ${if (installed) "[ĐÃ CÀI]" else "[CHƯA CÀI]"}"
                typeface = Typeface.MONOSPACE
                textSize = 13f
                setTextColor(if (installed) Color.parseColor("#2DD4BF") else Color.parseColor("#F4F5F7"))
            }
            val sub = TextView(this).apply {
                text = distro.subtitle
                textSize = 11.5f
                setTextColor(Color.parseColor("#8A93A2"))
                setPadding(0, dpToPx(2), 0, dpToPx(8))
            }

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val primaryBtn = Button(this).apply {
                text = if (installed) "Mở ${distro.id.uppercase()}" else "Cài đặt (~${distro.approxSizeMb} MB)"
                isAllCaps = false
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setOnClickListener {
                    dialog.dismiss()
                    if (installed) {
                        startDistroSession(distro)
                    } else {
                        runDistroInstall(distro)
                    }
                }
            }
            btnRow.addView(primaryBtn)

            if (installed) {
                val removeBtn = Button(this).apply {
                    text = "Xóa"
                    isAllCaps = false
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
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

            card.addView(title)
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
        }
        val msg = TextView(this).apply {
            text = "Đang chuẩn bị cài ${distro.name}..."
            typeface = Typeface.MONOSPACE
            textSize = 12f
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            setPadding(0, dpToPx(12), 0, 0)
        }
        box.addView(msg)
        box.addView(bar)

        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Cài đặt ${distro.name}")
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
                AlertDialog.Builder(this@MainActivity)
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
            "SNIP" to "__SNIP__",
            "PASTE" to "__PASTE__"
        )
        keys.forEach { (label, seq) ->
            val tv = TextView(this).apply {
                text = label
                typeface = Typeface.MONOSPACE
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#C5CBD4"))
                setBackgroundColor(Color.parseColor("#161920"))
                setPadding(dpToPx(11), dpToPx(6), dpToPx(11), dpToPx(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dpToPx(30)
                ).apply { marginEnd = dpToPx(5) }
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
                        "SNIP" -> showSnippetsDialog()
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
        ctrlKeyView?.setTextColor(Color.parseColor(if (ctrlArmed) "#090A0C" else "#C5CBD4"))
        ctrlKeyView?.setBackgroundColor(Color.parseColor(if (ctrlArmed) "#2DD4BF" else "#161920"))
        altKeyView?.setTextColor(Color.parseColor(if (altArmed) "#090A0C" else "#C5CBD4"))
        altKeyView?.setBackgroundColor(Color.parseColor(if (altArmed) "#2DD4BF" else "#161920"))
    }

    private fun showSnippetsDialog() {
        val snippets = listOf(
            "Ubuntu: Cài Desktop XFCE4 + VNC" to "osmi-gui-install\n",
            "Ubuntu: Bật VNC Desktop (:1 -> 127.0.0.1:5901)" to "osmi-vnc-start\n",
            "Ubuntu: Tắt VNC Desktop (:1)" to "osmi-vnc-stop\n",
            "Ubuntu: Cài Dev Pack (git, curl, python3, nano)" to "apt-get update && apt-get install -y git curl wget python3 python3-pip nano\n",
            "Ubuntu: Cài Node.js LTS" to "apt-get update && apt-get install -y nodejs npm\n",
            "Alpine: Cài Dev Pack (git, curl, python3, bash)" to "apk update && apk add git curl python3 bash nano\n",
            "Mở thư mục bộ nhớ điện thoại (/sdcard)" to "cd /sdcard && ls -la\n",
            "Xem thông tin hệ thống (uname + RAM)" to "uname -a && free -h\n"
        )
        val titles = snippets.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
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
    override fun onEmulatorSet() {}

    // --- TerminalSessionClient ---
    override fun onTextChanged(changedSession: TerminalSession) {
        terminalView.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) {
        val t = changedSession.title
        if (!t.isNullOrBlank() && changedSession == currentSession()) {
            runOnUiThread { tvSessionTitle.text = "OsTerminal · $t" }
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
