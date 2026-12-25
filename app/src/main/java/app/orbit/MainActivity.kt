package app.orbit

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.util.Base64
import android.widget.VideoView
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Orbit v0.2: Home / Tools / Files / All.
 *
 * Plain Android Views + Kotlin stdlib only, no background work, so the APK
 * stays tiny and idle battery use is ~zero. Everything the user arranges
 * (pinned apps, groups, schedule, study folders, PDF highlights) is stored
 * locally in SharedPreferences; study files are read through the Storage
 * Access Framework, so no storage permission is needed.
 */
class MainActivity : Activity() {

    private data class AppEntry(val label: String, val pkg: String)
    private data class ScheduleItem(val id: String, var title: String, var at: Long, var categoryId: String = "", var subjectId: String = "")
    private data class SchedCategory(val id: String, var name: String)
    private data class Group(val id: String, var name: String, val apps: MutableList<String>)
    private data class Subject(val id: String, var name: String, val treeUri: String)
    private data class DocFile(val name: String, val mime: String, val docId: String, val isDir: Boolean, val size: Long = -1, val modified: Long = 0)

    // Appearance: user-chosen background/accent, persisted locally.
    // Defaults stay white/silver on true black.
    private val bg: Int get() = prefs.getInt("bg_color", Color.BLACK)
    private val accent: Int get() = prefs.getInt("accent_color", getColor(R.color.accent))
    private val isLightBg: Boolean get() {
        val c = bg
        return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) > 150
    }
    private val card: Int get() = if (bg == Color.BLACK) Color.parseColor("#0B0B0C")
        else blend(bg, if (isLightBg) Color.BLACK else Color.WHITE, 0.08f)
    private val cardStroke: Int get() = if (bg == Color.BLACK) Color.parseColor("#1F1F22")
        else blend(bg, if (isLightBg) Color.BLACK else Color.WHITE, 0.22f)
    private val textMain: Int get() = if (isLightBg) Color.BLACK else Color.parseColor("#F2F2F3")
    private val textDim: Int get() = if (isLightBg) Color.parseColor("#555555")
                                     else Color.parseColor("#9A9AA0")

    private fun blend(a: Int, b: Int, f: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())

    private lateinit var prefs: SharedPreferences
    private lateinit var content: FrameLayout
    private lateinit var navButtons: List<TextView>
    private lateinit var navView: View
    private var apps: List<AppEntry> = emptyList()
    private val iconCache = HashMap<String, android.graphics.drawable.Drawable?>()
    private val thumbCache = HashMap<String, Bitmap>()
    private val thumbExecutor = java.util.concurrent.Executors.newFixedThreadPool(2)

    private fun luminance(c: Int) =
        0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
    private val onAccent: Int get() = if (luminance(accent) > 150) Color.BLACK else Color.WHITE

    /** Stable shade per schedule category: monochrome, derived from the
     *  user's accent (white/silver by default), never a fixed color. */
    private fun categoryColor(id: String): Int {
        val shades = listOf(0.95f, 0.75f, 0.55f, 0.85f, 0.65f, 0.45f)
        return blend(bg, accent, shades[Math.floorMod(id.hashCode(), shades.size)])
    }

    private var currentTab = 0
    private var editMode = false
    private var selectedGroupId: String? = null // null = all pinned
    private var selectedAllGroupId: String? = null
    private var schedFilterCatId: String? = null
    private var overlayBack: (() -> Unit)? = null
    // File navigation: breadcrumb stack inside a subject folder, and
    // where a file viewer returns to (file list, scroll preserved).
    private data class Crumb(val docId: String, val name: String)
    private var viewerReturn: (() -> Unit)? = null
    private var pdfSearchRect: RectF? = null
    private var pdfSearchPage = -1
    private var pdfRuns: List<PdfText.Run>? = null
    // Word-level text selection: handles drag over these words.
    private data class SelWord(val text: String, val left: Float,
        val top: Float, val right: Float, val bottom: Float, val line: Int)
    private var selWords: List<SelWord> = emptyList()
    private var selStart = -1
    private var selEnd = -1
    private var selWordPage = -1
    private var pdfRestorePlace = true
    private var pdfResumeZoom = 1f
    private var pdfResumeCx = 0.5f
    private var pdfResumeCy = 0.5f
    private var searchGeneration = 0
    private val pdfTextCache = HashMap<String, List<PdfText.Run>>()

    // Pending SAF flows.
    private var pendingSubjectName: String? = null
    private var pendingExport: ((OutputStream) -> Unit)? = null
    private var pendingCreate: ((Uri) -> Unit)? = null
    private var pendingImagePick: ((List<Uri>) -> Unit)? = null
    private var pendingPdfPick: ((List<Uri>) -> Unit)? = null
    private var pendingExportLabel: Pair<String, String>? = null

    // Open PDF state.
    private var pdfFd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfUri: Uri? = null
    private var pdfPage = 0
    private var pdfBitmap: Bitmap? = null
    private var pdfPrevBitmap: Bitmap? = null
    private var pdfNextBitmap: Bitmap? = null
    private var regionBitmap: Bitmap? = null
    private var highlightMode = false
    // none | highlight | selection | text | pen | marker | eraser
    private var annotationMode = "none"
    private var highlights = HashMap<Int, MutableList<MutableList<Float>>>()
    private var pdfTexts =
        HashMap<Int, MutableList<Triple<Float, Float, String>>>()
    private var annotationFileUri: Uri? = null
    private var highlightView: HighlightView? = null
    private var pdfPageLabel: TextView? = null
    private var pdfTitle = ""
    private val pdfLock = Any()
    private var thumbSheetGen = 0
    private val pageThumbExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("orbit", MODE_PRIVATE)
        L.init(this)
        currentTab = savedInstanceState?.getInt("tab", 0) ?: 0
        apps = loadLaunchableApps()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            layoutDirection = if (L.ar) View.LAYOUT_DIRECTION_RTL
                              else View.LAYOUT_DIRECTION_LTR
        }
        // Edge-to-edge (target 35): keep content clear of the status
        // and navigation bars; fullscreen insets shrink to zero.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(
                android.view.WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        navView = buildNav()
        root.addView(navView)
        setContentView(root)
        showTab(currentTab)
        handleShareIntent(intent)
        UpdateChecker.maybeCheck(this)
        startMinuteTicker()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    /** Share to Orbit: text, link or any file(s) -> a new note,
     *  opened immediately. Shared files are copied into Orbit's own
     *  storage so the note keeps working after the sender's grant
     *  expires; the attachment card in the note opens the file.
     *  ACTION_VIEW for a PDF (tapping a PDF in a file manager) still
     *  goes straight to the reader. */
    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            if ((intent.type ?: "") == "application/pdf" ||
                uri.toString().endsWith(".pdf", true)) openPdf(uri)
            else loadMcq(uri)
            return
        }
        if (intent.action != Intent.ACTION_SEND &&
            intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val streams = mutableListOf<Uri>()
        fun addStream(u: Uri?) { if (u != null && u !in streams) streams.add(u) }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            addStream(intent.getParcelableExtra(
                Intent.EXTRA_STREAM, Uri::class.java))
            intent.getParcelableArrayListExtra(
                Intent.EXTRA_STREAM, Uri::class.java)
                ?.forEach { addStream(it) }
        } else {
            @Suppress("DEPRECATION")
            addStream(intent.getParcelableExtra(Intent.EXTRA_STREAM))
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                ?.forEach { addStream(it) }
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) addStream(clip.getItemAt(i).uri)
        }
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
            ?.trim().orEmpty()
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?.trim().orEmpty()
        if (streams.isEmpty() && text.isEmpty() && subject.isEmpty()) return
        val attachments = streams.map { uri ->
            NoteAttachment(
                uri = uri.toString(),
                name = displayName(uri),
                mime = contentResolver.getType(uri)
                    ?: intent.type?.takeIf { it != "*/*" } ?: "")
        }.toMutableList()
        val firstImage = attachments.firstOrNull {
            it.mime.startsWith("image/") }
        val title = when {
            subject.isNotEmpty() -> subject
            attachments.size == 1 -> attachments[0].name
            attachments.isNotEmpty() -> "${attachments.size} " +
                L.t("shared files")
            else -> text.lineSequence().firstOrNull { it.isNotBlank() }
                ?.take(80).orEmpty()
        }
        val body = when {
            text.isNotEmpty() -> text
            subject.isNotEmpty() && attachments.isEmpty() -> subject
            else -> ""
        }
        val doc = NoteDoc(
            id = System.currentTimeMillis().toString(),
            title = title, body = body,
            imageUri = firstImage?.uri ?: "",
            attachments = attachments)
        val list = standaloneNotes()
        list.add(0, doc); saveStandaloneNotes(list)
        openStandaloneNote(doc.id)
        if (attachments.isNotEmpty()) copySharedAttachments(doc.id, streams)
    }

    /** Copy shared files into filesDir/shared and point the note's
     *  attachments at the copies (served by SharedFileProvider). */
    private fun copySharedAttachments(noteId: String, streams: List<Uri>) {
        Thread {
            val copied = HashMap<String, String>()
            for (uri in streams) {
                try {
                    val safe = displayName(uri)
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .ifBlank { "shared-file" }
                    val dir = java.io.File(filesDir, "shared")
                    dir.mkdirs()
                    val dest = java.io.File(dir,
                        "${noteId}-${uri.hashCode().toUInt().toString(16)}-$safe")
                    contentResolver.openInputStream(uri)?.use { input ->
                        java.io.FileOutputStream(dest).use { input.copyTo(it) }
                    } ?: continue
                    copied[uri.toString()] =
                        "content://app.orbit.shared/" + Uri.encode(dest.name)
                } catch (e: Exception) { /* keep original URI */ }
            }
            if (copied.isEmpty()) return@Thread
            runOnUiThread {
                val list = standaloneNotes()
                val doc = list.firstOrNull { it.id == noteId }
                    ?: return@runOnUiThread
                doc.attachments.forEach { att ->
                    copied[att.uri]?.let { att.uri = it }
                }
                copied[doc.imageUri]?.let { doc.imageUri = it }
                saveStandaloneNotes(list)
            }
        }.start()
    }

    private fun openAttachment(doc: NoteDoc, att: NoteAttachment) {
        val uri = Uri.parse(att.uri)
        val back: () -> Unit = if (doc.id.isNotEmpty())
            ({ openStandaloneNote(doc.id) }) else ({ showNotesList() })
        when {
            att.mime == "application/pdf" ||
                att.name.endsWith(".pdf", true) -> openPdf(uri, back)
            att.mime.startsWith("image/") -> openImage(uri, att.name, back)
            att.mime.startsWith("video/") -> openVideo(uri, att.name, back)
            else -> openExternal(uri, att.mime)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val back = overlayBack
        if (back != null) back() else super.onBackPressed()
    }

    private val tickerHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val countdownTexts = mutableListOf<Pair<TextView, ScheduleItem>>()
    private val countdownRings = mutableListOf<View>()
    private fun startMinuteTicker() {
        tickerHandler.postDelayed(object : Runnable {
            override fun run() {
                // Update countdown text + ring dot in place, once a minute.
                if (currentTab == 0 && overlayBack == null) {
                    var expired = false
                    for ((tv, item) in countdownTexts) {
                        if (item.at <= System.currentTimeMillis()) expired = true
                        tv.text = formatWhen(item.at)
                    }
                    countdownRings.forEach { it.invalidate() }
                    if (expired && !editMode) showTab(0)
                }
                tickerHandler.postDelayed(this, 60_000)
            }
        }, 60_000)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", currentTab)
    }

    override fun onDestroy() {
        tickerHandler.removeCallbacksAndMessages(null)
        closePdf()
        thumbExecutor.shutdownNow()
        super.onDestroy()
    }

    // ---------- apps data ----------

    private fun loadLaunchableApps(): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, 0)
            .map { AppEntry(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private fun launchApp(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) toast("App not found")
        else startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun appByPkg(pkg: String) = apps.firstOrNull { it.pkg == pkg }

    /** Ordered pinned package list; first run derives defaults, after that
     *  the list is exactly what the user arranged (even if empty). */
    private fun pinnedPkgs(): MutableList<String> {
        if (!prefs.getBoolean("pinned_init", false)) {
            val old = prefs.getStringSet("pinned", emptySet()) ?: emptySet()
            val initial = if (old.isNotEmpty()) apps.filter { it.pkg in old }.map { it.pkg }
                          else apps.take(8).map { it.pkg }
            savePinned(initial)
            prefs.edit().putBoolean("pinned_init", true).apply()
            return initial.toMutableList()
        }
        return jsonStringList(prefs.getString("pinned_order", "[]"))
    }

    private fun savePinned(list: List<String>) {
        prefs.edit().putString("pinned_order", JSONArray(list).toString()).apply()
    }

    private fun groups(): MutableList<Group> {
        val arr = JSONArray(prefs.getString("groups", "[]") ?: "[]")
        val out = mutableListOf<Group>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Group(o.getString("id"), o.getString("name"),
                jsonStringList(o.optJSONArray("apps")?.toString() ?: "[]")))
        }
        return out
    }

    private fun saveGroups(list: List<Group>) {
        val arr = JSONArray()
        for (g in list) arr.put(JSONObject().put("id", g.id).put("name", g.name)
            .put("apps", JSONArray(g.apps)))
        prefs.edit().putString("groups", arr.toString()).apply()
    }

    /** The package list Home is currently showing (pinned, or one group). */
    private fun homePkgs(): MutableList<String> {
        val gid = selectedGroupId ?: return pinnedPkgs()
        return groups().firstOrNull { it.id == gid }?.apps?.toMutableList() ?: mutableListOf()
    }

    private fun saveHomePkgs(list: List<String>) {
        val gid = selectedGroupId
        if (gid == null) savePinned(list)
        else {
            val gs = groups()
            gs.firstOrNull { it.id == gid }?.let { it.apps.clear(); it.apps.addAll(list) }
            saveGroups(gs)
        }
    }

    private fun jsonStringList(json: String?): MutableList<String> {
        val out = mutableListOf<String>()
        try {
            val arr = JSONArray(json ?: "[]")
            for (i in 0 until arr.length()) out.add(arr.getString(i))
        } catch (e: Exception) { /* corrupted prefs: start empty */ }
        return out
    }

    // ---------- chrome ----------

    private fun buildNav(): View {
        val labels = listOf("⌂\nHome", "⚙\nTools", "▤\nFiles", "▦\nAll").map { L.t(it) }
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(card)
            setPaddingRelative(dp(8), dp(6), dp(8), dp(10))
        }
        navButtons = labels.mapIndexed { index, label ->
            TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 13f
                setLineSpacing(0f, 1.15f)
                setPaddingRelative(0, dp(7), 0, dp(7))
                setOnClickListener { showTab(index) }
                nav.addView(this, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
        }
        return nav
    }

    private fun showTab(index: Int) {
        currentTab = index
        overlayBack = null
        navView.visibility = View.VISIBLE
        if (index != 0) editMode = false
        closePdf()
        navButtons.forEachIndexed { i, btn ->
            btn.setTextColor(if (i == index) accent else textDim)
            btn.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            btn.background = if (i == index) rounded(blend(card, accent, 0.16f), dp(14)) else null
        }
        content.removeAllViews()
        content.addView(when (index) {
            0 -> homeScreen()
            1 -> toolsScreen()
            2 -> studyScreen()
            else -> allScreen("")
        })
    }

    /** Full-screen overlay (schedule, files, viewers) with a back action. */
    private fun showOverlay(view: View, back: () -> Unit) {
        overlayBack = back
        navView.visibility = View.GONE
        content.removeAllViews()
        content.addView(view)
    }

    // ---------- Home ----------

    // Home sections: user can reorder/hide them (Tools > Home layout).
    private fun homeSections(): MutableList<String> {
        val saved = jsonStringList(prefs.getString("home_sections", "[]"))
        val all = listOf("nearest", "groups", "apps", "tools")
        val out = saved.filter { it in all }.toMutableList()
        for (k in all) if (k !in out) out.add(k)
        return out
    }

    private fun hiddenSections(): MutableSet<String> =
        jsonStringList(prefs.getString("home_hidden", "[]")).toMutableSet()

    private fun homeScreen(): View {
        countdownTexts.clear(); countdownRings.clear()
        val col = column().apply {
            setPaddingRelative(dp(16), dp(16), dp(16), dp(110))
        }
        // First screen, same on first use: two big clear actions.
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun bigButton(label: String, icon: String, primary: Boolean,
                      onClick: () -> Unit) = TextView(this).apply {
            text = "$icon\n" + L.t(label)
            textSize = 19f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f)
            setTextColor(if (primary) onAccent else textMain)
            background = rounded(if (primary) accent else card, dp(20))
            setPaddingRelative(dp(10), dp(24), dp(10), dp(24))
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                marginEnd = if (primary) dp(6) else 0
                marginStart = if (primary) 0 else dp(6)
            }
            setOnClickListener { onClick() }
        }
        actions.addView(bigButton("Open file", "▤", true) {
            pickPdfs(multiple = false) { uris ->
                uris.firstOrNull()?.let { openPdf(it) }
            }
        })
        actions.addView(bigButton("New note", "✎", false) {
            val list = standaloneNotes()
            val doc = NoteDoc(id = System.currentTimeMillis().toString())
            list.add(0, doc); saveStandaloneNotes(list)
            openStandaloneNote(doc.id)
        })
        col.addView(actions)
        col.addView(searchBox("⌕  Search apps, notes, files",
            debounceMs = -1) { q ->
            if (q.isNotBlank()) showUnifiedSearch(q)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
                .apply { topMargin = dp(12); bottomMargin = dp(4) }
        })
        val libCount = libraryEntries().size
        col.addView(cardView("Library",
            if (L.ar) "$libCount ملف · افتح أو حل أي واحد"
            else "$libCount files · open or solve any of them",
            "▤") { showLibrary() }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
        })
        // Recent: files and notes, one tap resumes the last place.
        // Hidden entirely when empty (Open file / New note above
        // are already the clear action).
        val recent = mutableListOf<Triple<Long, String, () -> Unit>>()
        val seenRecent = mutableSetOf<String>()
        fun recentKey(kind: String, name: String) =
            kind + ":" + name.trim().lowercase()
        for (e in libraryEntries()) {
            val uri = Uri.parse(e.uri)
            val name = Uri.decode(e.name).trim()
            if (name.isEmpty()) continue
            if (!seenRecent.add(recentKey("file", name))) continue
            val missing = backupMissing().any { it.first == e.uri }
            val label = if (e.kind == "pdf") {
                val page = prefs.getInt(
                    "resume_" + highlightKey(uri), 0)
                "▤  " + L.iso(name) + "  ·  " + L.t("Page") + " " +
                    (page + 1)
            } else {
                val prog = mcqProgressSummary(e.uri)
                "✓  " + L.iso(name) + if (prog != null)
                    "  ·  ${prog.first}/${prog.second}" else ""
            }
            recent.add(Triple(e.at, label +
                if (missing) "  ·  " + L.t("not in backup") else "") {
                if (missing) relinkMissing(e.uri, name)
                else if (e.kind == "pdf") openPdf(uri)
                else loadMcq(uri)
            })
        }
        for ((idx, doc) in standaloneNotes().withIndex()) {
            val at = doc.id.toLongOrNull() ?: (1_000_000L - idx)
            // Untitled empty notes never appear in Recent.
            val raw = doc.title.ifEmpty {
                doc.body.lines().firstOrNull { it.isNotBlank() } ?: ""
            }
            val name = Uri.decode(raw).trim()
            if (name.isEmpty()) continue
            if (!seenRecent.add(recentKey("note", name))) continue
            recent.add(Triple(at, "✎  " + L.iso(name)) {
                openStandaloneNote(doc.id)
            })
        }
        val topRecent = recent.sortedByDescending { it.first }.take(5)
        if (topRecent.isNotEmpty()) {
            col.addView(sectionLabel("Recent"))
            for ((_, label, open) in topRecent)
                col.addView(cardView(label, "", null, chevron = false) { open() })
        }
        // Tools.
        col.addView(sectionLabel("Tools"))
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        toolRow.addView(chip("∑ " + L.t("Calculator"), false) {
            showCalculatorTool()
        })
        toolRow.addView(chip("▦ " + L.t("Matrix calculator"), false) {
            showMatrixCalculatorTool()
        })
        toolRow.addView(chip("x₁ " + L.t("System of equations"), false) {
            showSystemTool()
        })
        toolRow.addView(chip("⇄ " + L.t("Converter"), false) {
            showConverter { }
        })
        toolRow.addView(chip("◷ " + L.t("Schedule"), false) {
            showSchedule()
        })
        col.addView(hScroll(toolRow))
        val hidden = hiddenSections()
        for (section in homeSections()) {
            if (section in hidden) continue
            when (section) {
                "nearest" -> {
                    val now = System.currentTimeMillis()
                    if (scheduleItems().any { it.at > now })
                        addNearestSection(col)
                }
                "groups" -> if (groups().isNotEmpty())
                    col.addView(groupChips())
                "apps" -> {
                    val pkgs = homePkgs().filter { appByPkg(it) != null }
                    if (pkgs.isNotEmpty() || editMode)
                        addAppsSection(col)
                }
                "tools" -> {
                    col.addView(sectionLabel("My tools"))
                    col.addView(toolGrid())
                }
            }
        }
        return scroll(col)
    }

    private fun addNearestSection(col: LinearLayout) {
        col.addView(sectionLabel("Nearest thing"))
        val now = System.currentTimeMillis()
        val upcoming = scheduleItems().filter { it.at > now }
        schedCategories() // ensure defaults + priority exist on first run
        val priorityId = prefs.getString("priority_cat", null)
        val priorityNext = if (priorityId == null) null
            else upcoming.filter { it.categoryId == priorityId }.minByOrNull { it.at }
        if (priorityNext != null) {
            // Priority category stays on top, never displaced by other items.
            col.addView(nearestCard(priorityNext, true))
            val other = upcoming.filter { it.categoryId != priorityId }.minByOrNull { it.at }
            if (other != null) col.addView(nearestCard(other, false))
        } else {
            val next = upcoming.minByOrNull { it.at }
            if (next != null) col.addView(nearestCard(next, false))
            else col.addView(emptyNearestCard())
        }
    }

    /** Hero card for the nearest schedule item: accent-tinted gradient,
     *  category color dot, big countdown on the side. */

    private fun emptyNearestCard(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(blend(card, accent, 0.10f), card)
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), blend(bg, textMain, 0.24f))
            }
            setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener { showSchedule() }
        }
        row.addView(iconChip("◷"))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(14), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = L.t("Nothing scheduled"); textSize = 17f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
        })
        texts.addView(TextView(this).apply {
            text = L.t("Your nearest thing will live here")
            textSize = 13f; setTextColor(textDim); setPaddingRelative(0, dp(3), 0, 0)
        })
        texts.addView(TextView(this).apply {
            text = L.t("＋  Add schedule")
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(onAccent)
            background = rounded(accent, dp(12))
            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) }
            setOnClickListener { showSchedule() }
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        return row
    }

    private fun nearestCard(item: ScheduleItem, priority: Boolean): View {
        val catColor = categoryColor(item.categoryId)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    blend(blend(card, accent, if (priority) 0.14f else 0.08f),
                          if (isLightBg) Color.BLACK else Color.WHITE, 0.04f),
                    blend(bg, accent, 0.04f))).apply {
                cornerRadius = dp(20).toFloat()
                // Hairline ~24% white on black: card separates from the
                // background without gloss.
                setStroke(dp(1), blend(bg, textMain, 0.24f))
            }
            setPaddingRelative(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }
            setOnClickListener { showSchedule() }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val catRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        catRow.addView(TextView(this).apply {
            text = (if (priority) "★ " else "") + categoryName(item.categoryId).uppercase(L.locale())
            textSize = 11f; typeface = Typeface.DEFAULT_BOLD
            letterSpacing = if (L.ar) 0f else 0.12f; setTextColor(textDim)
        })
        texts.addView(catRow)
        texts.addView(TextView(this).apply {
            text = item.title; textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPaddingRelative(0, dp(5), 0, 0)
        })
        val countdownText = TextView(this).apply {
            text = formatWhen(item.at)
            textSize = 13f; setTextColor(textDim)
            fontFeatureSettings = "tnum"
            setPaddingRelative(0, dp(3), 0, 0)
        }
        texts.addView(countdownText)
        countdownTexts.add(countdownText to item)
        val linked = subjects().firstOrNull { it.id == item.subjectId }
        texts.addView(TextView(this).apply {
            text = if (linked != null) L.t("Open ${linked.name} files") else L.t("Open subject files")
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(onAccent)
            background = rounded(accent, dp(12))
            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) }
            setOnClickListener {
                if (linked != null) openSubjectRoot(linked)
                else showSchedule()
            }
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        val ring = OrbitRingView(this, item, accent, textMain, textDim)
        countdownRings.add(ring)
        ring.layoutParams = LinearLayout.LayoutParams(dp(88), dp(88))
        val count = ring
        row.addView(count)
        return row
    }

    private fun countdownParts(at: Long): Pair<String, String> {
        val diff = at - System.currentTimeMillis()
        if (diff <= 0) return L.t("now") to ""
        val mins = diff / 60000
        val days = mins / 1440; val hours = (mins % 1440) / 60; val m = mins % 60
        return when {
            days > 0 -> "$days" to L.t(if (days == 1L) "day" else "days")
            hours > 0 -> "$hours" to L.t(if (hours == 1L) "hour" else "hours")
            else -> "${max(1, m)}" to L.t("min")
        }
    }

    private fun addAppsSection(col: LinearLayout) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, dp(18), 0, dp(10))
        }
        val groupName = selectedGroupId?.let { id -> groups().firstOrNull { it.id == id }?.name }
        header.addView(View(this).apply {
            background = rounded(accent, dp(2))
        }, LinearLayout.LayoutParams(dp(3), dp(16)).apply { marginEnd = dp(9) })
        header.addView(TextView(this).apply {
            text = L.t(groupName ?: "Daily apps").uppercase(L.locale())
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            letterSpacing = if (L.ar) 0f else 0.14f; setTextColor(textMain)
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(chip(if (editMode) "Done" else "Edit", editMode) {
            editMode = !editMode; showTab(0)
        })
        col.addView(header)
        val pkgs = homePkgs().filter { appByPkg(it) != null }
        if (pkgs.isEmpty() && !editMode) {
            col.addView(hint("Nothing here yet. Tap Edit to add apps."))
        }
        col.addView(appGrid(pkgs))
        if (editMode) {
            col.addView(cardView("+ Add app", "Pick from installed apps", "＋") {
                pickApp { entry ->
                    val list = homePkgs()
                    if (entry.pkg !in list) { list.add(entry.pkg); saveHomePkgs(list) }
                    showTab(0)
                }
            })
            col.addView(hint("Use ◀ ▶ to reorder, ✕ to remove. Long-press a group chip to rename or delete it."))
        } else {
            col.addView(hint("Long-press an app to edit this section."))
        }
    }

    private fun groupChips(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("All", selectedGroupId == null) {
            selectedGroupId = null; showTab(0)
        })
        for (g in groups()) {
            val c = chip(g.name, selectedGroupId == g.id) {
                selectedGroupId = g.id; showTab(0)
            }
            c.setOnLongClickListener { groupMenu(g); true }
            row.addView(c)
        }
        row.addView(chip("+ Group", false) { createGroup { showTab(0) } })
        return hScroll(row).apply {
            setPaddingRelative(0, dp(18), dp(16), dp(6))
        }
    }

    private fun createGroup(after: (Group) -> Unit) {
        textDialog("New group", "Group name, e.g. AI or Social", "") { name ->
            if (name.isBlank()) return@textDialog
            val gs = groups()
            val g = Group(UUID.randomUUID().toString(), name, mutableListOf())
            gs.add(g); saveGroups(gs)
            after(g)
        }
    }

    private fun groupMenu(g: Group) {
        AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(g.name)
            .setItems(arrayOf(L.t("Rename"), L.t("Delete group"))) { _, which ->
                if (which == 0) {
                    textDialog("Rename group", "Group name", g.name) { name ->
                        if (name.isNotBlank()) {
                            val gs = groups()
                            gs.firstOrNull { it.id == g.id }?.name = name
                            saveGroups(gs); showTab(0)
                        }
                    }
                } else {
                    val gs = groups().filter { it.id != g.id }
                    saveGroups(gs)
                    if (selectedGroupId == g.id) selectedGroupId = null
                    showTab(0)
                }
            }
            .show()
    }

    private fun appGrid(pkgs: List<String>): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var i = 0
        while (i < pkgs.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in 0 until 4) {
                if (i + j < pkgs.size) row.addView(appCell(pkgs[i + j]),
                    LinearLayout.LayoutParams(0, WRAP, 1f))
                else row.addView(View(this), LinearLayout.LayoutParams(0, WRAP, 1f))
            }
            wrap.addView(row)
            i += 4
        }
        return wrap
    }

    private fun appCell(pkg: String): View {
        val entry = appByPkg(pkg)
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPaddingRelative(dp(2), dp(8), dp(2), dp(8))
        }
        val tile = FrameLayout(this).apply {
            background = rounded(blend(card, accent, 0.07f), dp(16))
            setPaddingRelative(dp(7), dp(7), dp(7), dp(7))
        }
        tile.addView(ImageView(this).apply { setImageDrawable(iconFor(pkg)) },
            FrameLayout.LayoutParams(dp(46), dp(46)))
        cell.addView(tile, LinearLayout.LayoutParams(WRAP, WRAP))
        cell.addView(TextView(this).apply {
            text = entry?.label ?: pkg
            textSize = 12f; setTextColor(textMain); gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPaddingRelative(0, dp(6), 0, 0)
        })
        if (editMode) {
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            controls.addView(smallBtn("◀") { moveHomeApp(pkg, -1) })
            controls.addView(smallBtn("✕") {
                val list = homePkgs(); list.remove(pkg); saveHomePkgs(list); showTab(0)
            })
            controls.addView(smallBtn("▶") { moveHomeApp(pkg, +1) })
            cell.addView(controls)
        } else {
            cell.setOnClickListener { launchApp(pkg) }
            cell.setOnLongClickListener { editMode = true; showTab(0); true }
        }
        return cell
    }

    private fun moveHomeApp(pkg: String, delta: Int) {
        val list = homePkgs()
        val i = list.indexOf(pkg)
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        list[i] = list[j]; list[j] = pkg
        saveHomePkgs(list); showTab(0)
    }

    private fun pickApp(onPick: (AppEntry) -> Unit) {
        var shown = apps
        val listView = ListView(this).apply { divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT); dividerHeight = dp(8); setPaddingRelative(dp(2), dp(4), dp(2), dp(4)); clipToPadding = false }
        val adapter = appListAdapter { shown }
        listView.adapter = adapter
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(16), dp(12), dp(16), 0)
        }
        box.addView(searchBox("Search apps") { q ->
            shown = if (q.isBlank()) apps else apps.filter { it.label.contains(q, true) }
            adapter.notifyDataSetChanged()
        })
        box.addView(listView, LinearLayout.LayoutParams(MATCH, dp(420)))
        val dialog = AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(L.t("Add app")).setView(box)
            .setNegativeButton(L.t("Cancel"), null).show()
        listView.setOnItemClickListener { _, _, p, _ -> dialog.dismiss(); onPick(shown[p]) }
    }

    private fun appListAdapter(shown: () -> List<AppEntry>): BaseAdapter =
        object : BaseAdapter() {
            override fun getCount() = shown().size
            override fun getItem(p: Int) = shown()[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                val row = (convert as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = cardGradient()
                    setPaddingRelative(dp(14), dp(10), dp(14), dp(10))
                    layoutParams = android.widget.AbsListView.LayoutParams(MATCH, WRAP).apply {
                        // vertical gap comes from the divider height set on the list
                    }
                    addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(42), dp(42)))
                    addView(TextView(this@MainActivity).apply {
                        textSize = 16f; setTextColor(textMain); setPaddingRelative(dp(14), 0, 0, 0)
                        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(0, WRAP, 1f))
                }
                val entry = shown()[p]
                (row.getChildAt(0) as ImageView).setImageDrawable(iconFor(entry.pkg))
                (row.getChildAt(1) as TextView).text = entry.label
                return row
            }
        }

    // ---------- Schedule ----------

    private fun scheduleItems(): MutableList<ScheduleItem> {
        val arr = JSONArray(prefs.getString("schedule", "[]") ?: "[]")
        val out = mutableListOf<ScheduleItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(ScheduleItem(o.getString("id"), o.getString("title"), o.getLong("at"), o.optString("cat", ""), o.optString("subj", "")))
        }
        return out
    }

    private fun saveSchedule(list: List<ScheduleItem>) {
        val arr = JSONArray()
        for (s in list) arr.put(JSONObject().put("id", s.id).put("title", s.title).put("at", s.at).put("cat", s.categoryId).put("subj", s.subjectId))
        prefs.edit().putString("schedule", arr.toString()).apply()
    }

    private fun schedCategories(): MutableList<SchedCategory> {
        if (!prefs.getBoolean("sched_cats_init", false)) {
            val defaults = mutableListOf(
                SchedCategory(UUID.randomUUID().toString(), "Exams"),
                SchedCategory(UUID.randomUUID().toString(), "Other"))
            saveSchedCategories(defaults)
            prefs.edit().putBoolean("sched_cats_init", true)
                .putString("priority_cat", defaults[0].id).apply()
            return defaults
        }
        val arr = JSONArray(prefs.getString("sched_cats", "[]") ?: "[]")
        val out = mutableListOf<SchedCategory>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(SchedCategory(o.getString("id"), o.getString("name")))
        }
        return out
    }

    private fun saveSchedCategories(list: List<SchedCategory>) {
        val arr = JSONArray()
        for (c in list) arr.put(JSONObject().put("id", c.id).put("name", c.name))
        prefs.edit().putString("sched_cats", arr.toString()).apply()
    }

    private fun categoryName(id: String): String =
        if (id.isBlank()) "" else L.t(schedCategories().firstOrNull { it.id == id }?.name ?: "")

    private fun showSchedule() {
        val col = column()
        col.addView(backTitle("Schedule") { showTab(0) })
        col.addView(schedFilterChips())
        if (!prefs.getBoolean("sched_hint_seen", false)) {
            col.addView(hint("Long-press a category to rename, delete, or make it the ★ priority shown first on Home."))
            prefs.edit().putBoolean("sched_hint_seen", true).apply()
        }
        val now = System.currentTimeMillis()
        val items = scheduleItems()
            .filter { schedFilterCatId == null || it.categoryId == schedFilterCatId }
            .sortedBy { it.at }
        val upcoming = items.filter { it.at > now }
        val past = items.filter { it.at <= now }
        if (items.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(card)
                    setStroke(dp(1), blend(cardStroke, accent, 0.55f))
                }
                setPaddingRelative(dp(20), dp(36), dp(20), dp(36))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(24) }
            }
            empty.addView(TextView(this).apply {
                text = L.t("Nothing scheduled yet")
                textSize = 16f; setTextColor(textDim); gravity = Gravity.CENTER
                setPaddingRelative(0, 0, 0, dp(18))
            })
            empty.addView(TextView(this).apply {
                text = L.t("＋  Add schedule")
                textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(bg); gravity = Gravity.CENTER
                background = rounded(accent, dp(12))
                setPaddingRelative(dp(22), dp(12), dp(22), dp(12))
                layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
                setOnClickListener { editScheduleItem(null) }
            })
            col.addView(empty)
        } else {
            if (upcoming.isNotEmpty()) col.addView(sectionLabel("Upcoming"))
            for (item in upcoming) col.addView(scheduleCard(item, false))
            if (past.isNotEmpty()) col.addView(sectionLabel("Past"))
            for (item in past) col.addView(scheduleCard(item, true))
            col.addView(cardView("+ Add item", "Title, date and time — stored on this phone", "＋") {
                editScheduleItem(null)
            })
        }
        showOverlay(scroll(col)) { showTab(0) }
    }

    private fun schedFilterChips(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("All", schedFilterCatId == null) {
            schedFilterCatId = null; showSchedule()
        })
        val cats = schedCategories()
        val priorityId = prefs.getString("priority_cat", null)
        for (c in cats) {
            val label = if (c.id == priorityId) "★ ${categoryName(c.id)}" else categoryName(c.id)
            val chipView = chip(label, schedFilterCatId == c.id) {
                schedFilterCatId = c.id; showSchedule()
            }
            chipView.setOnLongClickListener { schedCategoryMenu(c); true }
            row.addView(chipView)
        }
        row.addView(TextView(this).apply {
            text = "ⓘ"; textSize = 16f; setTextColor(textDim)
            gravity = Gravity.CENTER
            setPaddingRelative(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity, R.style.OrbitDialog)
                    .setMessage(L.t("Long-press a category to rename, delete, or make it the ★ priority shown first on Home."))
                    .setPositiveButton(L.t("OK"), null).show()
            }
        })
        row.addView(chip("+ Category", false, outline = true) {
            textDialog("New category", "Category name", "") { name ->
                if (name.isNotBlank()) {
                    val cats = schedCategories()
                    cats.add(SchedCategory(UUID.randomUUID().toString(), name))
                    saveSchedCategories(cats); showSchedule()
                }
            }
        })
        return hScroll(row)
    }

    private fun schedCategoryMenu(c: SchedCategory) {
        AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(c.name)
            .setItems(arrayOf(L.t("★ Make priority on Home"), L.t("Rename"), L.t("Delete category"))) { _, which ->
                when (which) {
                    0 -> {
                        prefs.edit().putString("priority_cat", c.id).apply()
                        toast("${c.name} is now the priority category")
                        showSchedule()
                    }
                    1 -> textDialog("Rename category", "Category name", c.name) { name ->
                        if (name.isNotBlank()) {
                            val cats = schedCategories()
                            cats.firstOrNull { it.id == c.id }?.name = name
                            saveSchedCategories(cats); showSchedule()
                        }
                    }
                    else -> {
                        saveSchedCategories(schedCategories().filter { it.id != c.id })
                        if (prefs.getString("priority_cat", null) == c.id)
                            prefs.edit().remove("priority_cat").apply()
                        if (schedFilterCatId == c.id) schedFilterCatId = null
                        showSchedule()
                    }
                }
            }.show()
    }

    private fun scheduleCard(item: ScheduleItem, isPast: Boolean): View {
        val cal = Calendar.getInstance().apply { timeInMillis = item.at }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardGradient()
            setPaddingRelative(dp(14), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) }
            alpha = if (isPast) 0.55f else 1f
            setOnClickListener { editScheduleItem(item) }
        }
        val dateBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(blend(card, categoryColor(item.categoryId), 0.20f), dp(14))
            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
        }
        dateBlock.addView(TextView(this).apply {
            text = cal.get(Calendar.DAY_OF_MONTH).toString()
            textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.CENTER
        })
        dateBlock.addView(TextView(this).apply {
            text = SimpleDateFormat("MMM", L.locale()).format(Date(item.at)).uppercase(L.locale())
            textSize = 10f; letterSpacing = if (L.ar) 0f else 0.1f; setTextColor(textDim); gravity = Gravity.CENTER
        })
        row.addView(dateBlock)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(14), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = item.title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, dp(4), 0, 0)
        }
        subRow.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(categoryColor(item.categoryId))
            }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
        subRow.addView(TextView(this).apply {
            text = (categoryName(item.categoryId).takeIf { it.isNotBlank() }
                        ?.plus(" · ") ?: "") +
                SimpleDateFormat("EEE, h:mm a", L.locale()).format(Date(item.at)) +
                if (isPast) "" else "  ·  " + remaining(item.at)
            textSize = 13f; setTextColor(textDim)
        })
        texts.addView(subRow)
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.setOnLongClickListener {
            AlertDialog.Builder(this, R.style.OrbitDialog)
                .setTitle(item.title)
                .setItems(arrayOf(L.t("Edit"), "Delete")) { _, which ->
                    if (which == 0) editScheduleItem(item)
                    else {
                        saveSchedule(scheduleItems().filter { it.id != item.id })
                        showSchedule()
                    }
                }.show()
            true
        }
        return row
    }

    private fun editScheduleItem(existing: ScheduleItem?) {
        val cal = Calendar.getInstance().apply {
            if (existing != null) timeInMillis = existing.at
            else {
                // Default: next quarter hour.
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                val m = get(Calendar.MINUTE)
                add(Calendar.MINUTE, 15 - (m % 15))
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(20), dp(12), dp(20), dp(4))
        }
        val titleInput = EditText(this).apply {
            hint = L.t("Title")
            setSingleLine(true)
            setText(existing?.title ?: "")
            setSelection(text.length)
            setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(16))
            setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        }
        box.addView(titleInput)
        // Date + time side by side, each opening its own picker.
        val whenRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) }
        }
        fun whenButton(): TextView = TextView(this).apply {
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.CENTER
            background = rounded(card, dp(12))
            setPaddingRelative(dp(10), dp(12), dp(10), dp(12))
        }
        val dateBtn = whenButton()
        val timeBtn = whenButton()
        fun refreshWhen() {
            dateBtn.text = SimpleDateFormat("EEE d MMM", L.locale()).format(cal.time)
            timeBtn.text = SimpleDateFormat("h:mm a", L.locale()).format(cal.time)
        }
        refreshWhen()
        dateBtn.setOnClickListener {
            DatePickerDialog(this, R.style.OrbitDialog, { _, y, m, d -> cal.set(y, m, d); refreshWhen() },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        timeBtn.setOnClickListener {
            TimePickerDialog(this, R.style.OrbitDialog, { _, h, min ->
                cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, min)
                cal.set(Calendar.SECOND, 0); refreshWhen()
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), false).show()
        }
        fun labeled(label: String, btn: TextView): View =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = label; textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = if (L.ar) 0f else 0.12f; setTextColor(textDim)
                    setPaddingRelative(dp(2), 0, 0, dp(6))
                })
                addView(btn)
            }
        whenRow.addView(labeled("DATE", dateBtn),
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dp(8) })
        whenRow.addView(labeled("TIME", timeBtn),
            LinearLayout.LayoutParams(0, WRAP, 1f))
        box.addView(whenRow)
        // Category chips, ending with "+ New".
        var chosenCatId = existing?.categoryId?.ifBlank { null }
            ?: schedFilterCatId
            ?: prefs.getString("priority_cat", null)
            ?: schedCategories().firstOrNull()?.id ?: ""
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var refreshCats: () -> Unit
        val priorityRow = TextView(this).apply {
            text = L.t("★  Make this category the priority")
            textSize = 15f; setTextColor(accent)
            setPaddingRelative(0, dp(14), 0, dp(4))
            setOnClickListener {
                prefs.edit().putString("priority_cat", chosenCatId).apply()
                refreshCats()
            }
        }
        refreshCats = {
            catRow.removeAllViews()
            val priorityId = prefs.getString("priority_cat", null)
            for (c in schedCategories()) {
                val label = if (c.id == priorityId) "★ ${categoryName(c.id)}" else categoryName(c.id)
                catRow.addView(chip(label, chosenCatId == c.id) {
                    chosenCatId = c.id; refreshCats()
                })
            }
            catRow.addView(chip("+ New", false, outline = true) {
                textDialog("New category", "Category name", "") { name ->
                    if (name.isNotBlank()) {
                        val cats = schedCategories()
                        val created = SchedCategory(UUID.randomUUID().toString(), name)
                        cats.add(created); saveSchedCategories(cats)
                        chosenCatId = created.id; refreshCats()
                    }
                }
            })
            priorityRow.visibility =
                if (existing != null && chosenCatId.isNotBlank() &&
                    chosenCatId != prefs.getString("priority_cat", null))
                    View.VISIBLE else View.GONE
        }
        refreshCats()
        box.addView(hScroll(catRow).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) }
        })
        box.addView(priorityRow)
        var chosenSubjectId = existing?.subjectId ?: ""
        val subjBtn = TextView(this).apply {
            textSize = 15f; setTextColor(accent)
            setPaddingRelative(0, dp(14), 0, dp(8))
        }
        fun refreshSubj() {
            val name = subjects().firstOrNull { it.id == chosenSubjectId }?.name
            subjBtn.text = "▤  " + (name?.let { L.iso(it) } ?: L.t("No linked subject"))
        }
        refreshSubj()
        subjBtn.setOnClickListener {
            val subs = subjects()
            val names = listOf(L.t("No linked subject")) + subs.map { it.name }
            AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(L.t("Linked subject"))
                .setItems(names.toTypedArray()) { _, i ->
                    chosenSubjectId = if (i == 0) "" else subs[i - 1].id
                    refreshSubj()
                }.show()
        }
        box.addView(subjBtn)
        lateinit var dialog: AlertDialog
        if (existing != null) {
            box.addView(TextView(this).apply {
                text = L.t("Delete")
                textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#FF5252")); gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), Color.parseColor("#FF5252"))
                }
                setPaddingRelative(dp(12), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
                setOnClickListener {
                    saveSchedule(scheduleItems().filter { it.id != existing.id })
                    dialog.dismiss(); showSchedule()
                }
            })
        }
        dialog = AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(if (existing == null) "Add item" else "Edit item")
            .setView(box)
            .setPositiveButton(L.t("Save")) { _, _ ->
                val t = titleInput.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                val list = scheduleItems()
                if (existing == null) {
                    list.add(ScheduleItem(UUID.randomUUID().toString(), t, cal.timeInMillis, chosenCatId, chosenSubjectId))
                } else {
                    list.firstOrNull { it.id == existing.id }?.let {
                        it.title = t; it.at = cal.timeInMillis; it.categoryId = chosenCatId; it.subjectId = chosenSubjectId
                    }
                }
                saveSchedule(list); showSchedule()
            }
            .setNegativeButton(L.t("Cancel"), null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(card); setStroke(dp(1), cardStroke)
            })
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(textMain)
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            fun refreshSave() {
                val ok = titleInput.text.toString().isNotBlank()
                save.isEnabled = ok
                save.setTextColor(if (ok) accent else textDim)
            }
            refreshSave()
            titleInput.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = refreshSave()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            titleInput.requestFocus()
            dialog.window?.setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        dialog.show()
    }

    private fun formatWhen(at: Long): String =
        SimpleDateFormat("EEE d MMM, h:mm a", L.locale()).format(Date(at))

    private fun remaining(at: Long): String {
        val diff = at - System.currentTimeMillis()
        if (diff <= 0) return L.t("now")
        val mins = diff / 60000
        val days = mins / 1440
        val hours = (mins % 1440) / 60
        val m = mins % 60
        return when {
            days > 0 -> L.t("in ${days}d ${hours}h")
            hours > 0 -> L.t("in ${hours}h ${m}m")
            else -> L.t("in ${max(1, m)}m")
        }
    }

    private data class FileHit(
        val name: String, val sub: String, val uri: Uri,
        val mime: String, val page: Int = -1, val rect: RectF? = null)

    /** One search over everything: notes, files by name, text inside
     *  PDFs (tap opens that exact page with the term marked), text
     *  files, schedule, subjects and apps. File/PDF scanning runs in
     *  the background and fills its section when done. */
    private fun showUnifiedSearch(q: String) {
        val generation = ++searchGeneration
        val col = column()
        col.addView(backTitle("Search") { showTab(0) })
        col.addView(hint("\u201C" + q + "\u201D"))
        fun snippet(text: String): String =
            text.lines().firstOrNull { it.contains(q, true) }?.trim()
                ?: text.lines().firstOrNull { it.isNotBlank() }?.trim()
                ?: ""
        val notes = standaloneNotes().filter { doc ->
            doc.title.contains(q, true) || doc.body.contains(q, true) ||
            doc.blocks.any { it.text.contains(q, true) } ||
            doc.attachments.any { it.name.contains(q, true) }
        }
        if (notes.isNotEmpty()) {
            col.addView(sectionLabel("Notes"))
            for (doc in notes) col.addView(cardView(
                doc.title.ifEmpty { L.t("Note") },
                snippet(doc.body).ifEmpty {
                    doc.attachments.firstOrNull {
                        it.name.contains(q, true) }?.name ?: "" },
                "✎") { openStandaloneNote(doc.id) })
        }
        col.addView(sectionLabel("Files"))
        val filesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL }
        filesBox.addView(hint(L.t("Searching files and PDFs…")))
        col.addView(filesBox)
        val items = scheduleItems().filter { it.title.contains(q, true) }
        if (items.isNotEmpty()) {
            col.addView(sectionLabel("Schedule"))
            for (item in items) col.addView(cardView(item.title,
                formatWhen(item.at), "◷") { showSchedule() })
        }
        val subs = subjects().filter { it.name.contains(q, true) }
        if (subs.isNotEmpty()) {
            col.addView(sectionLabel("Files"))
            for (sub in subs) col.addView(cardView(sub.name, "", "▤") {
                openSubjectRoot(sub)
            })
        }
        val foundApps = apps.filter { it.label.contains(q, true) }
        if (foundApps.isNotEmpty()) {
            col.addView(sectionLabel("Apps"))
            for (app in foundApps.take(20)) col.addView(cardView(
                app.label, "", "▦") { launchApp(app.pkg) })
        }
        showOverlay(scroll(col)) { showTab(0) }
        Thread {
            val hits = searchFilesAndPdfs(q)
            runOnUiThread {
                if (generation != searchGeneration) return@runOnUiThread
                filesBox.removeAllViews()
                if (hits.isEmpty()) {
                    filesBox.addView(hint(L.t("No results")))
                    if (notes.isEmpty() && items.isEmpty() &&
                        subs.isEmpty() && foundApps.isEmpty())
                        filesBox.addView(chip("⌂ " + L.t("Home"), true) {
                            showTab(0) })
                }
                for (hit in hits) filesBox.addView(cardView(
                    hit.name, hit.sub,
                    if (hit.page >= 0) "⌕" else "▤") {
                    val back: () -> Unit = { showUnifiedSearch(q) }
                    when {
                        hit.mime == "application/pdf" ||
                            hit.name.endsWith(".pdf", true) ->
                            openPdf(hit.uri, back, hit.page, hit.rect)
                        hit.mime.startsWith("image/") ->
                            openImage(hit.uri, hit.name, back)
                        hit.mime.startsWith("video/") ->
                            openVideo(hit.uri, hit.name, back)
                        else -> openExternal(hit.uri, hit.mime)
                    }
                })
            }
        }.start()
    }

    private fun searchFilesAndPdfs(q: String): List<FileHit> {
        data class Cand(val name: String, val uri: Uri, val mime: String,
                        val size: Long)
        val cands = LinkedHashMap<String, Cand>()
        fun addCand(name: String, uri: Uri, mime: String, size: Long = -1) {
            val clean = if (name.isBlank() || name == "Shared file" ||
                name == "Shared_file" || name == "shared-file")
                displayName(uri) else name
            if (cands.size < 1000)
                cands.putIfAbsent(uri.toString(), Cand(clean, uri, mime, size))
        }
        // Linked subject folders, recursively (all files, not only
        // viewer-supported ones, so names/text files are findable).
        fun walk(treeUri: Uri, docId: String, depth: Int) {
            if (depth > 6 || cands.size >= 1000) return
            val childrenUri = DocumentsContract
                .buildChildDocumentsUriUsingTree(treeUri, docId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE)
            try {
                contentResolver.query(childrenUri, cols, null, null, null)
                    ?.use { c ->
                        while (c.moveToNext()) {
                            val id = c.getString(0) ?: continue
                            val name = c.getString(1) ?: continue
                            val mime = c.getString(2) ?: ""
                            if (mime == DocumentsContract.Document
                                    .MIME_TYPE_DIR) {
                                walk(treeUri, id, depth + 1)
                            } else {
                                addCand(name, DocumentsContract
                                    .buildDocumentUriUsingTree(treeUri, id),
                                    mime, if (c.isNull(3)) -1 else c.getLong(3))
                            }
                        }
                    }
            } catch (e: Exception) { /* folder grant gone: skip */ }
        }
        for (sub in subjects()) {
            try {
                val tree = Uri.parse(sub.treeUri)
                walk(tree, DocumentsContract.getTreeDocumentId(tree), 0)
            } catch (e: Exception) {}
        }
        // Recent files and note attachments are searchable even when
        // they are not inside a linked folder.
        for (e in libraryEntries()) {
            val uri = Uri.parse(e.uri)
            addCand(e.name, uri, contentResolver.getType(uri)
                ?: if (e.kind == "pdf") "application/pdf"
                   else "text/plain")
        }
        for (doc in standaloneNotes()) for (att in doc.attachments)
            addCand(att.name, Uri.parse(att.uri), att.mime)

        val hits = mutableListOf<FileHit>()
        var pdfsScanned = 0
        for (cand in cands.values) {
            if (hits.size >= 60) break
            val isPdf = cand.mime == "application/pdf" ||
                cand.name.endsWith(".pdf", true)
            if (cand.name.contains(q, true))
                hits.add(FileHit(cand.name,
                    if (isPdf) "PDF" else cand.mime, cand.uri, cand.mime))
            if (isPdf && pdfsScanned < 40 &&
                (cand.size < 0 || cand.size < 60_000_000)) {
                pdfsScanned++
                val runs = synchronized(pdfTextCache) {
                    pdfTextCache[cand.uri.toString()]
                } ?: try {
                    contentResolver.openInputStream(cand.uri)?.use {
                        PdfText.extract(it.readBytes())
                    } ?: emptyList()
                } catch (e: Exception) { emptyList() }
                synchronized(pdfTextCache) {
                    if (pdfTextCache.size > 20) pdfTextCache.clear()
                    pdfTextCache[cand.uri.toString()] = runs
                }
                var perFile = 0
                for (run in runs) {
                    if (perFile >= 3 || hits.size >= 60) break
                    if (run.text.contains(q, true)) {
                        hits.add(FileHit(cand.name,
                            L.t("Page") + " ${run.page + 1} · " +
                                run.text.trim().take(90),
                            cand.uri, "application/pdf", run.page,
                            RectF(run.left, run.top, run.right, run.bottom)))
                        perFile++
                    }
                }
            } else if ((cand.mime.startsWith("text/") ||
                    cand.name.endsWith(".md", true) ||
                    cand.name.endsWith(".txt", true)) &&
                (cand.size < 0 || cand.size < 2_000_000)) {
                try {
                    val text = contentResolver.openInputStream(cand.uri)
                        ?.use { String(it.readBytes(), Charsets.UTF_8) }
                        ?: ""
                    val line = text.lines().firstOrNull {
                        it.contains(q, true) }
                    if (line != null) hits.add(FileHit(cand.name,
                        line.trim().take(90), cand.uri, cand.mime))
                } catch (e: Exception) {}
            }
        }
        return hits.distinctBy { it.name.lowercase() + "|" + it.page + "|" + it.sub }
    }

    // ---------- Training (MCQ file) ----------
    // File format (text, or best-effort from a PDF text layer):
    //   Q: question (also Question:, Q1./Q1)/Q 1., numbered
    //     1./1)/1-/glued 1.What, sequential + 2 choices ahead)
    //   A) ...  B) ...  C) ...  D) ...  in order, any case,
    //     also (a) a) a. A: forms, A-E
    //   * B (also *B, Answer:a, Ans-a, Correct:a, (a) alone,
    //     Answer: <choice text>, legacy /* B)
    //   E: explanation (also accepted: Explain:/Explanation:)
    // JSON arrays are also accepted. If some Q: blocks cannot be read
    // (missing options/answer), the session says "Read X of Y
    // questions" instead of silently dropping them.
    private data class Mcq(val q: String, val options: List<String>,
                           val answer: Int, val explanation: String = "",
                           val number: Int = 0,
                           val section: String? = null)

    private data class McqParse(val questions: List<Mcq>, val expected: Int,
                                val markers: Int = 0,
                                val firstBadLine: String? = null,
                                val essaySkipped: Int = 0)

    private fun parseMcq(text: String): McqParse {
        val out = mutableListOf<Mcq>()
        val seen = HashSet<String>()
        var duplicates = 0
        var seqNumber = 0
        fun add(q: String, options: List<String>, answer: Int,
                explanation: String, number: Int = 0,
                section: String? = null) {
            val cleanQ = q.trim()
            val cleanOpts = options.map { it.trim() }
            // answer -1 = no key in file: still a usable question.
            if (cleanQ.isEmpty() || cleanOpts.size < 2 ||
                (answer != -1 && answer !in cleanOpts.indices)) return
            val key = (cleanQ + "|" + cleanOpts.joinToString("|"))
                .lowercase().replace(Regex("\\s+"), " ")
            if (seen.add(key))
                out.add(Mcq(cleanQ, cleanOpts, answer, explanation.trim(),
                    if (number > 0) number else ++seqNumber, section))
            else duplicates++
        }
        val trimmed = text.trim()
        if (trimmed.startsWith("[")) {
            try {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val opts = mutableListOf<String>()
                    val oa = o.optJSONArray("options") ?: JSONArray()
                    for (j in 0 until oa.length()) opts.add(oa.optString(j))
                    val ansRaw = o.opt("answer")
                    val ans = when (ansRaw) {
                        is Number -> ansRaw.toInt()
                        is String -> ansRaw.trim().uppercase()
                            .firstOrNull()?.let { it - 'A' } ?: -1
                        else -> -1
                    }
                    add(o.optString("question"), opts, ans,
                        o.optString("explanation"))
                }
                return McqParse(out, arr.length() - duplicates, arr.length())
            } catch (e: Exception) { /* fall through to text */ }
        }
        // Best effort for PDF text where markers share a line.
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            .replace(Regex("(?m)(\\S)[ \\t]+(?=(?:Q:|Question:|E:|Explain:|Explanation:|Answer\\s*[-:]|Ans\\s*[-:]|Correct\\s*[-:]|/\\*|\\*[ \\t]*[A-Ea-e]\\b))"), "$1\n")
            .replace(Regex("(?m)(\\S)[ \\t]{2,}(?=(?:[A-Ea-e][).:]|\\([A-Ea-e]\\))\\s)"), "$1\n")
            // Compilation layout: ○ A) ... ○ B) ... on one line.
            .replace(Regex("(?m)(\\S)[ \\t]+(?=[○•◦][ \\t]*\\(?[A-Ea-e][).:])"), "$1\n")
            // PDF extraction can split a number: "1 1- ..." = 11-
            .replace(Regex("(?m)^(\\d) (\\d)-"), "$1$2-")
        val lines = normalized.lines()
        // Question: Q:/Question:/س: , Q1./Q1)/Q 1./Q1: , numbered
        // 1./1)/1- and glued 1.What (letter right after the dot).
        val qRe = Regex("^(?:Q|Question|س)(?:\\s*(\\d{1,4}))?\\s*[:).]\\s*(.*)$",
            RegexOption.IGNORE_CASE)
        val numRe = Regex("^(\\d{1,4})(?:[).]\\s+|-(?=[ \\t])\\s*|[).](?=[A-Za-z\\u0600-\\u06FF]))(.+)$")
        // Choices A-E, any case, in order: A) (A) A. A: a) (a) a.
        val optRe = Regex("^[○•◦]?\\s*(?:\\(([A-Ea-e])\\)|([A-Ea-e])\\s*[).:])\\s*(.+)$")
        val headingRe = Regex("^(Multiple Choice(?: Questions)?|T\\s?rue\\s*(?:/|or)\\s*False(?: Questions)?|Essay\\s*/\\s*Code Questions)(\\s*\\(\\d+\\))?$", RegexOption.IGNORE_CASE)
        val skipHeadingRe = Regex("^(Choose the correct answer|Choose between False and True|Answer the [Ff]ollowing [Qq]uestions|Exercises\\s*[—-]\\s*book pp?\\..*|Question\\s*\\(\\d+\\):.*|Overview in Data Structures|Contents|Sources)$", RegexOption.IGNORE_CASE)
        val tagOnlyRe = Regex("^(?:Data Structures\\s+)?(?:Final|Mid|Summer|Practical Exam)(\\s+\\d{4}(/\\d{4})?)?$|^(Book|Sheet|Quiz)$", RegexOption.IGNORE_CASE)
        val tagTailRe = Regex("\\s+(?:(?:Data Structures\\s+)?(?:Final|Mid|Summer|Practical Exam)(\\s+\\d{4}(/\\d{4})?)?|Book|Sheet|Quiz)\\s*$", RegexOption.IGNORE_CASE)
        val compilation = text.contains('○') || text.contains('◦')
        // Keys: *B, * B, /* B, Answer:a, Ans-a, Ans:a, Correct:a,
        // (a) alone on its line.
        val markRe = Regex("^(?:/\\*|\\*|Answer|Ans|Correct(?: answer)?)\\s*[-:]?\\s*\\(?([A-Ea-e])\\)?(?:\\b.*)?$",
            RegexOption.IGNORE_CASE)
        val parenKeyRe = Regex("^\\(([A-Ea-e])\\)\\s*$")
        // Key as the choice text itself: Answer: <exact option text>
        val textKeyRe = Regex("^(?:Answer|Ans|Correct(?: answer)?)\\s*[-:]\\s*(.+)$",
            RegexOption.IGNORE_CASE)
        val eRe = Regex("^(?:E|Explanation|Explain|الشرح)\\s*:\\s*(.*)$",
            RegexOption.IGNORE_CASE)
        // Safety: a numbered line is a question only if at least two
        // choice lines follow before the next numbered/Q line, so
        // numbered steps inside a stem or explanation stay text.
        fun numberedOk(idx: Int): Boolean {
            var choices = 0
            for (j in idx + 1 until lines.size) {
                val l = lines[j].trim()
                if (l.isEmpty()) continue
                if (numRe.containsMatchIn(l) || qRe.containsMatchIn(l))
                    break
                if (optRe.containsMatchIn(l)) {
                    choices++
                    if (choices >= 2) return true
                }
            }
            return false
        }
        var q: String? = null
        var opts = linkedMapOf<Char, String>()
        var ansLetter: Char? = null
        var ansText: String? = null
        var explanation = ""
        var field = ""
        var lastOpt: Char? = null
        var expected = 0
        var markers = 0
        var firstBadLine: String? = null
        var qStartLine: String? = null
        var nextNumber: Int? = null // sequential numbered questions
        var essaySkipped = 0
        var qNumbered = false
        var qNumber = 0
        var started = false
        var section: String? = null // choices / essay
        var currentHeading: String? = null
        var qHeading: String? = null
        fun flush() {
            val letters = opts.keys.sorted()
            var ans = ansLetter?.let { letters.indexOf(it) } ?: -1
            if (ans < 0 && ansText != null) {
                val want = ansText!!.trim().lowercase()
                    .replace(Regex("\\s+"), " ").trim('.', ')')
                ans = letters.indexOfFirst {
                    (opts[it] ?: "").trim().lowercase()
                        .replace(Regex("\\s+"), " ").trim('.', ')') == want
                }
            }
            if (q != null) {
                var cleanQ = q!!.trim()
                while (tagTailRe.containsMatchIn(cleanQ))
                    cleanQ = tagTailRe.replace(cleanQ, "").trim()
                if (letters.size >= 2) {
                    expected++
                    add(cleanQ, letters.map { opts[it] ?: "" }, ans,
                        explanation, qNumber, qHeading)
                } else if (qNumbered) essaySkipped++
                else if (firstBadLine == null) firstBadLine = qStartLine
            }
            q = null; qStartLine = null; qNumbered = false; qNumber = 0
            qHeading = null
            opts = linkedMapOf()
            ansLetter = null; ansText = null
            explanation = ""; field = ""; lastOpt = null
        }
        fun append(cont: String) {
            when (field) {
                "q" -> q = (q ?: "") + "\n" + cont
                "e" -> explanation += (if (explanation.isEmpty()) "" else "\n") + cont
                "opt" -> lastOpt?.let { opts[it] = (opts[it] ?: "") + " " + cont }
            }
        }
        for ((idx, raw) in lines.withIndex()) {
            if (raw.isBlank()) continue
            val indented = raw.startsWith("  ") || raw.startsWith("\t")
            val line = raw.trim()
            val qm = if (indented) null else qRe.find(line)
            val em = if (indented) null else eRe.find(line)
            val mm = if (indented) null else
                (markRe.find(line) ?: parenKeyRe.find(line))
            val tm = if (indented || mm != null) null else textKeyRe.find(line)
            val om = if (indented) null else optRe.find(line)
            val nm = if (indented) null else numRe.find(line)
            val num = nm?.groupValues?.get(1)?.toIntOrNull()
            val dashNumbered = Regex("^\\d{1,4}\\s*-\\s").containsMatchIn(line)
            val sequential = nextNumber == null || num == nextNumber ||
                (compilation && dashNumbered && nextNumber != null &&
                    num != null && num > nextNumber!!) ||
                (num == 1 && (ansLetter != null || opts.size >= 2 ||
                    section != null))
            val numbered = nm != null && num != null && sequential &&
                (q == null || ansLetter != null || ansText != null ||
                    opts.size >= 2 || qNumbered) &&
                (numberedOk(idx) ||
                    (compilation && dashNumbered &&
                        (started || section != null)))
            val heading = headingRe.find(line)
            when {
                heading != null -> { flush()
                    currentHeading = heading.groupValues[1]
                        .replace(Regex("\\s+"), " ").trim()
                    section = if (heading.groupValues[1]
                        .startsWith("Essay", true)) "essay" else "choices"
                    nextNumber = 1; started = true; field = "" }
                skipHeadingRe.containsMatchIn(line) -> {
                    flush(); field = "" }
                tagOnlyRe.containsMatchIn(line) && q != null -> Unit
                compilation && !started && q == null &&
                    !numbered && qm == null -> Unit // preamble
                qm != null -> { flush(); markers++; started = true
                    qHeading = currentHeading
                    qNumbered = false
                    qNumber = qm.groupValues[1].toIntOrNull() ?: 0
                    q = qm.groupValues[2]
                    qm.groupValues[1].toIntOrNull()?.let { nextNumber = it + 1 }
                    qStartLine = line; field = "q" }
                numbered -> { flush(); markers++; started = true
                    qHeading = currentHeading
                    qNumbered = true; qNumber = num!!
                    nextNumber = num + 1
                    q = nm!!.groupValues[2].trim()
                    qStartLine = line; field = "q" }
                em != null && q != null -> {
                    explanation = em.groupValues[1]; field = "e"
                }
                mm != null && q != null -> {
                    ansLetter = mm.groupValues[1].uppercase()[0]; field = ""
                }
                tm != null && q != null -> {
                    ansText = tm.groupValues[1]; field = ""
                }
                om != null && q != null -> {
                    val letter = (om.groupValues[1].ifEmpty {
                        om.groupValues[2] }).uppercase()[0]
                    var body = om.groupValues[3].trim()
                    if (body.length > 1 &&
                        (body.endsWith("/*") || body.endsWith(" *"))) {
                        ansLetter = letter
                        body = body.removeSuffix("/*").removeSuffix("*").trim()
                    }
                    if (body.startsWith("* ")) {
                        ansLetter = letter; body = body.substring(2).trim()
                    }
                    // Any order in file (A,C,B,D from columns);
                    // display sorts A,B,C,D in flush().
                    if (opts.containsKey(letter))
                        opts[letter] = opts[letter] + " " + body
                    else opts[letter] = body
                    lastOpt = letter; field = "opt"
                }
                q != null -> append(line)
                firstBadLine == null -> firstBadLine = line
            }
        }
        flush()
        return McqParse(out, expected - duplicates, markers, firstBadLine,
            essaySkipped)
    }

    /** Rebuild reading lines from PDF text runs (best effort). */
    private fun pdfRunsToText(runs: List<PdfText.Run>): String {
        val sb = StringBuilder()
        for ((_, pageRuns) in runs.groupBy { it.page }.toSortedMap()) {
            val sorted = pageRuns.sortedWith(
                compareBy({ it.top }, { it.left }))
            var lineTop: Float? = null
            val line = mutableListOf<PdfText.Run>()
            fun flushLine() {
                if (line.isNotEmpty()) {
                    sb.append(line.sortedBy { it.left }
                        .joinToString(" ") { it.text.trim() }).append('\n')
                    line.clear()
                }
            }
            for (run in sorted) {
                val top = lineTop
                if (top == null || kotlin.math.abs(run.top - top) > 0.008f) {
                    flushLine(); lineTop = run.top
                }
                line.add(run)
            }
            flushLine()
        }
        return sb.toString()
    }


    // ---------- Unified library (one list: PDFs + drills) ----------
    private data class LibraryEntry(val uri: String, val name: String,
                                    val kind: String, val at: Long,
                                    val solved: Int = -1,
                                    val total: Int = -1)

    /** The library store is the existing mcq_library array, expanded
     *  in place - no second array. Each item: name, path (drill copy
     *  in filesDir/mcq) or uri (PDF, never copied), kind drill/pdf,
     *  lastOpened, progress {solved,total}. Old items (name+path
     *  only) still read; PDFs already in recent_files fold in once
     *  as kind=pdf rows so nothing already opened is lost. */
    private fun libraryEntries(): List<LibraryEntry> {
        val byUri = LinkedHashMap<String, LibraryEntry>()
        fun add(uri: String, name: String, kind: String, at: Long,
                solved: Int = -1, total: Int = -1) {
            if (uri.isBlank()) return
            val k = if (kind == "pdf" || name.endsWith(".pdf", true))
                "pdf" else "drill"
            val old = byUri[uri]
            if (old == null || at >= old.at)
                byUri[uri] = LibraryEntry(uri,
                    name.ifBlank { old?.name ?: "Shared file" }, k,
                    maxOf(at, old?.at ?: 0L),
                    if (solved >= 0) solved else old?.solved ?: -1,
                    if (total >= 0) total else old?.total ?: -1)
        }
        try {
            val lib = JSONArray(prefs.getString("mcq_library", "[]")
                ?: "[]")
            for (j in 0 until lib.length()) {
                val item = lib.optJSONObject(j) ?: continue
                val path = item.optString("path", "")
                val uri = item.optString("uri", "").ifBlank {
                    if (path.isNotBlank())
                        Uri.fromFile(java.io.File(path)).toString()
                    else "" }
                if (path.isNotBlank() &&
                    !java.io.File(path).exists()) continue
                val prog = item.optJSONObject("progress")
                add(uri, item.optString("name", "questions"),
                    item.optString("kind", "drill"),
                    item.optLong("lastOpened", 0L),
                    prog?.optInt("solved", -1) ?: -1,
                    prog?.optInt("total", -1) ?: -1)
            }
        } catch (e: Exception) {}
        try {
            val arr = JSONArray(prefs.getString("recent_files", "[]")
                ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(o.optString("uri"), o.optString("name"), "pdf",
                    o.optLong("at", 0L))
            }
        } catch (e: Exception) {}
        return byUri.values.sortedByDescending { it.at }.take(200)
    }

    private fun saveLibrary(entries: List<LibraryEntry>) {
        val out = JSONArray()
        for (e in entries.take(200)) {
            val o = JSONObject().put("name", e.name)
                .put("kind", e.kind).put("lastOpened", e.at)
            val f = try { java.io.File(Uri.parse(e.uri).path ?: "") }
                    catch (ex: Exception) { null }
            if (e.kind == "drill" && f != null &&
                f.path.startsWith(
                    java.io.File(filesDir, "mcq").path))
                o.put("path", f.path)
            else o.put("uri", e.uri)
            if (e.total > 0) o.put("progress", JSONObject()
                .put("solved", maxOf(e.solved, 0))
                .put("total", e.total))
            out.put(o)
        }
        prefs.edit().putString("mcq_library", out.toString()).apply()
    }

    private fun touchLibrary(uri: Uri, name: String, kind: String) {
        val entries = libraryEntries().toMutableList()
        val old = entries.firstOrNull { it.uri == uri.toString() }
        entries.removeAll { it.uri == uri.toString() }
        entries.add(0, LibraryEntry(uri.toString(), name,
            if (kind == "pdf" || name.endsWith(".pdf", true)) "pdf"
            else "drill", System.currentTimeMillis(),
            old?.solved ?: -1, old?.total ?: -1))
        saveLibrary(entries)
    }

    private fun updateLibraryProgress(uri: String, solved: Int,
                                      total: Int) {
        val entries = libraryEntries().toMutableList()
        val i = entries.indexOfFirst { it.uri == uri }
        if (i < 0) return
        entries[i] = entries[i].copy(solved = solved, total = total)
        saveLibrary(entries)
    }

    private fun mcqProgressKey(uri: String): String =
        "mcq_progress_" + uri.hashCode().toUInt().toString(16) +
            "_" + uri.length

    /** Answered/total for a library row, or null when never solved. */
    private fun mcqProgressSummary(uri: String): Pair<Int, Int>? {
        val entry = libraryEntries().firstOrNull { it.uri == uri }
        if (entry != null && entry.total > 0 && entry.solved > 0)
            return entry.solved to entry.total
        return try {
            val raw = prefs.getString(mcqProgressKey(uri), null)
                ?: return null
            val o = JSONObject(raw)
            val total = o.optInt("total", 0)
            val answered = o.optJSONArray("answers")?.length() ?: 0
            if (total <= 0 || answered == 0) null
            else answered to total
        } catch (e: Exception) { null }
    }

    private fun relativeOpened(at: Long): String {
        if (at <= 0L) return L.t("Earlier")
        val dayMs = 86_400_000L
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val today = cal.timeInMillis
        return when {
            at >= today -> L.t("Today")
            at >= today - dayMs -> L.t("Yesterday")
            else -> {
                val days = ((today - at) / dayMs + 1).toInt()
                if (L.ar) "من $days أيام" else "$days days ago"
            }
        }
    }

    private fun showLibrary() {
        val col = column()
        col.addView(backTitle("Library") { showTab(currentTab) })
        val entries = libraryEntries()
        if (entries.isEmpty()) {
            col.addView(hint("No files yet. Open a PDF or a questions file and it will stay here."))
            col.addView(cardView("Open file", "", "▤") {
                pickPdfs(multiple = false) { uris ->
                    uris.firstOrNull()?.let { openPdf(it) } }
            })
            col.addView(cardView("Training",
                "MCQ file, one question at a time", "✓") {
                pickTextFile { uri -> loadMcq(uri) }
            })
        }
        for (e in entries) {
            val uri = Uri.parse(e.uri)
            val missing = backupMissing().any { it.first == e.uri }
            val progress = mcqProgressSummary(e.uri)
            val typeLabel = if (e.kind == "pdf") "PDF"
                else L.t("Questions")
            val sub = buildString {
                append(typeLabel).append(" · ")
                    .append(relativeOpened(e.at))
                if (progress != null) append(" · ").append(
                    if (L.ar) "${progress.first} من ${progress.second} محلول"
                    else "${progress.first} of ${progress.second} solved")
                if (missing) append(" · ").append(L.t("not in backup"))
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardGradient()
                setPaddingRelative(dp(16), dp(14), dp(12), dp(14))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
                    .apply { bottomMargin = dp(12) }
                setOnClickListener {
                    if (missing) relinkMissing(e.uri, e.name)
                    else if (e.kind == "pdf")
                        openPdf(uri, backTo = { showLibrary() })
                    else loadMcq(uri)
                }
            }
            row.addView(iconChip(if (e.kind == "pdf") "▤" else "✓"))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = L.iso(e.name); textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textMain); maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            texts.addView(TextView(this).apply {
                text = sub; textSize = 13f; setTextColor(textDim)
                setPaddingRelative(0, dp(3), 0, 0); maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(texts,
                LinearLayout.LayoutParams(0, WRAP, 1f))
            // Visible Open beside Solve: the row tap alone did not
            // say it opens the file.
            row.addView(chip("Open", false, outline = true) {
                if (missing) relinkMissing(e.uri, e.name)
                else if (e.kind == "pdf")
                    openPdf(uri, backTo = { showLibrary() })
                else loadMcq(uri)
            })
            row.addView(chip(L.t("Solve"), true) {
                if (missing) relinkMissing(e.uri, e.name)
                else loadMcq(uri)
            })
            col.addView(row)
        }
        showOverlay(scroll(col)) { showTab(currentTab) }
    }

    private fun loadMcq(uri: Uri, autoResume: Boolean = false) {
        takePersistable(uri)
        toast("Loading…")
        Thread {
            var isPdf = false
            var textChars = 0
            var expected = 0
            var markers = 0
            var firstBad: String? = null
            var essaySkipped = 0
            var sourceName = "questions"
            var error: String? = null
            var effectiveUri = uri
            val qs = try {
                try {
                    contentResolver.query(uri, arrayOf(
                        android.provider.OpenableColumns.DISPLAY_NAME),
                        null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0)
                            ?.takeIf { it.isNotBlank() }
                            ?.let { sourceName = it }
                    }
                } catch (e: Exception) { }
                if (sourceName == "questions")
                    uri.lastPathSegment?.substringAfterLast('/')
                        ?.takeIf { it.isNotBlank() }
                        ?.let { sourceName = it }
                val bytes = contentResolver.openInputStream(uri)?.use {
                    it.readBytes() } ?: ByteArray(0)
                val looksPdf = bytes.size > 4 &&
                    String(bytes, 0, 4, Charsets.ISO_8859_1) == "%PDF"
                // Drill files are copied into filesDir/mcq (as
                // before) so the library row keeps working; PDFs
                // are never copied, only their URI is registered.
                if (!looksPdf && bytes.isNotEmpty()) {
                    try {
                        val dir = java.io.File(filesDir, "mcq")
                            .apply { mkdirs() }
                        val already =
                            uri.path?.startsWith(dir.path) == true
                        if (!already) {
                            val id = bytes.contentHashCode().toString()
                            val safe = sourceName.replace(
                                Regex("[^A-Za-z0-9._-]"), "_")
                            val f = java.io.File(dir, "$id-$safe")
                            if (!f.exists()) f.writeBytes(bytes)
                            effectiveUri = Uri.fromFile(f)
                        }
                    } catch (e: Exception) { }
                }
                isPdf = bytes.size > 4 &&
                    String(bytes, 0, 4, Charsets.ISO_8859_1) == "%PDF"
                val text = if (isPdf) {
                    val runs = PdfText.extract(bytes)
                    textChars = runs.sumOf { it.text.length }
                    pdfRunsToText(runs)
                } else String(bytes, Charsets.UTF_8)
                if (!isPdf) textChars = text.length
                val parsed = parseMcq(text)
                expected = parsed.expected
                markers = parsed.markers
                firstBad = parsed.firstBadLine
                essaySkipped = parsed.essaySkipped
                parsed.questions
            } catch (e: Exception) {
                error = e.javaClass.simpleName; emptyList()
            }
            runOnUiThread {
                if (qs.isNotEmpty()) {
                    touchLibrary(effectiveUri, sourceName,
                        if (isPdf) "pdf" else "drill")
                    showTraining(qs, expected, essaySkipped, sourceName, effectiveUri.toString(), autoResume)
                } else {
                    // Say why, not one toast for every case.
                    val reason = when {
                        error != null -> "Could not read the file ($error)"
                        isPdf && textChars < 20 ->
                            "The file is images, there is no text"
                        markers == 0 ->
                            "No question markers (Q: / Question:) found"
                        else -> "Questions were seen but none could " +
                            "be read (options missing)"
                    }
                    val details = buildString {
                        appendLine("File type: " +
                            if (isPdf) "PDF" else "Text")
                        if (isPdf) appendLine(
                            "Text layer characters: $textChars")
                        appendLine("Question markers seen: $markers")
                        appendLine("Questions parsed: ${qs.size}")
                        appendLine("First unparseable line: " +
                            (firstBad?.take(120) ?: "—"))
                        append("Reason: $reason")
                    }
                    val dlg = AlertDialog.Builder(this,
                        R.style.OrbitDialog)
                        .setTitle("No questions found")
                        .setMessage(details)
                        .setPositiveButton("Copy details") { _, _ ->
                            val cm = getSystemService(
                                android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    "mcq-details", details))
                            toast(L.t("Copied"))
                        }
                        .setNegativeButton("OK", null)
                        .show()
                    dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                        ?.setTextColor(textMain)
                    dlg.getButton(AlertDialog.BUTTON_NEGATIVE)
                        ?.setTextColor(textMain)
                }
            }
        }.start()
    }

    private fun mcqKey(mcq: Mcq): String =
        (mcq.q + "|" + mcq.options.joinToString("|"))
            .lowercase().replace(Regex("\\s+"), " ").hashCode().toString()

    private fun showTraining(questions: List<Mcq>,
                             expected: Int = questions.size,
                             essaySkipped: Int = 0,
                             sourceName: String = "questions",
                             sourceUri: String = "",
                             autoResume: Boolean = false) {
        val noKey = questions.none { it.answer >= 0 }
        var index = 0
        val answers = mutableMapOf<Int, Int>()
        // Session persistence: progress is saved per file content, so
        // leaving the app and reopening the same file resumes at the
        // same question with the same answers/score/flags.
        // Progress: mcq_progress_<key> keyed by file URI. Each
        // answered question stores index + short hash of its text +
        // choice, written on every tap. If the file was edited and
        // questions shifted, only hash-mismatched answers drop.
        val progressKey = mcqProgressKey(sourceUri)
        // v0.5.33 content-keyed session for this same file.
        val legacySessionKey = "mcq_session_" +
            questions.joinToString("|") { mcqKey(it) }
                .hashCode().toString()
        var finished = false
        fun questionHash(mcq: Mcq): String =
            mcq.q.lowercase().replace(Regex("\\s+"), " ").trim()
                .hashCode().toUInt().toString(16).take(8)
        val flagged = questions.indices.filter {
            prefs.getStringSet("mcq_flagged", emptySet())
                ?.contains(mcqKey(questions[it])) == true
        }.toMutableSet()
        var showExplain = false
        fun saveAll() {
            try {
                val arr = org.json.JSONArray()
                for ((i, choice) in answers.toSortedMap())
                    arr.put(org.json.JSONObject().put("i", i)
                        .put("h", questionHash(questions[i]))
                        .put("c", choice))
                val o = org.json.JSONObject()
                    .put("index", index).put("finished", finished)
                    .put("total", questions.size)
                    .put("updated", System.currentTimeMillis())
                    .put("answers", arr)
                    .put("flagged",
                        org.json.JSONArray(flagged.toList()))
                prefs.edit().putString(progressKey, o.toString())
                    .putString("mcq_last", org.json.JSONObject()
                        .put("uri", sourceUri).put("source", sourceName)
                        .put("index", index)
                        .put("answered", answers.size)
                        .put("total", questions.size)
                        .put("finished", finished).toString())
                    .apply()
                updateLibraryProgress(sourceUri, answers.size,
                    questions.size)
            } catch (e: Exception) { }
        }
        fun restoreSession(): Boolean {
            // New format first; fall back to the v0.5.33 content-keyed
            // session so existing progress on the phone survives.
            var raw = prefs.getString(progressKey, null)
            var legacy = false
            if (raw == null) {
                raw = prefs.getString(legacySessionKey, null)
                legacy = raw != null
            }
            if (raw == null) return false
            return try {
                val o = org.json.JSONObject(raw)
                index = o.optInt("index", 0)
                    .coerceIn(0, questions.size)
                finished = o.optBoolean("finished", false)
                if (finished) index = questions.size
                answers.clear()
                if (legacy) {
                    val a = o.optJSONObject("answers")
                    if (a != null) {
                        val keys = a.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val i = k.toIntOrNull() ?: continue
                            if (i in questions.indices)
                                answers[i] = a.optInt(k)
                        }
                    }
                } else {
                    val a = o.optJSONArray("answers")
                    if (a != null) for (j in 0 until a.length()) {
                        val e = a.optJSONObject(j) ?: continue
                        val i = e.optInt("i", -1)
                        if (i !in questions.indices) continue
                        if (e.optString("h") !=
                            questionHash(questions[i])) continue
                        val c = e.optInt("c", -1)
                        if (c in questions[i].options.indices)
                            answers[i] = c
                    }
                }
                val f = o.optJSONArray("flagged")
                if (f != null) for (j in 0 until f.length()) {
                    val i = f.optInt(j, -1)
                    if (i in questions.indices) flagged.add(i)
                }
                index > 0 || answers.isNotEmpty() || finished
            } catch (e: Exception) { false }
        }
        lateinit var render: () -> Unit
        fun score(): Int = answers.count { (i, choice) ->
            i !in flagged && choice == questions[i].answer }
        fun counted(): Int = questions.indices.count {
            it !in flagged && answers.containsKey(it) }
        fun exportAnswers() {
            val now = Date()
            val stamp = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US)
                .format(now)
            val base = sourceName.substringBeforeLast('.', sourceName)
            val fileName = "Orbit answers - $base - $stamp.txt"
            val body = buildString {
                appendLine("Orbit answers")
                appendLine("Source: $sourceName")
                appendLine("Date: " + SimpleDateFormat(
                    "yyyy-MM-dd HH:mm", Locale.US).format(now))
                appendLine("Solved: ${answers.size}/${questions.size}")
                if (noKey) appendLine("الملف مفيهوش مفتاح إجابات")
                var lastSection: String? = null
                questions.forEachIndexed { i, mcq ->
                    appendLine()
                    // Numbering restarts per section in compilation
                    // files, so name the section before its first
                    // question or "1." would repeat with no context.
                    if (mcq.section != null &&
                        mcq.section != lastSection) {
                        appendLine(mcq.section)
                        lastSection = mcq.section
                    }
                    var stem = mcq.q.replace(Regex("\\s+"), " ").trim()
                    if (stem.length > 100) stem = stem.take(99) + "…"
                    appendLine("${mcq.number}. $stem")
                    val choice = answers[i]
                    if (choice == null)
                        appendLine("Answer: — (not answered)")
                    else appendLine("Answer: ${'A' + choice}) " +
                        mcq.options[choice].replace(
                            Regex("\\s+"), " ").trim())
                }
                appendLine()
                appendLine("Essay questions: $essaySkipped, " +
                    "not part of this export")
            }
            try {
                val dir = java.io.File(filesDir, "shared")
                    .apply { mkdirs() }
                val f = java.io.File(dir, fileName)
                f.writeText(body, Charsets.UTF_8)
                val uri = Uri.parse("content://app.orbit.shared/" +
                    Uri.encode(f.name))
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, fileName)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, fileName))
            } catch (e: Exception) {
                toast("Could not export answers")
            }
        }
        render = {
            finished = index >= questions.size
            saveAll()
            val col = column()
            col.addView(backTitle("Training") { showTab(1) })
            if (noKey) col.addView(warningBanner(
                "الملف مفيهوش مفتاح إجابات"))
            if (essaySkipped > 0) col.addView(hint(
                "${questions.size} questions with choices, " +
                    "$essaySkipped essay skipped"))
            if (expected > questions.size)
                col.addView(hint(L.t(
                    "Read ${questions.size} of $expected questions")))
            if (index >= questions.size) {
                val keyed = questions.indices.count {
                    questions[it].answer >= 0 && it !in flagged }
                col.addView(title(L.t("Done")))
                col.addView(hint("Answered ${answers.size} / " +
                    "${questions.size}"))
                if (keyed > 0) {
                    col.addView(title(L.t("Score") +
                        "  ${score()} / $keyed"))
                    val wrong = questions.indices.filter { i ->
                        questions[i].answer >= 0 && i !in flagged &&
                            answers[i] != null &&
                            answers[i] != questions[i].answer }
                    if (wrong.isNotEmpty()) {
                        col.addView(sectionLabel("Wrong answers"))
                        wrong.forEach { i ->
                            val mcq = questions[i]
                            col.addView(hint("${mcq.number}. Yours: " +
                                "${'A' + answers[i]!!}) " +
                                "${mcq.options[answers[i]!!]} · " +
                                "Correct: ${'A' + mcq.answer}) " +
                                mcq.options[mcq.answer]))
                        }
                    }
                }
                if (noKey) col.addView(cardView("Export answers",
                    "Share a txt file with your answers", "⇪") {
                    exportAnswers()
                })
                if (flagged.isNotEmpty())
                    col.addView(hint(L.t("Flagged - not counted") +
                        ": ${flagged.size}"))
                col.addView(cardView("Training",
                    "MCQ file, one question at a time", "↻") {
                    index = 0; answers.clear(); showExplain = false; render()
                })
                col.addView(cardView("Done", "", "✓") { showTab(1) })
            } else {
                val mcq = questions[index]
                val chosen = answers[index]
                val topRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                topRow.addView(hint("${index + 1} / ${questions.size}"))
                topRow.addView(chip(L.t("Finish"), false,
                    outline = true) {
                    index = questions.size; showExplain = false; render()
                })
                col.addView(topRow)
                col.addView(TextView(this).apply {
                    text = mcq.q; textSize = 19f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(textMain)
                    setPaddingRelative(0, dp(10), 0, dp(14))
                })
                mcq.options.forEachIndexed { i, opt ->
                    val optCard = cardView("${'A' + i})  $opt", "", null,
                        chevron = false) {
                        answers[index] = i; showExplain = false; render()
                    }
                    if (chosen != null && mcq.answer < 0 && i == chosen) {
                        optCard.background = GradientDrawable().apply {
                            cornerRadius = dp(18).toFloat()
                            setColor(blend(card, accent, 0.35f))
                            setStroke(dp(1), accent)
                        }
                    }
                    if (chosen != null && mcq.answer >= 0 &&
                        (i == mcq.answer || i == chosen)) {
                        val good = i == mcq.answer
                        optCard.background = GradientDrawable().apply {
                            cornerRadius = dp(18).toFloat()
                            setColor(blend(card, if (good)
                                Color.rgb(46, 160, 67) else
                                Color.rgb(200, 60, 60), 0.35f))
                            setStroke(dp(1), if (good)
                                Color.rgb(46, 160, 67) else
                                Color.rgb(200, 60, 60))
                        }
                    }
                    col.addView(optCard)
                }
                val navRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                if (index > 0) navRow.addView(chip(
                    "‹ " + L.t("Previous"), false, outline = true) {
                    index--; showExplain = false; render()
                })
                navRow.addView(chip(L.t("Next") + " ›", true) {
                    index++; showExplain = false; render()
                })
                col.addView(navRow)
                if (chosen != null) {
                    val good = chosen == mcq.answer
                    if (mcq.answer >= 0) col.addView(TextView(this).apply {
                        text = L.t(if (good) "Correct" else "Wrong")
                        textSize = 20f; typeface = Typeface.DEFAULT_BOLD
                        setTextColor(if (good) Color.rgb(46, 160, 67)
                            else Color.rgb(220, 80, 80))
                        setPaddingRelative(0, dp(8), 0, dp(10))
                    })
                    if (index in flagged)
                        col.addView(hint(L.t("Flagged - not counted")))
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    if (mcq.explanation.isNotBlank())
                        row.addView(chip(L.t("Explain"), showExplain) {
                            showExplain = !showExplain; render()
                        })
                    if (mcq.answer >= 0 && index !in flagged)
                        row.addView(chip(L.t("This answer is correct"),
                            false, outline = true) {
                            flagged.add(index)
                            val saved = (prefs.getStringSet(
                                "mcq_flagged", emptySet()) ?: emptySet())
                                .toMutableSet()
                            saved.add(mcqKey(mcq))
                            prefs.edit().putStringSet("mcq_flagged", saved)
                                .apply()
                            render()
                        })
                    col.addView(row)
                    if (showExplain && mcq.explanation.isNotBlank())
                        col.addView(TextView(this).apply {
                            text = mcq.explanation; textSize = 15f
                            setTextColor(textMain)
                            background = rounded(card, dp(16))
                            setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
                            layoutParams = LinearLayout.LayoutParams(
                                MATCH, WRAP).apply { topMargin = dp(12) }
                        })
                }
            }
            showOverlay(scroll(col)) { showTab(1) }
        }
        // Peek saved progress (hash-checked) for the sheet labels.
        val peekIndex = index; val peekFinished = finished
        val hasSaved = restoreSession()
        val savedAnswered = answers.size
        val savedIndex = index
        index = peekIndex; finished = peekFinished; answers.clear()
        if (hasSaved && !autoResume) {
            val dlg = AlertDialog.Builder(this, R.style.OrbitDialog)
                .setTitle(L.iso(sourceName))
                .setMessage(if (L.ar)
                    "كمّل — $savedAnswered من ${questions.size} محلول"
                    else "Continue — $savedAnswered of " +
                        "${questions.size} solved")
                .setPositiveButton(L.t("Continue")) { _, _ ->
                    restoreSession(); render()
                }
                .setNegativeButton(L.t("Start over")) { _, _ ->
                    // Clears this file only: new progress, the
                    // legacy v0.5.33 session (else the sheet
                    // returns until a question is answered), and
                    // this file's flagged questions - both the
                    // in-session set and their mcq_flagged keys.
                    val savedFlagged = (prefs.getStringSet(
                        "mcq_flagged", emptySet()) ?: emptySet())
                        .toMutableSet()
                    questions.forEach { savedFlagged.remove(mcqKey(it)) }
                    prefs.edit().remove(progressKey)
                        .remove(legacySessionKey)
                        .putStringSet("mcq_flagged", savedFlagged)
                        .apply()
                    flagged.clear()
                    index = 0; answers.clear(); finished = false
                    showExplain = false; render()
                }
                .setCancelable(false)
                .show()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(textMain)
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE)
                ?.setTextColor(textMain)
        } else {
            if (autoResume) restoreSession()
            render()
        }
    }

    // ---------- Tools ----------

    private fun toolsScreen(): View {
        val col = column()
        col.addView(title("Tools"))
        col.addView(sectionLabel("Customize"))
        col.addView(cardView("Appearance", "Background and accent colors", "◐") { showAppearance() })
        col.addView(cardView("Home layout", "Reorder or hide home sections", "▦") { showHomeLayout() })
        col.addView(sectionLabel("PDF tools"))
        col.addView(cardView("Open PDF", "View, highlight, add or delete pages", "▤") {
            pickPdfs(multiple = false) { uris -> uris.firstOrNull()?.let { openPdf(it) } }
        })
        col.addView(cardView("Images to PDF", "Pick images, get one PDF", "▧") {
            pickImages { uris -> if (uris.isNotEmpty()) exportImagesToPdf(uris) }
        })
        col.addView(cardView("Merge PDFs",
            "Pick PDFs in order · text stays searchable", "⧉") {
            confirmMerge {
                pickPdfs(multiple = true) { uris -> if (uris.isNotEmpty()) exportMergedPdfs(uris) }
            }
        })
        col.addView(sectionLabel("Notes"))
        col.addView(cardView("Notes", "Solution sheets: questions, steps, matrices", "✎") {
            showNotesList()
        })
        col.addView(sectionLabel("Calculator"))
        col.addView(cardView("Calculator", "Normal and matrix calculator", "∑") {
            showCalculatorTool()
        })
        col.addView(sectionLabel("Library"))
        val libCount = libraryEntries().size
        col.addView(cardView("Library",
            if (L.ar) "$libCount ملف · افتح أو حل أي واحد"
            else "$libCount files · open or solve any of them",
            "▤") { showLibrary() })
        col.addView(sectionLabel("Training"))
        col.addView(cardView("Training",
            "MCQ file, one question at a time", "✓") {
            pickTextFile { uri -> loadMcq(uri) }
        })
        col.addView(sectionLabel("Code"))
        col.addView(cardView("HTML editor", "Write HTML, preview below", "⌨") {
            showCodeFiles("html")
        })
        col.addView(cardView("C++ editor", "Write and save C++ files", "⌨") {
            showCodeFiles("cpp")
        })
        col.addView(sectionLabel("Language"))
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        langRow.addView(chip("English", !L.ar) {
            if (L.ar) { L.set(this, false); recreate() }
        })
        langRow.addView(chip("العربية", L.ar) {
            if (!L.ar) { L.set(this, true); recreate() }
        })
        col.addView(langRow)
        col.addView(sectionLabel("Backup"))
        col.addView(cardView("Export backup",
            "One zip: notes, highlights, places and files", "⇩") {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
                .format(Date())
            startExport("orbit-backup-$stamp.zip", "application/zip",
                "Saving backup…" to "Backup saved") { out ->
                writeBackup(out)
            }
        })
        col.addView(cardView("Import backup",
            "Restore a backup zip, replacing current data", "⇪") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                    "application/zip", "application/octet-stream"))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivityForResult(intent, REQ_BACKUP_IMPORT)
        })
        for ((missingUri, missingName) in backupMissing()) {
            col.addView(cardView(missingName,
                "not in backup · Choose file to relink", "⚠") {
                relinkMissing(missingUri, missingName)
            })
        }
        col.addView(sectionLabel("Coming later"))
        for ((name, desc) in TOOLS) {
            col.addView(cardView(name, desc) {
                toast("$name is coming in a later version")
            })
        }
        val updateSub = "Orbit ${UpdateChecker.currentVersion(this)}" +
            (UpdateChecker.lastResult(this)?.let { " · $it" } ?: "")
        lateinit var updateCard: View
        updateCard = cardView("Check for updates", updateSub, "↻") {
            val texts = (updateCard as LinearLayout).getChildAt(1) as LinearLayout
            val sub = texts.getChildAt(1) as TextView
            sub.text = "Orbit ${UpdateChecker.currentVersion(this)} · " + L.t("Checking…")
            UpdateChecker.checkNow(this) { result ->
                sub.text = "Orbit ${UpdateChecker.currentVersion(this)} · $result"
            }
        }
        col.addView(updateCard)
        return scroll(col)
    }

    private fun toolGrid(): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val shown = listOf(
            "PDF tools" to "Open, highlight, merge",
            "Schedule" to "Your nearest things",
            "My files" to "Your folders",
            "All apps" to "Search everything"
        )
        var i = 0
        while (i < shown.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in 0 until 2) {
                val (name, desc) = shown[i + j]
                val icons = mapOf("PDF tools" to "▤", "Schedule" to "◷",
                    "My files" to "▤", "All apps" to "▦")
                val c = cardView(name, desc, icons[name], chevron = false) {
                    when (name) {
                        "Schedule" -> showSchedule()
                        "My files" -> showTab(2)
                        "All apps" -> showTab(3)
                        else -> showTab(1)
                    }
                }
                c.layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    marginEnd = if (j == 0) dp(6) else 0
                    marginStart = if (j == 1) dp(6) else 0
                    bottomMargin = dp(12)
                }
                row.addView(c)
            }
            wrap.addView(row)
            i += 2
        }
        return wrap
    }

    // ---------- Appearance & home layout ----------

    private fun showAppearance() {
        val col = column()
        col.addView(backTitle("Appearance") { showTab(1) })
        col.addView(sectionLabel("Background"))
        val bgPresets = listOf(
            "True black" to "#000000", "Charcoal" to "#121212",
            "Navy" to "#0A1128", "Deep purple" to "#1A0B2E",
            "Forest" to "#0B1F14", "White" to "#FFFFFF")
        col.addView(colorChipRow(bgPresets, bg) { c ->
            prefs.edit().putInt("bg_color", c).apply(); showAppearance()
        })
        col.addView(hexInputRow("Custom background, e.g. #101820") { c ->
            prefs.edit().putInt("bg_color", c).apply(); showAppearance()
        })
        col.addView(sectionLabel("Accent"))
        val accentPresets = listOf(
            "Silver" to "#F8FAFC", "Blue" to "#60A5FA", "Teal" to "#2DD4BF",
            "Green" to "#4ADE80", "Orange" to "#FB923C", "Pink" to "#F472B6",
            "Gold" to "#FACC15")
        col.addView(colorChipRow(accentPresets, accent) { c ->
            prefs.edit().putInt("accent_color", c).apply(); showAppearance()
        })
        col.addView(hexInputRow("Custom accent, e.g. #7C3AED") { c ->
            prefs.edit().putInt("accent_color", c).apply(); showAppearance()
        })
        col.addView(cardView("Reset colors", "Back to white/silver on true black") {
            prefs.edit().remove("bg_color").remove("accent_color").apply()
            showAppearance()
        })
        showOverlay(scroll(col)) { showTab(1) }
    }

    private fun colorChipRow(presets: List<Pair<String, String>>, current: Int,
                             onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((name, hex) in presets) {
            val c = Color.parseColor(hex)
            row.addView(chip(name, c == current) { onPick(c) })
        }
        return hScroll(row)
    }

    private fun hexInputRow(hintText: String, onColor: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, dp(12), 0, 0)
        }
        val input = EditText(this).apply {
            hint = L.t(hintText)
            setHintTextColor(textDim); setTextColor(textMain); textSize = 15f
            background = rounded(card, dp(14))
            setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
        }
        row.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(chip("Apply", false) {
            val raw = input.text.toString().trim()
            val hex = if (raw.startsWith("#")) raw else "#$raw"
            try { onColor(Color.parseColor(hex)) }
            catch (e: Exception) { toast("Enter a hex color like #101820") }
        })
        return row
    }

    private fun showHomeLayout() {
        val col = column()
        col.addView(backTitle("Home layout") { showTab(1) })
        col.addView(hint("Reorder sections with ↑ ↓, or hide ones you don't use. Nothing is fixed."))
        val names = mapOf(
            "nearest" to "Nearest thing card",
            "groups" to "Group filters",
            "apps" to "Daily apps",
            "tools" to "My tools")
        val order = homeSections()
        val hidden = hiddenSections()
        order.forEachIndexed { index, key ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(card, dp(16))
                setPaddingRelative(dp(16), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    bottomMargin = dp(10)
                }
            }
            row.addView(TextView(this).apply {
                text = L.t(names[key] ?: key)
                textSize = 16f; setTextColor(textMain)
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            row.addView(smallBtn("↑") {
                if (index > 0) {
                    val o = homeSections()
                    val t = o[index - 1]; o[index - 1] = o[index]; o[index] = t
                    prefs.edit().putString("home_sections", JSONArray(o).toString()).apply()
                    showHomeLayout()
                }
            })
            row.addView(smallBtn("↓") {
                if (index < order.size - 1) {
                    val o = homeSections()
                    val t = o[index + 1]; o[index + 1] = o[index]; o[index] = t
                    prefs.edit().putString("home_sections", JSONArray(o).toString()).apply()
                    showHomeLayout()
                }
            })
            row.addView(chip(if (key in hidden) "Show" else "Hide", key in hidden) {
                val h = hiddenSections()
                if (key in h) h.remove(key) else h.add(key)
                prefs.edit().putString("home_hidden", JSONArray(h.toList()).toString()).apply()
                showHomeLayout()
            })
            col.addView(row)
        }
        showOverlay(scroll(col)) { showTab(1) }
    }

    // ---------- Study subjects & folders ----------

    private fun subjects(): MutableList<Subject> {
        val arr = JSONArray(prefs.getString("subjects", "[]") ?: "[]")
        val out = mutableListOf<Subject>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Subject(o.getString("id"), o.getString("name"), o.getString("tree")))
        }
        return out
    }

    private fun saveSubjects(list: List<Subject>) {
        val arr = JSONArray()
        for (s in list) arr.put(JSONObject().put("id", s.id).put("name", s.name).put("tree", s.treeUri))
        prefs.edit().putString("subjects", arr.toString()).apply()
    }

    private fun studyScreen(): View {
        val col = column()
        col.addView(title("Files"))
        col.addView(hint("Link each subject to its folder on the phone. Files open inside Orbit: PDF, images and video. Word/PowerPoint open in your file viewer app."))
        val list = subjects()
        if (list.isEmpty()) col.addView(hint("No subjects yet."))
        for (s in list) {
            val v = cardView(s.name, "Tap to open its folder · long-press to rename or remove", "📚") {
                openSubjectRoot(s)
            }
            v.setOnLongClickListener { subjectMenu(s); true }
            col.addView(v)
        }
        col.addView(cardView("+ Add subject", "Name it, then pick its folder", "＋") {
            textDialog("Add subject", "Subject name", "") { name ->
                pendingSubjectName = name.ifBlank { null }
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                startActivityForResult(intent, REQ_TREE)
            }
        })
        val legacy = (prefs.getString("study", "") ?: "").split("\n").filter { it.isNotBlank() }
        if (legacy.isNotEmpty()) {
            col.addView(sectionLabel("Old study list"))
            for (item in legacy) col.addView(cardView(item, "From v0.1") {})
        }
        return scroll(col)
    }

    private fun subjectMenu(s: Subject) {
        AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(s.name)
            .setItems(arrayOf(L.t("Rename"), L.t("Remove subject"))) { _, which ->
                if (which == 0) {
                    textDialog("Rename subject", "Subject name", s.name) { name ->
                        if (name.isNotBlank()) {
                            val list = subjects()
                            list.firstOrNull { it.id == s.id }?.name = name
                            saveSubjects(list); showTab(2)
                        }
                    }
                } else {
                    saveSubjects(subjects().filter { it.id != s.id }); showTab(2)
                }
            }.show()
    }

    private fun openSubjectRoot(s: Subject) {
        val rootId = DocumentsContract.getTreeDocumentId(Uri.parse(s.treeUri))
        openSubject(s, listOf(Crumb(rootId, s.name)))
    }

    /** Folder browsing with a breadcrumb stack: tap any level to jump
     *  there, "Back to subject" from any depth, system back pops one
     *  level only. Opening a file remembers this list + scroll. */
    private fun openSubject(s: Subject, stack: List<Crumb>, restoreScroll: Int = 0) {
        val treeUri = Uri.parse(s.treeUri)
        val docId = stack.last().docId
        val col = column()
        col.addView(backTitle(stack.last().name) {
            if (stack.size > 1) openSubject(s, stack.dropLast(1)) else showTab(2)
        })
        // Breadcrumb: Subject / Subfolder / ...
        val crumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stack.forEachIndexed { i, crumb ->
            if (i > 0) crumbs.addView(TextView(this).apply {
                text = if (L.ar) "‹" else "›"; textSize = 14f; setTextColor(textDim)
                setPaddingRelative(dp(2), dp(6), dp(2), dp(6))
            })
            crumbs.addView(chip(crumb.name, i == stack.lastIndex) {
                if (i != stack.lastIndex) openSubject(s, stack.take(i + 1))
            })
        }
        col.addView(hScroll(crumbs).apply {
            setPaddingRelative(0, 0, dp(16), dp(10))
        })
        if (stack.size > 1) {
            col.addView(chip("⌂  " + L.t("Back to subject"), false) {
                openSubject(s, stack.take(1))
            })
        }
        val files = listFolder(treeUri, docId)
        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, dp(10), 0, dp(12))
        }
        headRow.addView(TextView(this).apply {
            text = if (files.isEmpty()) L.t("No supported files here")
                   else L.t("${files.size} file" + if (files.size == 1) "" else "s")
            textSize = 13f; setTextColor(textDim)
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        headRow.addView(chip("↻ Refresh", false) { openSubject(s, stack, restoreScroll) })
        col.addView(headRow)
        if (files.isEmpty()) col.addView(hint("Supported: PDF, Word, PowerPoint, images, video."))
        lateinit var sv: ScrollView
        for (f in files) col.addView(fileCard(treeUri, f) {
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, f.docId)
            val backHere = { openSubject(s, stack, sv.scrollY) }
            when {
                f.isDir -> openSubject(s, stack + Crumb(f.docId, f.name))
                isPdf(f) -> openPdf(uri, backHere)
                isImage(f) -> openImage(uri, f.name, backHere)
                isVideo(f) -> openVideo(uri, f.name, backHere)
                else -> openExternal(uri, f.mime)
            }
        })
        sv = scroll(col)
        if (restoreScroll > 0) sv.post { sv.scrollTo(0, restoreScroll) }
        showOverlay(sv) {
            if (stack.size > 1) openSubject(s, stack.dropLast(1)) else showTab(2)
        }
    }


    private fun formatSize(bytes: Long): String = when {
        bytes < 0 -> ""
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    }

    private fun typeBadge(f: DocFile): Pair<String, Int> = when {
        f.isDir -> "📁" to Color.parseColor("#FACC15")
        isPdf(f) -> "PDF" to Color.parseColor("#F87171")
        isImage(f) -> "IMG" to Color.parseColor("#4ADE80")
        isVideo(f) -> "▶" to Color.parseColor("#60A5FA")
        ext(f) in setOf("doc", "docx") -> "DOC" to Color.parseColor("#60A5FA")
        ext(f) in setOf("ppt", "pptx") -> "PPT" to Color.parseColor("#FB923C")
        else -> "FILE" to textDim
    }

    /** File card with a real thumbnail: PDF first page, image, or video
     *  frame, loaded off the UI thread and cached; office files and
     *  folders get a colored type badge. */
    private fun fileCard(treeUri: Uri, f: DocFile, onClick: () -> Unit): View {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, f.docId)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardGradient()
            setPaddingRelative(dp(12), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }
            setOnClickListener { onClick() }
        }
        val (badgeText, badgeColor) = typeBadge(f)
        val thumbFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(blend(card, badgeColor, 0.16f))
                setStroke(dp(1), cardStroke)
            }
            clipToOutline = true
        }
        thumbFrame.addView(TextView(this).apply {
            text = when {
                f.isDir -> "📁"
                badgeText == "DOC" -> "W"
                badgeText == "PPT" -> "P"
                badgeText == "PDF" -> "PDF"
                badgeText == "▶" -> "▶"
                else -> "▦"
            }
            textSize = if (badgeText == "PDF") 15f else 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(blend(textDim, badgeColor, 0.55f))
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(dp(64), dp(80)))
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            tag = uri.toString()
        }
        thumbFrame.addView(thumb, FrameLayout.LayoutParams(dp(64), dp(80)))
        val badge = TextView(this).apply {
            text = badgeText; textSize = if (badgeText.length > 2) 10f else 16f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(if (luminance(badgeColor) > 150) Color.BLACK else Color.WHITE)
            background = rounded(badgeColor, dp(7))
            setPaddingRelative(dp(6), dp(2), dp(6), dp(2))
        }
        thumbFrame.addView(badge, FrameLayout.LayoutParams(WRAP, WRAP,
            Gravity.BOTTOM or Gravity.START).apply { marginStart = dp(5); bottomMargin = dp(5) })
        row.addView(thumbFrame)
        if (!f.isDir && (isPdf(f) || isImage(f) || isVideo(f))) {
            loadThumbnail(uri, f, thumb)
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(14), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = f.name; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        val kind = when {
            f.isDir -> "Folder"
            isPdf(f) -> "PDF · opens in Orbit"
            isImage(f) -> "Image · opens in Orbit"
            isVideo(f) -> "Video · plays in Orbit"
            else -> "Opens in your file viewer"
        }
        texts.addView(TextView(this).apply {
            text = L.t(kind) + if (f.size >= 0 && !f.isDir) "  ·  " + formatSize(f.size) else ""
            textSize = 13f; setTextColor(textDim); setPaddingRelative(0, dp(4), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(TextView(this).apply {
            text = if (L.ar) "‹" else "›"; textSize = 20f; setTextColor(textDim)
        })
        return row
    }

    private fun loadThumbnail(uri: Uri, f: DocFile, into: ImageView) {
        val key = uri.toString()
        thumbCache[key]?.let { into.setImageBitmap(it); return }
        thumbExecutor.execute {
            val cacheFile = java.io.File(filesDir, "thumbs/" +
                (key + "|" + f.modified + "|" + f.size).hashCode().toUInt().toString(16) + ".png")
            var bmp: Bitmap? = if (cacheFile.exists())
                BitmapFactory.decodeFile(cacheFile.path) else null
            if (bmp == null) {
                bmp = try {
                    when {
                        isPdf(f) -> pdfThumbnail(uri)
                        isImage(f) -> decodeSampled(uri, 256)
                        isVideo(f) -> videoThumbnail(uri)
                        else -> null
                    }
                } catch (e: Exception) { null }
                if (bmp != null) try {
                    cacheFile.parentFile?.mkdirs()
                    java.io.FileOutputStream(cacheFile).use {
                        bmp.compress(Bitmap.CompressFormat.PNG, 90, it)
                    }
                } catch (e: Exception) {}
            }
            if (bmp != null) {
                synchronized(thumbCache) {
                    if (thumbCache.size > 80) thumbCache.clear()
                    thumbCache[key] = bmp
                }
                runOnUiThread { if (into.tag == key) into.setImageBitmap(bmp) }
            }
        }
    }

    private fun pdfThumbnail(uri: Uri): Bitmap? {
        val fd = contentResolver.openFileDescriptor(uri, "r") ?: return null
        try {
            val renderer = PdfRenderer(fd)
            try {
                if (renderer.pageCount == 0) return null
                val page = renderer.openPage(0)
                val w = 200
                val h = max(1, (w.toFloat() * page.height / page.width).toInt())
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                return bmp
            } finally { renderer.close() }
        } finally { fd.close() }
    }

    private fun videoThumbnail(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            val frame = retriever.getFrameAtTime(1000000,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime ?: return null
            val scale = 256f / max(frame.width, frame.height)
            if (scale >= 1f) return frame
            val scaled = Bitmap.createScaledBitmap(frame,
                max(1, (frame.width * scale).toInt()),
                max(1, (frame.height * scale).toInt()), true)
            if (scaled !== frame) frame.recycle()
            return scaled
        } finally {
            try { retriever.release() } catch (e: Exception) {}
        }
    }

    private fun listFolder(treeUri: Uri, docId: String): List<DocFile> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val out = mutableListOf<DocFile>()
        try {
            contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    val size = if (c.isNull(3)) -1 else c.getLong(3)
                    val f = DocFile(name, mime, id, isDir, size, if (c.isNull(4)) 0 else c.getLong(4))
                    if (isDir || isSupported(f)) out.add(f)
                }
            }
        } catch (e: Exception) {
            toast("Could not read that folder")
        }
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    private fun ext(f: DocFile) = f.name.substringAfterLast('.', "").lowercase()
    private fun isPdf(f: DocFile) = f.mime == "application/pdf" || ext(f) == "pdf"
    private fun isImage(f: DocFile) = f.mime.startsWith("image/") ||
        ext(f) in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
    private fun isVideo(f: DocFile) = f.mime.startsWith("video/") ||
        ext(f) in setOf("mp4", "mkv", "webm", "mov", "3gp", "avi")
    private fun isSupported(f: DocFile) = isPdf(f) || isImage(f) || isVideo(f) ||
        ext(f) in setOf("doc", "docx", "ppt", "pptx")

    private fun openExternal(uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { startActivity(intent) }
        catch (e: Exception) { toast("No app can open this file") }
    }

    private fun openImage(uri: Uri, name: String, backTo: (() -> Unit)? = null) {
        val back = backTo ?: { showTab(2) }
        val col = column()
        col.addView(viewerTitle(name, back))
        val img = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(card)
        }
        Thread {
            val bmp = decodeSampled(uri, 2048)
            runOnUiThread { if (bmp != null) img.setImageBitmap(bmp) else toast("Could not load image") }
        }.start()
        var zoom = prefs.getFloat("imgzoom_" + highlightKey(uri), 1f)
            .coerceIn(1f, 4f)
        img.scaleX = zoom; img.scaleY = zoom
        fun applyZoom(z: Float) {
            zoom = z.coerceIn(1f, 4f)
            img.scaleX = zoom; img.scaleY = zoom
            prefs.edit().putFloat("imgzoom_" + highlightKey(uri), zoom)
                .apply()
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(chip("− Zoom", false) { applyZoom(zoom - 0.5f) })
        controls.addView(chip("+ Zoom", false) { applyZoom(zoom + 0.5f) })
        col.addView(controls)
        col.addView(img, LinearLayout.LayoutParams(MATCH, WRAP))
        showOverlay(scroll(col)) { back() }
    }

    private fun openVideo(uri: Uri, name: String, backTo: (() -> Unit)? = null) {
        val back = backTo ?: { showTab(2) }
        val col = column()
        col.addView(viewerTitle(name, back))
        val video = VideoView(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        val stage = FrameLayout(this)
        // Poster from the first frame: never a blank rectangle.
        val poster = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(card)
        }
        Thread {
            try {
                val r = MediaMetadataRetriever()
                r.setDataSource(this, uri)
                val bmp = r.getFrameAtTime(0,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                r.release()
                if (bmp != null) runOnUiThread { poster.setImageBitmap(bmp) }
            } catch (e: Exception) {}
        }.start()
        // Explicit failure state with an external-player escape.
        val errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = rounded(card, dp(16))
            setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
        }
        errorBox.addView(TextView(this).apply {
            text = L.t("This video cannot be played in Orbit " +
                "(unsupported codec or damaged file).")
            textSize = 16f; setTextColor(textMain)
        })
        errorBox.addView(chip(L.t("Open in external player"), true) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "video/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
            } catch (e: Exception) {
                toast("No external player found")
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
                .apply { topMargin = dp(12) }
        })
        var failed = false
        fun showVideoError() {
            if (failed) return
            failed = true
            poster.visibility = View.GONE
            video.visibility = View.GONE
            stage.visibility = View.GONE
            errorBox.visibility = View.VISIBLE
        }
        video.setVideoURI(uri)
        // Own controls: always visible play/pause, progress, time.
        fun toggleVideo() {
            if (video.isPlaying) video.pause()
            else {
                // Restart from the beginning after completion.
                if (video.duration > 0 &&
                    video.currentPosition >= video.duration - 500)
                    video.seekTo(0)
                video.start()
            }
        }
        val playBtn = chip("❚❚", false) { toggleVideo() }
        val seek = SeekBar(this).apply { max = 1000 }
        val timeLabel = TextView(this).apply {
            text = "0:00 / 0:00"; textSize = 13f; setTextColor(textMain)
        }
        fun fmt(ms: Int): String {
            val sec = max(0, ms / 1000)
            return "%d:%02d".format(sec / 60, sec % 60)
        }
        var seeking = false
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser && video.duration > 0)
                    timeLabel.text = fmt(video.duration * p / 1000) +
                        " / " + fmt(video.duration)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { seeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                seeking = false
                if (video.duration > 0)
                    video.seekTo(video.duration * (sb?.progress ?: 0) / 1000)
            }
        })
        val ticker = object : Runnable {
            override fun run() {
                if (video.duration > 0) {
                    if (!seeking) seek.progress =
                        (1000L * video.currentPosition / video.duration).toInt()
                    timeLabel.text = fmt(video.currentPosition) +
                        " / " + fmt(video.duration)
                }
                playBtn.text = if (video.isPlaying) "❚❚" else "▶"
                if (video.isPlaying && video.currentPosition > 0)
                    prefs.edit().putInt("vidpos_" + highlightKey(uri),
                        video.currentPosition).apply()
                video.postDelayed(this, 500)
            }
        }
        video.setOnPreparedListener { mp ->
            mp.setOnInfoListener { _, what, _ ->
                if (what == android.media.MediaPlayer
                        .MEDIA_INFO_VIDEO_RENDERING_START)
                    poster.visibility = View.GONE
                false
            }
            val resumeAt = prefs.getInt(
                "vidpos_" + highlightKey(uri), 0)
            if (resumeAt > 3000 && video.duration > 0 &&
                resumeAt < video.duration - 3000) video.seekTo(resumeAt)
            mp.start()
            video.post(ticker)
            // Watchdog: prepared but never actually plays = codec fail.
            video.postDelayed({
                if (!failed && video.duration > 0 &&
                    video.currentPosition == 0 && !video.isPlaying)
                    showVideoError()
            }, 6000)
        }
        video.setOnErrorListener { _, _, _ ->
            showVideoError()
            true
        }
        video.setOnClickListener { toggleVideo() }
        stage.addView(video, FrameLayout.LayoutParams(MATCH, dp(280)))
        stage.addView(poster, FrameLayout.LayoutParams(MATCH, dp(280)))
        col.addView(stage, LinearLayout.LayoutParams(MATCH, dp(280)))
        col.addView(errorBox, LinearLayout.LayoutParams(MATCH, WRAP)
            .apply { topMargin = dp(12) })
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        controls.addView(playBtn)
        controls.addView(seek, LinearLayout.LayoutParams(0, WRAP, 1f))
        controls.addView(timeLabel)
        col.addView(controls)
        col.addView(hint("Tap the video or the button to play/pause."))
        showOverlay(scroll(col)) { video.stopPlayback(); back() }
    }

    private fun decodeSampled(uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (e: Exception) { null }
    }

    // ---------- PDF viewer & tools ----------

    private fun openPdf(uri: Uri, backTo: (() -> Unit)? = null,
                        targetPage: Int = -1, targetRect: RectF? = null) {
        closePdf()
        try {
            pdfFd = contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalStateException("no fd")
            pdfRenderer = PdfRenderer(pdfFd!!)
        } catch (e: Exception) {
            toast("Could not open this PDF"); closePdf(); return
        }
        pdfUri = uri
        viewerReturn = backTo
        pdfRuns = null
        pdfSearchRect = targetRect
        pdfSearchPage = targetPage
        pdfRestorePlace = targetPage < 0
        val placeKey = "place_" + highlightKey(uri)
        pdfResumeZoom = prefs.getFloat(placeKey + "_z", 1f)
        pdfResumeCx = prefs.getFloat(placeKey + "_x", 0.5f)
        pdfResumeCy = prefs.getFloat(placeKey + "_y", 0.5f)
        pdfPage = (if (targetPage >= 0) targetPage
            else prefs.getInt("resume_" + highlightKey(uri), 0))
            .coerceIn(0, (pdfRenderer?.pageCount ?: 1) - 1)
        highlightMode = false; annotationMode = "none"
        pdfTitle = displayName(uri)
        try {
            contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) { /* best effort */ }
        touchLibrary(uri, pdfTitle, "pdf")
        highlights = loadHighlights(uri)
        pdfTexts = loadPdfTexts(uri)
        annotationFileUri = null
        loadAnnotationsFile(uri)
        // Prefetch search text in the background so the first search
        // returns immediately instead of waiting on extraction.
        val searchUri = uri
        Thread {
            val runs = try {
                contentResolver.openInputStream(searchUri)?.use {
                    PdfText.extract(it.readBytes())
                } ?: emptyList()
            } catch (e: Exception) { emptyList() }
            if (pdfUri == searchUri) pdfRuns = runs
        }.start()
        showPdfViewer()
    }

    private fun savePdfPlace() {
        val uri = pdfUri ?: return
        val hv = highlightView ?: return
        val (cx, cy) = hv.centerNorm()
        val key = "place_" + highlightKey(uri)
        prefs.edit().putInt("resume_" + highlightKey(uri), pdfPage)
            .putFloat(key + "_z", hv.currentZoom())
            .putFloat(key + "_x", cx).putFloat(key + "_y", cy).apply()
    }

    private fun closePdf() {
        savePdfPlace()
        noteSheet?.let { content.removeView(it) }; noteSheet = null
        highlightView?.clearPage()
        synchronized(pdfLock) {
            try { pdfRenderer?.close() } catch (e: Exception) {}
            try { pdfFd?.close() } catch (e: Exception) {}
            pdfRenderer = null; pdfFd = null; pdfUri = null
        }
        pdfBitmap?.recycle(); pdfBitmap = null
        pdfPrevBitmap?.recycle(); pdfPrevBitmap = null
        pdfNextBitmap?.recycle(); pdfNextBitmap = null
        regionBitmap?.recycle(); regionBitmap = null
        highlightView = null; pdfPageLabel = null
    }

    private fun toolButton(icon: String, label: String, selected: Boolean,
                           weight: Float = 1f,
                           onClick: () -> Unit): TextView = TextView(this).apply {
        text = if (label.isEmpty()) icon else "$icon\n${L.t(label)}"
        textSize = if (label.isEmpty()) 16f else 10f
        gravity = Gravity.CENTER
        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        setSingleLine(false)
        includeFontPadding = false
        setLineSpacing(0f, 1.2f)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setTextColor(if (selected) textMain else textMain)
        background = rounded(if (selected) blend(bg, accent, 0.18f) else card, dp(12))
        setPaddingRelative(dp(4), dp(8), dp(4), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, WRAP, weight).apply {
            marginStart = dp(3); marginEnd = dp(3)
        }
        setOnClickListener { onClick() }
    }

    private fun closePdfToFiles() {
        val back = viewerReturn
        viewerReturn = null
        exitPdfFullscreen()
        closePdf()
        if (back != null) back() else showTab(currentTab)
    }

    private fun exitPdfFullscreen() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    /** In-document search: extract text once (background), list matches
     *  with page numbers, tap jumps to the page with the term marked. */
    private fun showPdfSearch() {
        val uri = pdfUri ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(20), dp(12), dp(20), dp(4))
        }
        val input = EditText(this).apply {
            setText(prefs.getString("pdf_search_query", ""))
            hint = L.t("Search in document")
            setSingleLine(true)
            setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(16))
            setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        }
        val status = TextView(this).apply {
            textSize = 13f; setTextColor(textDim)
            setPaddingRelative(0, dp(10), 0, dp(6))
        }
        val list = ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(8)
        }
        box.addView(input); box.addView(status)
        box.addView(list, LinearLayout.LayoutParams(MATCH, dp(380)))
        lateinit var dialog: AlertDialog
        fun runSearch() {
            val q = input.text.toString().trim()
            if (q.isEmpty()) return
            prefs.edit().putString("pdf_search_query", q).apply()
            status.text = L.t("Searching…")
            Thread {
                val runs = pdfRuns ?: try {
                    contentResolver.openInputStream(uri)?.use {
                        PdfText.extract(it.readBytes())
                    } ?: emptyList()
                } catch (e: Exception) { emptyList() }
                pdfRuns = runs
                val hits = runs.filter { it.text.contains(q, ignoreCase = true) }
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    status.text = when {
                        runs.sumOf { it.text.length } < 20 -> L.t("This file has no text layer")
                        hits.isEmpty() -> L.t("No results")
                        else -> "${hits.size}"
                    }
                    list.adapter = object : BaseAdapter() {
                        override fun getCount() = hits.size
                        override fun getItem(i: Int) = hits[i]
                        override fun getItemId(i: Int) = i.toLong()
                        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
                            val hit = hits[i]
                            val row = LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.VERTICAL
                                background = cardGradient()
                                setPaddingRelative(dp(14), dp(10), dp(14), dp(10))
                            }
                            row.addView(TextView(this@MainActivity).apply {
                                text = L.t("Page") + " ${hit.page + 1}"
                                textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                                setTextColor(accent)
                            })
                            row.addView(TextView(this@MainActivity).apply {
                                text = hit.text.trim()
                                textSize = 14f; setTextColor(textMain)
                                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                            })
                            return row
                        }
                    }
                    list.setOnItemClickListener { _, _, i, _ ->
                        val hit = hits[i]
                        pdfSearchPage = hit.page
                        pdfSearchRect = RectF(hit.left, hit.top, hit.right, hit.bottom)
                        dialog.dismiss()
                        gotoPage(hit.page)
                        highlightView?.invalidate()
                    }
                }
            }.start()
        }
        dialog = AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(L.t("Search in document"))
            .setView(box)
            .setPositiveButton(L.t("Search")) { _, _ -> }
            .setNegativeButton(L.t("Close"), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { runSearch() }
            input.requestFocus()
            if (input.text.isNotBlank()) runSearch()
        }
        dialog.show()
    }

    private fun showPdfViewer() {
        pdfRenderer ?: return
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPaddingRelative(dp(14), dp(14), dp(14), dp(10))
        }
        // Top bar: back, title, page indicator, prev/next.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, 0, 0, dp(10))
        }
        top.addView(TextView(this).apply {
            text = if (L.ar) "›" else "‹"; textSize = 30f; setTextColor(accent)
            setPaddingRelative(0, 0, dp(12), 0)
            setOnClickListener { closePdfToFiles() }
        })
        top.addView(TextView(this).apply {
            text = pdfTitle; textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        pdfPageLabel = TextView(this).apply {
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            gravity = Gravity.CENTER
            background = rounded(card, dp(12))
            setPaddingRelative(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) }
            contentDescription = L.t("Go to page")
            setOnClickListener { showGoToPage() }
        }
        top.addView(pdfPageLabel)
        top.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            contentDescription = L.t("Search")
            background = rounded(card, dp(12))
            setPadding(dp(9), dp(9), dp(9), dp(9))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) }
            setOnClickListener { showPdfSearch() }
        })
        lateinit var toggleChrome: () -> Unit
        top.addView(chip("⋯", false) {
            val fitLabel = L.t(if (prefs.getBoolean("pdf_fit_width", false))
                "Fit page" else "Fit width")
            val continuous = prefs.getBoolean("pdf_continuous", true)
            val scrollLabel = (if (continuous) "● " else "") +
                L.t("Continuous scroll")
            val night = highlightView?.nightMode == true
            val nightLabel = (if (night) "● " else "") + L.t("Night mode")
            AlertDialog.Builder(this, R.style.OrbitDialog)
                .setItems(arrayOf(
                    "‹  " + L.t("Previous page"),
                    "›  " + L.t("Next page"),
                    "#  " + L.t("Go to page") + "…",
                    "↔  " + fitLabel,
                    "⇅  " + scrollLabel,
                    "☾  " + nightLabel,
                    "⟳  " + L.t("Rotate 90°"),
                    "⛶  " + L.t("Full screen"),
                    "✓  " + L.t("Training"),
                    "✕  " + L.t("Close"))) { _, which ->
                    when (which) {
                        0 -> gotoPage(pdfPage - 1)
                        1 -> gotoPage(pdfPage + 1)
                        2 -> showGoToPage()
                        3 -> {
                            val now = !prefs.getBoolean("pdf_fit_width", false)
                            prefs.edit().putBoolean("pdf_fit_width", now).apply()
                            highlightView?.fitWidth = now
                            highlightView?.invalidate()
                        }
                        4 -> {
                            val now = !prefs.getBoolean("pdf_continuous", true)
                            prefs.edit().putBoolean("pdf_continuous", now).apply()
                            highlightView?.continuous = now
                            if (!now) highlightView?.snapContinuous()
                            highlightView?.invalidate()
                        }
                        5 -> {
                            val now = highlightView?.nightMode != true
                            highlightView?.nightMode = now
                            pdfUri?.let { prefs.edit()
                                .putBoolean("night_" + highlightKey(it), now)
                                .apply() }
                        }
                        6 -> {
                            val hv2 = highlightView
                            if (hv2 != null) {
                                hv2.rotationDeg = (hv2.rotationDeg + 90) % 360
                                hv2.resetTransform()
                                pdfUri?.let { prefs.edit()
                                    .putInt("rot_" + highlightKey(it),
                                        hv2.rotationDeg).apply() }
                            }
                        }
                        7 -> toggleChrome()
                        8 -> pdfUri?.let { loadMcq(it) }
                        9 -> closePdfToFiles()
                    }
                }.show()
        })
        root.addView(top)

        val hv = HighlightView(this)
        hv.fitWidth = prefs.getBoolean("pdf_fit_width", false)
        hv.continuous = prefs.getBoolean("pdf_continuous", true)
        hv.nightMode = pdfUri?.let {
            prefs.getBoolean("night_" + highlightKey(it), false) } ?: false
        hv.rotationDeg = pdfUri?.let {
            prefs.getInt("rot_" + highlightKey(it), 0) } ?: 0
        highlightView = hv
        hv.onSwipePage = { delta -> gotoPage(pdfPage + delta) }
        hv.onContinuousPage = { delta ->
            val renderer = pdfRenderer
            if (renderer == null || pdfPage + delta !in 0 until renderer.pageCount) false
            else { gotoPage(pdfPage + delta, keepTransform = true); true }
        }
        hv.onZoomSettled = { zoom ->
            savePdfPlace()
            tickerHandler.removeCallbacksAndMessages("zoomRender")
            tickerHandler.postAtTime({
                if (pdfRenderer != null) {
                    if (zoom > 1.05f) renderVisibleRegion() else hv.clearRegion()
                }
            }, "zoomRender", android.os.SystemClock.uptimeMillis() + 150)
        }
        hv.onPanSettled = {
            savePdfPlace()
            if (hv.currentZoom() > 1.05f) renderVisibleRegion()
        }
        hv.onEdgeClose = { closePdfToFiles() }
        hv.onTextTap = { nx, ny ->
            textDialog("Add text", "Text", "") { raw ->
                if (raw.isNotBlank()) {
                    pdfTexts.getOrPut(pdfPage) { mutableListOf() }
                        .add(Triple(nx, ny, raw.trim()))
                    savePdfTexts(); hv.invalidate()
                }
            }
        }
        root.addView(hv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Appears right after a selection drag: copy/solve without
        // leaving the reader or reopening menus.
        val selBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPaddingRelative(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        val selLabel = TextView(this).apply {
            textSize = 13f; setTextColor(textMain); gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPaddingRelative(dp(12), 0, dp(12), dp(4))
        }
        selBar.addView(selLabel)
        val selRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        }
        selRow.addView(chip("Copy selection", true) { copyPdfSelection() })
        selRow.addView(chip("Solve selection", false) { solvePdfSelection() })
        selRow.addView(chip("✕", false) {
            selBar.visibility = View.GONE; clearWordSelection(); hv.invalidate()
        })
        selBar.addView(selRow)
        hv.onSelectionChanged = { txt ->
            selLabel.text = txt; selBar.visibility = View.VISIBLE
        }
        hv.onSelectionDone = {
            selBar.visibility = View.VISIBLE
            finalizeWordSelection { txt -> selLabel.text = txt }
        }
        root.addView(selBar)

        // Bottom toolbar: grouped tools only.
        // Edit PDF = text + highlight + selection (+ page ops, export).
        // Draw = pen + marker + eraser.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPaddingRelative(0, dp(10), 0, 0)
        }
        lateinit var editBtn: TextView
        lateinit var drawBtn: TextView
        fun refreshGroupBtns() {
            val editModes = setOf("highlight", "selection", "text")
            val drawModes = setOf("pen", "marker", "eraser")
            for ((btn, modes, icon, label) in listOf(
                    listOf(editBtn, editModes, "✎", "Edit PDF"),
                    listOf(drawBtn, drawModes, "✒", "Draw"))) {
                @Suppress("UNCHECKED_CAST")
                val b = btn as TextView
                @Suppress("UNCHECKED_CAST")
                val sel = annotationMode in (modes as Set<String>)
                b.text = "$icon\n" + L.t(label as String)
                b.setTextColor(if (sel) onAccent else textMain)
                b.background = rounded(if (sel) accent else card, dp(12))
                b.typeface = if (sel) Typeface.DEFAULT_BOLD
                             else Typeface.DEFAULT
            }
        }
        fun setMode(mode: String) {
            annotationMode = if (annotationMode == mode) "none" else mode
            if (annotationMode != "none") hv.snapContinuous()
            highlightMode = annotationMode in
                setOf("highlight", "selection", "pen", "marker")
            refreshGroupBtns()
            if (annotationMode != "none")
                toast(when (annotationMode) {
                    "highlight" -> L.t("Highlight")
                    "selection" -> L.t("Selection")
                    "text" -> L.t("Text")
                    "pen" -> L.t("Pen")
                    "marker" -> L.t("Marker")
                    else -> L.t("Eraser")
                })
        }
        fun mark(mode: String) = if (annotationMode == mode) "● " else ""
        bar.addView(toolButton("✎", "Note", false) { togglePdfNoteSheet() })
        editBtn = toolButton("✎", "Edit PDF", false) {
            AlertDialog.Builder(this, R.style.OrbitDialog)
                .setTitle(L.t("Edit PDF"))
                .setItems(arrayOf(
                    mark("text") + "T  " + L.t("Text"),
                    mark("highlight") + "▬  " + L.t("Highlight"),
                    mark("selection") + "▭  " + L.t("Selection"),
                    "∑  " + L.t("Solve selection"),
                    "⧉  " + L.t("Copy selection"),
                    "↩  " + L.t("Undo"),
                    "＋  " + L.t("New"),
                    "✕  " + L.t("Delete"),
                    "▧  " + L.t("Pics"),
                    "⧉  " + L.t("Merge"),
                    "⤓  " + L.t("Save annotated copy"),
                    "⌫  " + L.t("Clear page annotations")
                )) { _, which ->
                    when (which) {
                        0 -> setMode("text")
                        1 -> setMode("highlight")
                        2 -> setMode("selection")
                        3 -> solvePdfSelection()
                        4 -> copyPdfSelection()
                        5 -> {
                            val strokes = highlights[pdfPage]
                            if (!strokes.isNullOrEmpty()) {
                                strokes.removeAt(strokes.size - 1)
                                saveHighlights(); hv.invalidate()
                            }
                        }
                        6 -> AlertDialog.Builder(this, R.style.OrbitDialog)
                            .setTitle(L.t("Add page after ${pdfPage + 1}"))
                            .setItems(arrayOf(L.t("Blank page"),
                                L.t("Image page"))) { _, w ->
                                if (w == 0) addBlankPage()
                                else pickImages { uris ->
                                    uris.firstOrNull()?.let { addImagePage(it) }
                                }
                            }.show()
                        7 -> deleteCurrentPage()
                        8 -> pickImages { uris ->
                            if (uris.isNotEmpty()) exportImagesToPdf(uris) }
                        9 -> confirmMerge {
                            pickPdfs(multiple = true) { uris ->
                                if (uris.isNotEmpty()) exportMergedPdfs(uris) }
                        }
                        10 -> savePdfCopy()
                        11 -> {
                            highlights.remove(pdfPage)
                            pdfTexts.remove(pdfPage)
                            saveHighlights(); savePdfTexts(); hv.invalidate()
                        }
                    }
                }.show()
        }
        bar.addView(editBtn)
        drawBtn = toolButton("✒", "Draw", false) {
            AlertDialog.Builder(this, R.style.OrbitDialog)
                .setTitle(L.t("Draw"))
                .setItems(arrayOf(
                    mark("pen") + "✎  " + L.t("Pen"),
                    mark("marker") + "▬  " + L.t("Marker"),
                    mark("eraser") + "⌫  " + L.t("Eraser")
                )) { _, which ->
                    setMode(listOf("pen", "marker", "eraser")[which])
                }.show()
        }
        bar.addView(drawBtn)
        bar.addView(toolButton("▦", "Pages", false) { showPageThumbs() })
        bar.addView(toolButton("⌄", "", false, weight = 0.45f) { toggleChrome() })
        root.addView(bar)
        var chromeVisible = true
        toggleChrome = {
            chromeVisible = !chromeVisible
            top.visibility = if (chromeVisible) View.VISIBLE else View.GONE
            bar.visibility = if (chromeVisible) View.VISIBLE else View.GONE
            root.setPaddingRelative(
                if (chromeVisible) dp(14) else 0, if (chromeVisible) dp(14) else 0,
                if (chromeVisible) dp(14) else 0, if (chromeVisible) dp(10) else 0)
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (chromeVisible)
                View.SYSTEM_UI_FLAG_VISIBLE
            else View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            hv.fullscreen = !chromeVisible
            hv.background = if (chromeVisible)
                rounded(blend(bg, if (isLightBg) Color.BLACK else Color.WHITE, 0.04f), dp(16))
            else null
            hv.requestLayout(); root.requestLayout()
            hv.post {
                hv.invalidate()
                if (hv.currentZoom() > 1.05f) renderVisibleRegion()
                else gotoPage(pdfPage)
            }
        }
        hv.onTap = { if (!chromeVisible) toggleChrome() }
        if (!prefs.getBoolean("pdf_hint_seen", false)) {
            root.addView(hint("Pinch or double-tap to zoom · scroll for pages · edits save as a new PDF, original untouched."))
            prefs.edit().putBoolean("pdf_hint_seen", true).apply()
        }

        showOverlay(root) { closePdfToFiles() }
        gotoPage(pdfPage)
        if (pdfRestorePlace && pdfResumeZoom > 1.05f) {
            hv.post {
                hv.restorePlace(pdfResumeZoom, pdfResumeCx, pdfResumeCy)
                renderVisibleRegion()
            }
        }
    }


    /**
     * Sharp zoom without a giant bitmap: render only the visible region
     * of the page at screen resolution via a transform matrix, drawn over
     * the full-page preview. Memory stays constant at any zoom.
     */
    private fun renderVisibleRegion() {
        val renderer = pdfRenderer ?: return
        val hv = highlightView ?: return
        // Region renders in unrotated page space and draws inside
        // the rotated canvas, so sharp zoom works at any rotation:
        // take the visible rect inverse-rotated into page space.
        val disp = hv.visibleNormRect() ?: return
        val norm = hv.visiblePageNormRect() ?: return
        if (norm.width() <= 0f || norm.height() <= 0f) return
        // Bitmap pixels match the screen: at 90/270 the page-space
        // axes swap against the display axes, so swap the bitmap
        // dimensions too or one axis would render soft.
        val dispW = min(1440, max(1, hv.width))
        val dispH = min(2400, max(1,
            (dispW * disp.height() / disp.width()).toInt()))
        val swap = hv.rotationDeg == 90 || hv.rotationDeg == 270
        val bmpW = if (swap) dispH else dispW
        val bmpH = if (swap) dispW else dispH
        synchronized(pdfLock) {
            if (pdfRenderer !== renderer) return
            val page = renderer.openPage(pdfPage)
            val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            val matrix = android.graphics.Matrix()
            // One uniform scale (separate X/Y scales can stretch slightly);
            // the bitmap covers a centered sub-rect of the visible region.
            val visW = norm.width() * page.width
            val visH = norm.height() * page.height
            val scale = max(bmpW / visW, bmpH / visH)
            val coveredW = bmpW / scale / page.width
            val coveredH = bmpH / scale / page.height
            val cx = (norm.left + norm.right) / 2f
            val cy = (norm.top + norm.bottom) / 2f
            val covered = RectF(cx - coveredW / 2f, cy - coveredH / 2f,
                                cx + coveredW / 2f, cy + coveredH / 2f)
            matrix.setScale(scale, scale)
            matrix.postTranslate(-covered.left * page.width * scale,
                                 -covered.top * page.height * scale)
            page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            page.close()
            val old = regionBitmap
            regionBitmap = bmp
            hv.setRegion(bmp, covered)
            if (old != null && old !== bmp) old.recycle()
        }
    }

    /** Type a page number and jump straight there (tap the page
     *  label in the top bar, or ⋯ > Go to page). Out-of-range
     *  numbers clamp to the first/last page. */

    /** Page thumbnails sheet: 3-column grid over the page, tap jumps.
     *  Lazy: only cells near the visible viewport render (plus one
     *  row of buffer), small LRU cache, generation token cancels
     *  pending work on close and cached bitmaps are recycled.
     *  Night mode: thumbnails inverted like the page itself, so the
     *  sheet matches what the reader shows (cleaner on dark). */
    private fun showPageThumbs() {
        val renderer = pdfRenderer ?: return
        val count = renderer.pageCount
        if (count == 0) return
        val gen = ++thumbSheetGen
        val night = highlightView?.nightMode == true
        val invert = if (night) ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))) else null
        val cache = LinkedHashMap<Int, Bitmap>(16, 0.75f, true)
        val cells = ArrayList<ImageView>(count)
        val pending = HashSet<Int>()
        lateinit var overlay: FrameLayout
        fun closeSheet() {
            if (gen == thumbSheetGen) thumbSheetGen++
            // Detach bitmaps from their ImageViews before recycling,
            // so no draw can touch a recycled bitmap.
            for (img in cells) img.setImageDrawable(null)
            content.removeView(overlay)
            synchronized(cache) {
                for (bmp in cache.values) bmp.recycle()
                cache.clear()
            }
        }
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 3
            setPaddingRelative(dp(8), dp(4), dp(8), dp(12))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        scroll.addView(grid, FrameLayout.LayoutParams(MATCH, WRAP))
        fun loadVisible() {
            if (gen != thumbSheetGen) return
            val top = scroll.scrollY - scroll.height / 2
            val bottom = scroll.scrollY + scroll.height + scroll.height / 2
            for (i in 0 until count) {
                val cell = grid.getChildAt(i) ?: continue
                if (cell.bottom < top || cell.top > bottom) continue
                val img = cells[i]
                synchronized(cache) { cache[i]?.let { img.setImageBitmap(it) } }
                if (img.drawable != null) continue
                val fresh = synchronized(pending) { pending.add(i) }
                if (!fresh) continue
                pageThumbExecutor.execute {
                    var bmp: Bitmap? = null
                    try {
                        if (gen == thumbSheetGen) synchronized(pdfLock) {
                            if (pdfRenderer === renderer && gen == thumbSheetGen) {
                                val page = renderer.openPage(i)
                                val rot = highlightView?.rotationDeg ?: 0
                                val odd = rot == 90 || rot == 270
                                val w = 260
                                val h = max(1, (w.toFloat() *
                                    (if (odd) page.width else page.height) /
                                    (if (odd) page.height else page.width)).toInt())
                                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                bmp!!.eraseColor(Color.WHITE)
                                val m = android.graphics.Matrix()
                                when (rot) {
                                    90 -> { val sc = w.toFloat() / page.height
                                        m.setValues(floatArrayOf(0f, -sc,
                                            page.height * sc, sc, 0f, 0f,
                                            0f, 0f, 1f)) }
                                    180 -> { val sc = w.toFloat() / page.width
                                        m.setValues(floatArrayOf(-sc, 0f,
                                            page.width * sc, 0f, -sc,
                                            page.height * sc, 0f, 0f, 1f)) }
                                    270 -> { val sc = w.toFloat() / page.height
                                        m.setValues(floatArrayOf(0f, sc, 0f,
                                            -sc, 0f, page.width * sc,
                                            0f, 0f, 1f)) }
                                    else -> m.setScale(w.toFloat() / page.width,
                                        w.toFloat() / page.width)
                                }
                                page.render(bmp!!, null, m,
                                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                page.close()
                            }
                        }
                    } catch (e: Exception) { bmp?.recycle(); bmp = null }
                    synchronized(pending) { pending.remove(i) }
                    val done = bmp
                    if (done == null) return@execute
                    runOnUiThread {
                        if (gen != thumbSheetGen) { done.recycle(); return@runOnUiThread }
                        synchronized(cache) {
                            cache[i] = done
                            while (cache.size > 30) {
                                val eldest = cache.entries.first()
                                cache.remove(eldest.key)
                                if (eldest.key != i) {
                                    cells[eldest.key].setImageDrawable(null)
                                    eldest.value.recycle()
                                }
                            }
                        }
                        cells[i].setImageBitmap(done)
                    }
                }
            }
        }
        val cellH = dp(168)
        for (i in 0 until count) {
            val current = i == pdfPage
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                colorFilter = invert
                background = rounded(if (night) Color.BLACK else Color.WHITE, dp(6))
                contentDescription = L.t("Pages") + " " + (i + 1)
            }
            cells.add(img)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(dp(6), dp(6), dp(6), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (current) blend(bg, accent, 0.16f) else Color.TRANSPARENT)
                    if (current) setStroke(dp(2), accent)
                }
                addView(img, LinearLayout.LayoutParams(MATCH, cellH))
                addView(TextView(this@MainActivity).apply {
                    text = (i + 1).toString(); textSize = 13f
                    gravity = Gravity.CENTER
                    typeface = if (current) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (current) textMain else textDim)
                    setPaddingRelative(0, dp(4), 0, 0)
                })
                setOnClickListener { closeSheet(); gotoPage(i) }
            }
            grid.addView(cell, android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(i / 3),
                android.widget.GridLayout.spec(i % 3, 1f)).apply {
                width = 0; height = WRAP
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(bg, dp(20))
            setPaddingRelative(dp(10), dp(12), dp(10), dp(6))
            setOnClickListener { }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(8), 0, dp(4), dp(6))
        }
        header.addView(TextView(this).apply {
            text = L.t("Pages") + "  ·  ${pdfPage + 1} / $count"
            textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(TextView(this).apply {
            text = "✕"; textSize = 18f; setTextColor(textDim)
            setPaddingRelative(dp(12), dp(4), dp(8), dp(4))
            setOnClickListener { closeSheet() }
        })
        panel.addView(header)
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            setOnClickListener { closeSheet() }
            addView(panel, FrameLayout.LayoutParams(MATCH,
                (resources.displayMetrics.heightPixels * 0.78f).toInt(),
                Gravity.BOTTOM))
        }
        content.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))
        scroll.viewTreeObserver.addOnScrollChangedListener { loadVisible() }
        scroll.post {
            val row = pdfPage / 3
            val cell = grid.getChildAt(row * 3)
            if (cell != null) scroll.scrollTo(0, max(0, cell.top - dp(8)))
            loadVisible()
        }
    }

    private fun showGoToPage() {
        val renderer = pdfRenderer ?: return
        val count = renderer.pageCount
        if (count <= 1) { toast("This PDF has only one page"); return }
        val input = EditText(this).apply {
            hint = "1 – $count"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            setText((pdfPage + 1).toString())
            setSelection(text.length)
            textSize = 20f; gravity = Gravity.CENTER
            setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(16))
            setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(20), dp(8), dp(20), dp(4))
            addView(input)
        }
        val dlg = AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(L.t("Go to page") + "  ·  ${pdfPage + 1} / $count")
            .setView(box)
            .setPositiveButton(L.t("Go")) { _, _ ->
                val n = input.text.toString().trim().toIntOrNull()
                if (n != null) gotoPage(n - 1)
            }
            .setNegativeButton(L.t("Cancel"), null)
            .show()
        input.setOnEditorActionListener { _, _, _ ->
            val n = input.text.toString().trim().toIntOrNull()
            if (n != null) gotoPage(n - 1)
            dlg.dismiss(); true
        }
        input.requestFocus()
    }

    private fun gotoPage(index: Int, zoomForRender: Float = 1f, keepTransform: Boolean = false) {
        if (index != pdfPage) { noteSheet?.let { content.removeView(it) }; noteSheet = null }
        synchronized(pdfLock) { gotoPageLocked(index, zoomForRender, keepTransform) }
    }

    private fun gotoPageLocked(index: Int, zoomForRender: Float, keepTransform: Boolean) {
        val renderer = pdfRenderer ?: return
        if (renderer.pageCount == 0) return
        pdfPage = index.coerceIn(0, renderer.pageCount - 1)
        if (selWordPage != pdfPage) clearWordSelection()
        val page = renderer.openPage(pdfPage)
        val pw = page.width; val ph = page.height
        // Render sharp: at least 2x the screen width, more when zoomed,
        // capped so one page bitmap stays a sane size in RAM.
        val screenW = resources.displayMetrics.widthPixels
        var targetW = min(2600, max(screenW * 2, (screenW * zoomForRender * 1.6f).toInt()))
        var targetH = (targetW.toFloat() * ph / pw).toInt()
        val maxPixels = 7_000_000f
        if (targetW.toFloat() * targetH > maxPixels) {
            val shrink = kotlin.math.sqrt(maxPixels / (targetW.toFloat() * targetH))
            targetW = (targetW * shrink).toInt(); targetH = (targetH * shrink).toInt()
        }
        val bmp = Bitmap.createBitmap(max(1, targetW), max(1, targetH),
            Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        page.close()
        val old = pdfBitmap
        pdfBitmap = bmp
        highlightView?.setPage(bmp, pw, ph, keepTransform)
        if (old != null && old !== bmp) old.recycle()
        // Neighbour pages at screen width so continuous scroll can
        // draw the page above/below while crossing the boundary.
        fun neighbour(index: Int): Triple<Bitmap, Int, Int>? {
            if (index !in 0 until renderer.pageCount) return null
            val np = renderer.openPage(index)
            val nw = np.width; val nh = np.height
            var tw = max(1, screenW)
            var th = max(1, (tw.toFloat() * nh / nw).toInt())
            if (tw.toFloat() * th > 2_500_000f) {
                val shrink = kotlin.math.sqrt(2_500_000f / (tw.toFloat() * th))
                tw = max(1, (tw * shrink).toInt()); th = max(1, (th * shrink).toInt())
            }
            val nb = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            nb.eraseColor(Color.WHITE)
            np.render(nb, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            np.close()
            return Triple(nb, nw, nh)
        }
        val prev = neighbour(pdfPage - 1)
        val next = neighbour(pdfPage + 1)
        val oldPrev = pdfPrevBitmap; val oldNext = pdfNextBitmap
        pdfPrevBitmap = prev?.first; pdfNextBitmap = next?.first
        highlightView?.setNeighbours(
            prev?.first, prev?.second ?: pw, prev?.third ?: ph, pdfPage - 1,
            next?.first, next?.second ?: pw, next?.third ?: ph, pdfPage + 1)
        if (oldPrev != null && oldPrev !== pdfPrevBitmap) oldPrev.recycle()
        if (oldNext != null && oldNext !== pdfNextBitmap) oldNext.recycle()
        pdfPageLabel?.text = "${pdfPage + 1} / ${renderer.pageCount}"
        pdfUri?.let { prefs.edit()
            .putInt("resume_" + highlightKey(it), pdfPage).apply() }
    }

    /** One output page: size in points plus how to draw it. */
    private class PageSpec(val w: Int, val h: Int, val draw: (Canvas) -> Unit)

    private fun rendererPageSpec(renderer: PdfRenderer, index: Int,
                                 strokes: List<List<Float>>?,
                                 texts: List<Triple<Float, Float, String>>? = null): PageSpec {
        val (w, h) = synchronized(pdfLock) {
            val page = renderer.openPage(index)
            val dims = page.width to page.height
            page.close(); dims
        }
        return PageSpec(w, h) { canvas ->
          synchronized(pdfLock) {
            val p = renderer.openPage(index)
            val bmp = Bitmap.createBitmap(w * 2, h * 2, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            p.close()
            canvas.drawBitmap(bmp, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), null)
            bmp.recycle()
            if (!strokes.isNullOrEmpty()) drawStrokes(canvas, strokes, w.toFloat(), h.toFloat())
            if (!texts.isNullOrEmpty()) drawPdfTexts(canvas, texts, w.toFloat(), h.toFloat())
          }
        }
    }

    // Stroke encoding: optional header -1 highlight, -2 pen,
    // -3 marker, -4 selection rectangle; then normalized points.
    // Legacy strokes without a header are highlights.
    private fun drawStrokes(canvas: Canvas, strokes: List<List<Float>>,
                            w: Float, h: Float, night: Boolean = false) {
        for (stroke in strokes) {
            if (stroke.size < 4) continue
            val strokeStyle = if (stroke[0] < 0f) stroke[0].toInt() else -1
            val pts = if (stroke[0] < 0f) stroke.drop(1) else stroke
            if (pts.size < 4) continue
            val paint = Paint().apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                isAntiAlias = true
                when (strokeStyle) {
                    -2 -> { color = if (night) Color.rgb(240, 240, 245)
                                    else Color.rgb(20, 20, 24)
                            strokeWidth = w * 0.006f }
                    -3 -> { color = Color.argb(110, 255, 145, 0)
                            strokeWidth = w * 0.035f }
                    -4 -> { color = Color.argb(if (night) 140 else 90, 255, 235, 59)
                            this.style = Paint.Style.FILL }
                    else -> { color = Color.argb(if (night) 140 else 90, 255, 235, 59)
                              strokeWidth = w * 0.03f }
                }
            }
            if (strokeStyle == -4) {
                canvas.drawRect(RectF(
                    min(pts[0], pts[2]) * w, min(pts[1], pts[3]) * h,
                    max(pts[0], pts[2]) * w, max(pts[1], pts[3]) * h), paint)
                continue
            }
            val path = Path()
            path.moveTo(pts[0] * w, pts[1] * h)
            var i = 2
            while (i + 1 < pts.size) {
                path.lineTo(pts[i] * w, pts[i + 1] * h); i += 2
            }
            canvas.drawPath(path, paint)
        }
    }

    private fun drawPdfTexts(canvas: Canvas,
        texts: List<Triple<Float, Float, String>>, w: Float, h: Float,
        night: Boolean = false) {
        val paint = Paint().apply {
            color = if (night) Color.rgb(255, 120, 120) else Color.rgb(180, 30, 30)
            isAntiAlias = true
            textSize = w * 0.032f; typeface = Typeface.DEFAULT_BOLD
        }
        for ((x, y, t) in texts)
            canvas.drawText(t, x * w, y * h, paint)
    }

    private fun writePdf(out: OutputStream, specs: List<PageSpec>) {
        val doc = PdfDocument()
        specs.forEachIndexed { i, spec ->
            val page = doc.startPage(
                PdfDocument.PageInfo.Builder(spec.w, spec.h, i + 1).create())
            page.canvas.drawColor(Color.WHITE)
            spec.draw(page.canvas)
            doc.finishPage(page)
        }
        doc.writeTo(out)
        doc.close()
    }

    private fun currentSpecs(skipPage: Int = -1, insertAfter: Int = -1,
                             inserted: PageSpec? = null): List<PageSpec> {
        val renderer = pdfRenderer ?: return emptyList()
        val specs = mutableListOf<PageSpec>()
        for (i in 0 until renderer.pageCount) {
            if (i == skipPage) continue
            specs.add(rendererPageSpec(renderer, i, highlights[i], pdfTexts[i]))
            if (i == insertAfter && inserted != null) specs.add(inserted)
        }
        if (insertAfter >= renderer.pageCount && inserted != null) specs.add(inserted)
        return specs
    }

    private fun deleteCurrentPage() {
        val renderer = pdfRenderer ?: return
        if (renderer.pageCount <= 1) { toast("This PDF has only one page"); return }
        remapPageAnnotations(deletedPage = pdfPage, insertAfter = null)
        val specs = currentSpecs(skipPage = pdfPage)
        startExport(pdfTitle.removeSuffix(".pdf") + "-edited.pdf") { out -> writePdf(out, specs) }
    }

    private fun addBlankPage() {
        val renderer = pdfRenderer ?: return
        val page = renderer.openPage(pdfPage)
        val spec = PageSpec(page.width, page.height) {}
        page.close()
        remapPageAnnotations(deletedPage = null, insertAfter = pdfPage)
        val specs = currentSpecs(insertAfter = pdfPage, inserted = spec)
        startExport(pdfTitle.removeSuffix(".pdf") + "-edited.pdf") { out -> writePdf(out, specs) }
    }

    private fun addImagePage(uri: Uri) {
        remapPageAnnotations(deletedPage = null, insertAfter = pdfPage)
        val specs = currentSpecs(insertAfter = pdfPage, inserted = imagePageSpec(uri))
        startExport(pdfTitle.removeSuffix(".pdf") + "-edited.pdf") { out -> writePdf(out, specs) }
    }

    private fun savePdfCopy() {
        val specs = currentSpecs()
        startExport(pdfTitle.removeSuffix(".pdf") + "-highlighted.pdf") { out -> writePdf(out, specs) }
    }

    private fun imagePageSpec(uri: Uri): PageSpec = PageSpec(595, 842) { canvas ->
        val bmp = decodeSampled(uri, 2000)
        if (bmp != null) {
            val scale = min(595f / bmp.width, 842f / bmp.height)
            val w = bmp.width * scale; val h = bmp.height * scale
            canvas.drawBitmap(bmp, null,
                RectF((595 - w) / 2, (842 - h) / 2, (595 + w) / 2, (842 + h) / 2), null)
            bmp.recycle()
        }
    }

    private fun exportImagesToPdf(uris: List<Uri>) {
        startExport("images.pdf") { out -> writePdf(out, uris.map { imagePageSpec(it) }) }
    }

    /** Merge copies pages with pdf-lib (bundled asset, ~180 KB
     *  compressed in the APK) so text, links and vectors survive and
     *  the result stays searchable. The raster path is only a
     *  disclosed fallback for files pdf-lib cannot open. */
    private fun confirmMerge(onOk: () -> Unit) {
        AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(L.t("Merge PDFs"))
            .setMessage(L.t("Pages are copied as-is: text stays selectable and searchable in the result. If a file cannot be opened that way, Orbit will ask before merging it as images instead. The original files stay unchanged."))
            .setPositiveButton(L.t("Merge")) { _, _ -> onOk() }
            .setNegativeButton(L.t("Cancel"), null)
            .show()
    }

    private fun exportMergedPdfs(uris: List<Uri>) {
        pendingCreate = { dest -> mergeWithPdfLib(uris, dest) }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, "merged.pdf")
        }
        startActivityForResult(intent, REQ_CREATE)
    }

    /** Bridge between the hidden WebView running pdf-lib and the SAF
     *  streams. Input is served in sequential base64 chunks (one file
     *  open at a time) and output is written chunk by chunk, so the
     *  Kotlin side never holds a whole file; pdf-lib itself holds the
     *  parsed documents in the WebView while merging. */
    private inner class MergeBridge(
        private val uris: List<Uri>,
        private val dest: Uri,
        private val onDone: (Int) -> Unit,
        private val onError: (String) -> Unit
    ) {
        private var input: java.io.InputStream? = null
        private var inputIndex = -1
        private var output: OutputStream? = null
        @Volatile var finished = false

        @JavascriptInterface fun inputCount(): Int = uris.size

        @JavascriptInterface fun inputSize(index: Int): Long {
            return try {
                contentResolver.openAssetFileDescriptor(uris[index], "r")
                    ?.use { it.length } ?: -1L
            } catch (e: Exception) { -1L }
        }

        /** Next base64 chunk of file [index], "" at end of file. */
        @JavascriptInterface fun readChunk(index: Int): String {
            try {
                if (index != inputIndex) {
                    input?.close()
                    input = contentResolver.openInputStream(uris[index])
                    inputIndex = index
                }
                val buf = ByteArray(192 * 1024)
                val n = input?.read(buf) ?: -1
                if (n <= 0) { input?.close(); input = null; return "" }
                return Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
            } catch (e: Exception) { return "" }
        }

        @JavascriptInterface fun writeChunk(b64: String) {
            try {
                if (output == null)
                    output = contentResolver.openOutputStream(dest, "wt")
                output?.write(Base64.decode(b64, Base64.NO_WRAP))
            } catch (e: Exception) {}
        }

        @JavascriptInterface fun done(pages: Int) {
            if (finished) return; finished = true
            try { output?.flush(); output?.close() } catch (e: Exception) {}
            try { input?.close() } catch (e: Exception) {}
            runOnUiThread { onDone(pages) }
        }

        @JavascriptInterface fun error(message: String) {
            if (finished) return; finished = true
            try { output?.close() } catch (e: Exception) {}
            try { input?.close() } catch (e: Exception) {}
            runOnUiThread { onError(message) }
        }
    }

    private fun mergeWithPdfLib(uris: List<Uri>, dest: Uri) {
        toast("Merging PDF…")
        val web = WebView(this)
        web.visibility = View.GONE
        web.settings.javaScriptEnabled = true
        content.addView(web, FrameLayout.LayoutParams(1, 1))
        lateinit var bridge: MergeBridge
        fun cleanup() {
            try { content.removeView(web); web.destroy() } catch (e: Exception) {}
        }
        bridge = MergeBridge(uris, dest,
            onDone = { pages ->
                cleanup()
                toast("PDF saved · $pages pages · text preserved")
            },
            onError = { message ->
                cleanup()
                // Disclosed raster fallback: never silently produce
                // an image-only merge.
                AlertDialog.Builder(this, R.style.OrbitDialog)
                    .setTitle(L.t("Merge PDFs"))
                    .setMessage(L.t("Orbit could not copy these pages with their text") +
                        " (" + message.take(120) + "). " +
                        L.t("Merge as images instead? Text will not be selectable or searchable in the result."))
                    .setPositiveButton(L.t("Merge as images")) { _, _ ->
                        toast("Saving PDF…")
                        Thread {
                            val ok = try {
                                contentResolver.openOutputStream(dest, "wt")
                                    ?.use { writeRasterMerge(it, uris) }
                                true
                            } catch (e: Exception) { false }
                            runOnUiThread {
                                toast(if (ok) "PDF saved (images)" else "Saving failed")
                            }
                        }.start()
                    }
                    .setNegativeButton(L.t("Cancel"), null)
                    .show()
            })
        web.addJavascriptInterface(bridge, "OrbitMerge")
        // Safety net: a hung merge falls back to the disclosed dialog.
        web.postDelayed({
            if (!bridge.finished) bridge.error("timed out")
        }, 180_000)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(MERGE_JS, null)
            }
        }
        web.loadDataWithBaseURL("file:///android_asset/",
            "<html><head><meta charset='utf-8'>" +
            "<script src='pdf-lib.min.js'></script></head><body></body></html>",
            "text/html", "utf-8", null)
    }

    /** Raster fallback, page-by-page streaming: one source open at a
     *  time, one 2x page bitmap alive at a time (recycled in
     *  rendererPageSpec), so a 42-page merge peaks at a single page
     *  bitmap (~8 MB for A4) plus PdfDocument's compressed store. */
    private fun writeRasterMerge(out: OutputStream, uris: List<Uri>) {
        val doc = PdfDocument()
        var pageNo = 0
        try {
            for (uri in uris) {
                val fd = contentResolver.openFileDescriptor(uri, "r") ?: continue
                val renderer = PdfRenderer(fd)
                try {
                    for (i in 0 until renderer.pageCount) {
                        val spec = rendererPageSpec(renderer, i, null)
                        val page = doc.startPage(PdfDocument.PageInfo
                            .Builder(spec.w, spec.h, ++pageNo).create())
                        page.canvas.drawColor(Color.WHITE)
                        spec.draw(page.canvas)
                        doc.finishPage(page)
                    }
                } finally {
                    try { renderer.close() } catch (e: Exception) {}
                    try { fd.close() } catch (e: Exception) {}
                }
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    private fun startExport(suggestedName: String, writer: (OutputStream) -> Unit) =
        startExport(suggestedName, "application/pdf",
            "Saving PDF…" to "PDF saved", writer)

    private fun startExport(suggestedName: String, mime: String,
                            label: Pair<String, String>,
                            writer: (OutputStream) -> Unit) {
        pendingExport = writer
        pendingExportLabel = label
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, suggestedName)
        }
        startActivityForResult(intent, REQ_CREATE)
    }

    // ---------- backup export / import ----------
    // One zip: orbit-backup.json (every preference, typed: notes,
    // highlights, resume places, schedule, groups, appearance,
    // language) plus files/ (shared attachments and code files).
    // Thumbnail cache is derived data and stays out. External SAF
    // folder grants cannot travel in a zip; their entries restore,
    // and the folder may need picking once on a new device.

    private fun writeBackup(out: OutputStream) {
        val prefsJson = JSONObject()
        for ((key, value) in prefs.all) {
            val entry = when (value) {
                is String -> JSONObject().put("t", "s").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                is Float -> JSONObject().put("t", "f")
                    .put("v", value.toDouble())
                is Set<*> -> JSONObject().put("t", "ss")
                    .put("v", JSONArray(value.map { it.toString() }))
                else -> null
            }
            if (entry != null) prefsJson.put(key, entry)
        }
        val root = JSONObject()
            .put("format", "orbit-backup")
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("appVersion", UpdateChecker.currentVersion(this))
            .put("prefs", prefsJson)
            .put("externalFiles", externalFilesJson())
        java.util.zip.ZipOutputStream(
            java.io.BufferedOutputStream(out)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("orbit-backup.json"))
            zip.write(root.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            val base = filesDir
            base.walkTopDown().forEach { file ->
                if (!file.isFile) return@forEach
                val rel = file.relativeTo(base).path
                if (rel == "thumbs" || rel.startsWith("thumbs/"))
                    return@forEach
                zip.putNextEntry(java.util.zip.ZipEntry("files/$rel"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    private fun confirmImportBackup(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle(L.t("Import backup"))
            .setMessage(L.t("This replaces all current Orbit data " +
                "with the backup. Continue?"))
            .setNegativeButton(L.t("Cancel"), null)
            .setPositiveButton(L.t("Import")) { _, _ ->
                toast("Importing backup…")
                Thread {
                    val ok = try { readBackup(uri); true }
                        catch (e: Exception) { false }
                    runOnUiThread {
                        if (ok) {
                            toast("Backup imported")
                            L.init(this)
                            showTab(1)
                        } else toast("Import failed: not an Orbit backup")
                    }
                }.start()
            }
            .show()
    }

    /** External files (recent PDFs outside Orbit storage) are NOT
     *  copied into the zip - only listed, so import can mark the
     *  ones it cannot read as missing for relinking. */
    private fun externalFilesJson(): JSONArray {
        val out = JSONArray()
        val seen = mutableSetOf<String>()
        for (e in libraryEntries()) {
            if (e.kind != "pdf") continue
            val uri = e.uri
            if (uri.isEmpty() || uri.startsWith(
                    "content://app.orbit.shared/") ||
                uri.startsWith("file:")) continue
            if (!seen.add(uri)) continue
            out.put(JSONObject().put("uri", uri)
                .put("name", e.name.ifEmpty {
                    displayName(Uri.parse(uri)) }))
        }
        return out
    }

    private fun backupMissing(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        try {
            val arr = JSONArray(prefs.getString("backup_missing", "[]")
                ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(o.optString("uri") to o.optString("name"))
            }
        } catch (e: Exception) {}
        return out
    }

    private fun isReadable(uri: Uri): Boolean = try {
        contentResolver.openFileDescriptor(uri, "r")?.use { true }
            ?: false
    } catch (e: Exception) { false }

    private fun relinkMissing(oldUri: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle(L.iso(name))
            .setMessage(L.t("This file was not in the backup. " +
                "Choose it on this device to relink its notes, " +
                "highlights and place."))
            .setNegativeButton(L.t("Cancel"), null)
            .setPositiveButton(L.t("Choose file")) { _, _ ->
                pickPdfs(multiple = false) { uris ->
                    uris.firstOrNull()?.let { newUri ->
                        remapFileData(Uri.parse(oldUri), newUri)
                        toast("File relinked")
                        openPdf(newUri)
                    }
                }
            }
            .show()
    }

    /** Move every per-file record (highlights, texts, page notes,
     *  resume page/place, image zoom, video position) and every
     *  stored reference from the old URI to the relinked file. */
    private fun remapFileData(oldUri: Uri, newUri: Uri) {
        val oldSuffix = highlightKey(oldUri).removePrefix("hl_")
        val newSuffix = highlightKey(newUri).removePrefix("hl_")
        val editor = prefs.edit()
        if (oldSuffix != newSuffix) {
            val keyMap = listOf(
                "hl_" to "", "txt_hl_" to "", "resume_hl_" to "",
                "imgzoom_hl_" to "", "vidpos_hl_" to "",
                "pdfnotes_" to "", "night_hl_" to "", "rot_hl_" to "", "place_hl_" to "_z",
                "place_hl_" to "_x", "place_hl_" to "_y")
            for ((prefix, tail) in keyMap) {
                val oldKey = prefix + oldSuffix + tail
                val newKey = prefix + newSuffix + tail
                val v = prefs.all[oldKey]
                when (v) {
                    is String -> editor.putString(newKey, v)
                    is Int -> editor.putInt(newKey, v)
                    is Long -> editor.putLong(newKey, v)
                    is Float -> editor.putFloat(newKey, v)
                    is Boolean -> editor.putBoolean(newKey, v)
                    else -> {}
                }
                if (v != null) editor.remove(oldKey)
            }
        }
        // Stored references inside JSON values (recent, notes).
        for (key in listOf("recent_files", "mcq_library", "notes_standalone")) {
            val v = prefs.getString(key, null) ?: continue
            if (v.contains(oldUri.toString()))
                editor.putString(key,
                    v.replace(oldUri.toString(), newUri.toString()))
        }
        val missing = JSONArray()
        for ((uri, name) in backupMissing())
            if (uri != oldUri.toString())
                missing.put(JSONObject().put("uri", uri)
                    .put("name", name))
        editor.putString("backup_missing", missing.toString())
        editor.commit()
    }

    private fun readBackup(uri: Uri) {
        // Copy to cache first so the zip can be validated completely
        // before anything current is touched.
        val tmp = java.io.File(cacheDir, "orbit-import.zip")
        contentResolver.openInputStream(uri)?.use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        } ?: throw IllegalStateException("unreadable")
        try {
            java.util.zip.ZipFile(tmp).use { zip ->
                val jsonEntry = zip.getEntry("orbit-backup.json")
                    ?: throw IllegalStateException("no backup json")
                val root = JSONObject(zip.getInputStream(jsonEntry)
                    .readBytes().toString(Charsets.UTF_8))
                if (root.optString("format") != "orbit-backup")
                    throw IllegalStateException("bad format")
                val prefsJson = root.getJSONObject("prefs")
                // Validate every file path before replacing anything.
                val fileEntries = zip.entries().toList().filter {
                    it.name.startsWith("files/") && !it.isDirectory }
                val base = filesDir.canonicalFile
                for (entry in fileEntries) {
                    val dest = java.io.File(base,
                        entry.name.removePrefix("files/")).canonicalFile
                    if (!dest.path.startsWith(base.path + "/"))
                        throw IllegalStateException("bad path")
                }
                // Replace files (shared attachments, code), keep thumbs.
                filesDir.listFiles()?.forEach { child ->
                    if (child.name != "thumbs") child.deleteRecursively()
                }
                for (entry in fileEntries) {
                    val dest = java.io.File(base,
                        entry.name.removePrefix("files/"))
                    dest.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    }
                }
                // Replace every preference with the backed-up values.
                val editor = prefs.edit().clear()
                val keys = prefsJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val entry = prefsJson.getJSONObject(key)
                    when (entry.optString("t")) {
                        "s" -> editor.putString(key, entry.optString("v"))
                        "i" -> editor.putInt(key, entry.optInt("v"))
                        "l" -> editor.putLong(key, entry.optLong("v"))
                        "b" -> editor.putBoolean(key, entry.optBoolean("v"))
                        "f" -> editor.putFloat(key,
                            entry.optDouble("v").toFloat())
                        "ss" -> {
                            val arr = entry.optJSONArray("v")
                            val set = mutableSetOf<String>()
                            if (arr != null) for (i in 0 until arr.length())
                                set.add(arr.optString(i))
                            editor.putStringSet(key, set)
                        }
                    }
                }
                if (!editor.commit())
                    throw IllegalStateException("prefs commit failed")
                // External PDFs were not in the zip: mark every one
                // this device cannot read as missing for relinking.
                val external = root.optJSONArray("externalFiles")
                    ?: externalFilesJson()
                val missing = JSONArray()
                for (i in 0 until external.length()) {
                    val o = external.optJSONObject(i) ?: continue
                    val fileUri = o.optString("uri")
                    if (fileUri.isEmpty() || fileUri.startsWith(
                            "content://app.orbit.shared/")) continue
                    if (!isReadable(Uri.parse(fileUri)))
                        missing.put(JSONObject().put("uri", fileUri)
                            .put("name", o.optString("name")))
                }
                prefs.edit().putString("backup_missing",
                    missing.toString()).commit()
            }
        } finally {
            tmp.delete()
        }
    }

    private fun pickImages(onPick: (List<Uri>) -> Unit) {
        pendingImagePick = onPick
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_IMAGES)
    }

    private fun pickPdfs(multiple: Boolean, onPick: (List<Uri>) -> Unit) {
        pendingPdfPick = onPick
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_PDFS)
    }

    private fun pickTextFile(onPick: (Uri) -> Unit) {
        pendingPdfPick = { uris -> uris.firstOrNull()?.let(onPick) }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES,
                arrayOf("text/plain", "application/json", "text/markdown", "application/pdf"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_PDFS)
    }

    private fun displayName(uri: Uri): String {
        var name = "Shared file"
        try {
            contentResolver.query(uri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
        } catch (e: Exception) {}
        // Copies shared into Orbit are stored under a sanitized name
        // (noteId-hash-<name>); strip that prefix and never surface the
        // sanitized placeholder "Shared_file" to the user.
        name = name.replace(Regex("^(-?\\d+-[0-9a-f]+-|-?\\d+-)"), "")
        if (name == "Shared file" || name == "Shared_file" ||
            name == "shared-file") {
            val seg = uri.lastPathSegment?.substringAfterLast('/')
                ?.let { Uri.decode(it) }
                ?.replace(Regex("^(-?\\d+-[0-9a-f]+-|-?\\d+-)"), "")
            name = if (!seg.isNullOrBlank() && seg.contains('.') &&
                seg != "Shared_file") seg else "Shared file"
        }
        return name
    }

    // Highlights persisted per file URI + page, as normalized coordinates.
    private fun highlightKey(uri: Uri): String {
        val docId = try { DocumentsContract.getDocumentId(uri) }
                    catch (e: Exception) { uri.toString() }
        return "hl_" + docId.hashCode().toUInt().toString(16) + "_" + docId.length
    }

    private fun loadHighlights(uri: Uri): HashMap<Int, MutableList<MutableList<Float>>> {
        val out = HashMap<Int, MutableList<MutableList<Float>>>()
        try {
            val obj = JSONObject(prefs.getString(highlightKey(uri), "{}") ?: "{}")
            for (key in obj.keys()) {
                val strokesArr = obj.getJSONArray(key)
                val strokes = mutableListOf<MutableList<Float>>()
                for (i in 0 until strokesArr.length()) {
                    val pts = strokesArr.getJSONArray(i)
                    val stroke = mutableListOf<Float>()
                    for (j in 0 until pts.length()) stroke.add(pts.getDouble(j).toFloat())
                    strokes.add(stroke)
                }
                out[key.toInt()] = strokes
            }
        } catch (e: Exception) {}
        return out
    }

    private fun saveHighlights() {
        val uri = pdfUri ?: return
        val obj = JSONObject()
        for ((page, strokes) in highlights) {
            val arr = JSONArray()
            for (s in strokes) arr.put(JSONArray(s))
            obj.put(page.toString(), arr)
        }
        prefs.edit().putString(highlightKey(uri), obj.toString()).apply()
        writeAnnotationsFile()
    }



    private fun loadPdfTexts(uri: Uri):
            HashMap<Int, MutableList<Triple<Float, Float, String>>> {
        val out = HashMap<Int, MutableList<Triple<Float, Float, String>>>()
        try {
            val obj = JSONObject(prefs.getString(
                "txt_" + highlightKey(uri), "{}") ?: "{}")
            for (key in obj.keys()) {
                val arr = obj.getJSONArray(key)
                val list = mutableListOf<Triple<Float, Float, String>>()
                for (i in 0 until arr.length()) {
                    val a = arr.getJSONArray(i)
                    list.add(Triple(a.getDouble(0).toFloat(),
                        a.getDouble(1).toFloat(), a.getString(2)))
                }
                out[key.toInt()] = list
            }
        } catch (e: Exception) {}
        return out
    }
    private fun savePdfTexts() {
        val uri = pdfUri ?: return
        val obj = JSONObject()
        for ((page, texts) in pdfTexts) {
            val arr = JSONArray()
            for ((x, y, t) in texts) arr.put(JSONArray(listOf(x, y, t)))
            obj.put(page.toString(), arr)
        }
        prefs.edit().putString("txt_" + highlightKey(uri), obj.toString()).apply()
        writeAnnotationsFile()
    }

    /** Annotations live in the app (prefs) AND, when the folder grant
     *  allows writing, in "<name>.orbit-annotations.json" beside the
     *  original file, so reopening the same file restores them and an
     *  annotated copy can be exported later. Best-effort: a read-only
     *  grant silently keeps the in-app copy. */
    private fun annotationsJson(): String {
        val root = JSONObject()
        val hl = JSONObject()
        for ((page, strokes) in highlights) {
            val arr = JSONArray()
            for (st in strokes) arr.put(JSONArray(st))
            hl.put(page.toString(), arr)
        }
        root.put("highlights", hl)
        val tx = JSONObject()
        for ((page, texts) in pdfTexts) {
            val arr = JSONArray()
            for ((x, y, t) in texts) arr.put(JSONArray(listOf(x, y, t)))
            tx.put(page.toString(), arr)
        }
        root.put("texts", tx)
        return root.toString()
    }
    private fun siblingAnnotationsUri(uri: Uri, create: Boolean): Uri? {
        return try {
            val docId = DocumentsContract.getDocumentId(uri)
            if (!docId.contains('/')) return null
            val parentId = docId.substringBeforeLast('/')
            val name = pdfTitle + ".orbit-annotations.json"
            val children = DocumentsContract
                .buildChildDocumentsUriUsingTree(uri, parentId)
            contentResolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == name)
                        return DocumentsContract
                            .buildDocumentUriUsingTree(uri, c.getString(0))
                }
            }
            if (!create) return null
            val parentUri = DocumentsContract
                .buildDocumentUriUsingTree(uri, parentId)
            DocumentsContract.createDocument(contentResolver, parentUri,
                "application/json", name)
        } catch (e: Exception) { null }
    }
    private fun loadAnnotationsFile(uri: Uri) {
        Thread {
            val fileUri = siblingAnnotationsUri(uri, create = false)
                ?: return@Thread
            annotationFileUri = fileUri
            try {
                val text = contentResolver.openInputStream(fileUri)
                    ?.bufferedReader()?.readText() ?: return@Thread
                val root = JSONObject(text)
                val hl = root.optJSONObject("highlights")
                if (hl != null && hl.length() > 0) {
                    val map = HashMap<Int, MutableList<MutableList<Float>>>()
                    for (key in hl.keys()) {
                        val arr = hl.getJSONArray(key)
                        val strokes = mutableListOf<MutableList<Float>>()
                        for (i in 0 until arr.length()) {
                            val pts = arr.getJSONArray(i)
                            strokes.add((0 until pts.length())
                                .map { pts.getDouble(it).toFloat() }
                                .toMutableList())
                        }
                        map[key.toInt()] = strokes
                    }
                    if (pdfUri == uri) highlights = map
                }
                val tx = root.optJSONObject("texts")
                if (tx != null && tx.length() > 0) {
                    val map = HashMap<Int,
                        MutableList<Triple<Float, Float, String>>>()
                    for (key in tx.keys()) {
                        val arr = tx.getJSONArray(key)
                        val list = mutableListOf<Triple<Float, Float, String>>()
                        for (i in 0 until arr.length()) {
                            val a = arr.getJSONArray(i)
                            list.add(Triple(a.getDouble(0).toFloat(),
                                a.getDouble(1).toFloat(), a.getString(2)))
                        }
                        map[key.toInt()] = list
                    }
                    if (pdfUri == uri) pdfTexts = map
                }
                runOnUiThread { highlightView?.invalidate() }
            } catch (e: Exception) {}
        }.start()
    }
    private fun writeAnnotationsFile() {
        val uri = pdfUri ?: return
        val json = annotationsJson()
        Thread {
            try {
                val fileUri = annotationFileUri
                    ?: siblingAnnotationsUri(uri, create = true)
                    ?: return@Thread
                annotationFileUri = fileUri
                contentResolver.openOutputStream(fileUri, "wt")?.use {
                    it.write(json.toByteArray())
                }
            } catch (e: Exception) {}
        }.start()
    }

    // ---------- Solution sheet / Notes ----------
    // One editor, two entries: a draggable sheet over the PDF page
    // (stored per document+page) and a standalone Notes tool (stored
    // per note id, optional subject link). Question blocks with
    // numbered steps; steps are text or a matrix grid. Converter and
    // matrix calculator pin results as steps. All local JSON, offline.

    private data class NoteStep(
        var type: String = "note", // question | step | note
        var matrix: Boolean = false,
        var text: String = "",
        var label: String = "",
        var rows: MutableList<MutableList<String>> = mutableListOf()
    )
    private data class NoteDoc(
        var id: String = "",
        var title: String = "",
        var subjectId: String? = null,
        var blocks: MutableList<NoteStep> = mutableListOf(),
        // Open page: free writing; blocks are optional inserts.
        var body: String = "",
        var drawings: MutableList<MutableList<Float>> = mutableListOf(),
        var imageUri: String = "",
        var attachments: MutableList<NoteAttachment> = mutableListOf()
    )
    private data class NoteAttachment(
        var uri: String = "", var name: String = "", var mime: String = "")

    private fun stepToJson(s: NoteStep): JSONObject = JSONObject().apply {
        put("ty", s.type); put("m", s.matrix); put("t", s.text); put("l", s.label)
        put("r", JSONArray(s.rows.map { JSONArray(it) }))
    }
    private fun stepFromJson(o: JSONObject): NoteStep {
        val rows = mutableListOf<MutableList<String>>()
        val ra = o.optJSONArray("r") ?: JSONArray()
        for (i in 0 until ra.length()) {
            val ca = ra.optJSONArray(i) ?: JSONArray()
            rows.add((0 until ca.length()).map { ca.optString(it) }.toMutableList())
        }
        return NoteStep(o.optString("ty", "note"), o.optBoolean("m"),
            o.optString("t"), o.optString("l"), rows)
    }
    private fun docToJson(d: NoteDoc): JSONObject = JSONObject().apply {
        put("id", d.id); put("title", d.title); put("subject", d.subjectId ?: "")
        put("b", JSONArray(d.blocks.map { stepToJson(it) }))
        put("body", d.body); put("img", d.imageUri)
        put("att", JSONArray(d.attachments.map { a -> JSONObject().apply {
            put("u", a.uri); put("n", a.name); put("m", a.mime) } }))
        put("draw", JSONArray(d.drawings.map { JSONArray(it) }))
    }
    private fun docFromJson(o: JSONObject): NoteDoc {
        val d = NoteDoc(o.optString("id"), o.optString("title"),
            o.optString("subject").ifEmpty { null },
            body = o.optString("body"),
            imageUri = o.optString("img"),
            attachments = mutableListOf<NoteAttachment>().apply {
                val aa = o.optJSONArray("att")
                if (aa != null) for (i in 0 until aa.length())
                    aa.optJSONObject(i)?.let { a -> add(NoteAttachment(
                        a.optString("u"), a.optString("n"),
                        a.optString("m"))) }
            })
        val dra = o.optJSONArray("draw")
        if (dra != null) for (i in 0 until dra.length()) {
            val pts = dra.optJSONArray(i) ?: continue
            d.drawings.add((0 until pts.length())
                .map { pts.optDouble(it).toFloat() }.toMutableList())
        }
        val ba = o.optJSONArray("b")
        if (ba != null) {
            for (i in 0 until ba.length())
                ba.optJSONObject(i)?.let { d.blocks.add(stepFromJson(it)) }
        } else {
            // Migrate the old fixed question+steps shape to free blocks.
            val qa = o.optJSONArray("q") ?: JSONArray()
            for (i in 0 until qa.length()) {
                val qo = qa.optJSONObject(i) ?: continue
                d.blocks.add(NoteStep(type = "question",
                    text = qo.optString("title")))
                val sa = qo.optJSONArray("steps") ?: JSONArray()
                for (j in 0 until sa.length())
                    sa.optJSONObject(j)?.let {
                        val step = stepFromJson(it); step.type = "step"
                        d.blocks.add(step)
                    }
            }
        }
        return d
    }
    private fun newBlock(type: String = "note") = NoteStep(type = type)

    // Standalone notes storage.
    private fun standaloneNotes(): MutableList<NoteDoc> {
        val out = mutableListOf<NoteDoc>()
        try {
            val arr = JSONArray(prefs.getString("notes_standalone", "[]") ?: "[]")
            for (i in 0 until arr.length())
                arr.optJSONObject(i)?.let { out.add(docFromJson(it)) }
        } catch (e: Exception) {}
        return out
    }
    private fun saveStandaloneNotes(list: List<NoteDoc>) {
        prefs.edit().putString("notes_standalone",
            JSONArray(list.map { docToJson(it) }).toString()).apply()
    }

    // PDF page notes storage: one JSON object page -> doc, per document.
    private fun pdfNotesKey(uri: Uri): String {
        val docId = try { DocumentsContract.getDocumentId(uri) }
                    catch (e: Exception) { uri.toString() }
        return "pdfnotes_" + docId.hashCode().toUInt().toString(16) + "_" + docId.length
    }
    private fun pdfPageNote(uri: Uri, page: Int): NoteDoc {
        try {
            val obj = JSONObject(prefs.getString(pdfNotesKey(uri), "{}") ?: "{}")
            obj.optJSONObject(page.toString())?.let { return docFromJson(it) }
        } catch (e: Exception) {}
        return NoteDoc()
    }
    private fun savePdfPageNote(uri: Uri, page: Int, doc: NoteDoc) {
        val obj = try {
            JSONObject(prefs.getString(pdfNotesKey(uri), "{}") ?: "{}")
        } catch (e: Exception) { JSONObject() }
        obj.put(page.toString(), docToJson(doc))
        prefs.edit().putString(pdfNotesKey(uri), obj.toString()).apply()
    }

    /** Page delete/add exports a reordered copy; shift stored notes and
     *  highlights to match the new page order, with undo. */
    private fun remapPageAnnotations(deletedPage: Int?, insertAfter: Int?) {
        val uri = pdfUri ?: return
        val notesKey = pdfNotesKey(uri)
        val oldNotes = prefs.getString(notesKey, "{}")
        val oldHl = HashMap(highlights)
        val oldTx = HashMap(pdfTexts)
        fun shift(page: Int): Int? = when {
            deletedPage != null ->
                if (page == deletedPage) null else if (page > deletedPage) page - 1 else page
            insertAfter != null -> if (page > insertAfter) page + 1 else page
            else -> page
        }
        try {
            val obj = JSONObject(oldNotes ?: "{}")
            val out = JSONObject()
            for (key in obj.keys()) {
                val p = key.toIntOrNull() ?: continue
                shift(p)?.let { out.put(it.toString(), obj.get(key)) }
            }
            prefs.edit().putString(notesKey, out.toString()).apply()
        } catch (e: Exception) {}
        val newHl = HashMap<Int, MutableList<MutableList<Float>>>()
        for ((p, strokes) in highlights) shift(p)?.let { newHl[it] = strokes }
        highlights = newHl
        val newTx = HashMap<Int, MutableList<Triple<Float, Float, String>>>()
        for ((p, texts) in pdfTexts) shift(p)?.let { newTx[it] = texts }
        pdfTexts = newTx
        saveHighlights(); savePdfTexts()
        showUndoBar(L.t("Notes and highlights moved with the pages")) {
            prefs.edit().putString(notesKey, oldNotes).apply()
            highlights = oldHl; pdfTexts = oldTx
            saveHighlights(); savePdfTexts()
            highlightView?.invalidate()
        }
    }

    private var undoBar: View? = null
    private val undoHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun showUndoBar(message: String, undo: () -> Unit) {
        undoBar?.let { content.removeView(it) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.rgb(28, 28, 32), dp(16))
            setPaddingRelative(dp(16), dp(10), dp(10), dp(10))
            layoutParams = FrameLayout.LayoutParams(MATCH, WRAP).apply {
                gravity = Gravity.BOTTOM
                setMargins(dp(16), 0, dp(16), dp(24))
            }
        }
        bar.addView(TextView(this).apply {
            text = message; textSize = 14f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        bar.addView(TextView(this).apply {
            text = L.t("Undo"); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
            setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                undo()
                content.removeView(bar); undoBar = null
            }
        })
        undoBar = bar
        content.addView(bar)
        undoHandler.postDelayed({
            if (undoBar === bar) { content.removeView(bar); undoBar = null }
        }, 6000)
    }

    // ----- exact fraction math for the matrix calculator -----
    private data class Frac(var n: Long, var d: Long = 1) {
        init {
            if (d < 0) { n = -n; d = -d }
            val g = gcd(kotlin.math.abs(n), d)
            if (g > 1) { n /= g; d /= g }
            if (n == 0L) d = 1
        }
        operator fun plus(o: Frac) = Frac(n * o.d + o.n * d, d * o.d)
        operator fun minus(o: Frac) = Frac(n * o.d - o.n * d, d * o.d)
        operator fun times(o: Frac) = Frac(n * o.n, d * o.d)
        operator fun div(o: Frac) = Frac(n * o.d, d * o.n)
        operator fun unaryMinus() = Frac(-n, d)
        fun isZero() = n == 0L
        override fun toString() = if (d == 1L) n.toString() else "$n/$d"
        companion object {
            fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
            fun parse(s: String): Frac? {
                val t = s.trim().replace("−", "-")
                if (t.isEmpty()) return Frac(0)
                return try {
                    when {
                        t.contains("/") -> {
                            val p = t.split("/")
                            Frac(p[0].trim().toLong(), p[1].trim().toLong())
                        }
                        t.contains(".") -> {
                            val neg = t.startsWith("-")
                            val parts = t.removePrefix("-").split(".")
                            val scale = Math.pow(10.0, parts[1].length.toDouble()).toLong()
                            val v = Frac(parts[0].toLong() * scale + parts[1].toLong(), scale)
                            if (neg) -v else v
                        }
                        else -> Frac(t.toLong())
                    }
                } catch (e: Exception) { null }
            }
        }
    }

    /** Math line with true stacked fractions: numerator over a bar
     *  over denominator, never slash form. Parses -12/5 tokens. */
    private inner class MathText(
        private val raw: String,
        private val sizeSp: Float = 15f,
        private val color: Int = textMain,
        private val bold: Boolean = false,
        private val mono: Boolean = false
    ) : View(this@MainActivity) {
        private val paint = Paint().apply {
            isAntiAlias = true; color = this@MathText.color
            textSize = sizeSp * resources.displayMetrics.scaledDensity
            typeface = when {
                mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                mono -> Typeface.MONOSPACE
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
        }
        private val fracPaint = Paint(paint).apply {
            textSize = paint.textSize * 0.82f
        }
        private val linePaint = Paint().apply {
            isAntiAlias = true; color = this@MathText.color
            strokeWidth = max(1f, paint.textSize * 0.055f)
        }
        // Segment: Triple(text, numerator, denominator); text null = fraction.
        private val segs: List<Triple<String?, String, String>> = run {
            val out = mutableListOf<Triple<String?, String, String>>()
            val re = Regex("""(-?\d+)/(-?\d+)""")
            var last = 0
            for (m in re.findAll(raw)) {
                if (m.range.first > last)
                    out.add(Triple(raw.substring(last, m.range.first), "", ""))
                var n = m.groupValues[1]; var d = m.groupValues[2]
                if (d.startsWith("-")) {
                    d = d.drop(1)
                    n = if (n.startsWith("-")) n.drop(1) else "-$n"
                }
                out.add(Triple(null, n, d))
                last = m.range.last + 1
            }
            if (last < raw.length)
                out.add(Triple(raw.substring(last), "", ""))
            if (out.isEmpty()) out.add(Triple(raw, "", ""))
            out
        }
        private fun segW(seg: Triple<String?, String, String>): Float =
            if (seg.first != null) paint.measureText(seg.first)
            else max(fracPaint.measureText(seg.second),
                fracPaint.measureText(seg.third)) + paint.textSize * 0.35f
        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = segs.sumOf { segW(it).toDouble() }.toFloat()
            val hasFrac = segs.any { it.first == null }
            val h = if (hasFrac) paint.textSize * 2.05f
                    else paint.textSize * 1.35f
            setMeasuredDimension(
                resolveSize(w.toInt() + paddingLeft + paddingRight, wSpec),
                resolveSize(h.toInt() + paddingTop + paddingBottom, hSpec))
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            var x = paddingLeft.toFloat()
            val midY = height / 2f
            val fm = paint.fontMetrics
            val baseY = midY - (fm.ascent + fm.descent) / 2f
            val ffm = fracPaint.fontMetrics
            for (seg in segs) {
                val w = segW(seg)
                if (seg.first != null) {
                    canvas.drawText(seg.first!!, x, baseY, paint)
                } else {
                    run {
                        val nw = fracPaint.measureText(seg.second)
                        val dw = fracPaint.measureText(seg.third)
                        canvas.drawText(seg.second, x + (w - nw) / 2f,
                            midY - paint.textSize * 0.14f -
                                (ffm.ascent + ffm.descent) / 2f -
                                fracPaint.textSize * 0.42f, fracPaint)
                        canvas.drawLine(x + paint.textSize * 0.06f, midY,
                            x + w - paint.textSize * 0.06f, midY, linePaint)
                        canvas.drawText(seg.third, x + (w - dw) / 2f,
                            midY + paint.textSize * 0.14f -
                                (ffm.ascent + ffm.descent) / 2f +
                                fracPaint.textSize * 0.42f, fracPaint)
                    }
                }
                x += w
            }
        }
    }
    private fun mathLine(text: String, sizeSp: Float = 15f,
                         color: Int = textMain, bold: Boolean = false,
                         mono: Boolean = false): View =
        MathText(text, sizeSp, color, bold, mono).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPaddingRelative(0, dp(2), 0, dp(2))
        }
    private fun hasFraction(text: String) =
        Regex("""-?\d+/-?\d+""").containsMatchIn(text)

    private fun matrixValues(step: NoteStep): List<List<Frac>>? {
        val out = mutableListOf<List<Frac>>()
        for (row in step.rows) {
            val r = mutableListOf<Frac>()
            for (cell in row) r.add(Frac.parse(cell) ?: return null)
            out.add(r)
        }
        return out
    }
    private fun detOf(m: List<List<Frac>>): Frac {
        val n = m.size
        if (n == 1) return m[0][0]
        var sum = Frac(0)
        for (j in 0 until n) {
            val minor = m.drop(1).map { row -> row.filterIndexed { c, _ -> c != j } }
            val term = m[0][j] * detOf(minor)
            sum = if (j % 2 == 0) sum + term else sum - term
        }
        return sum
    }
    private fun inverseOf(m: List<List<Frac>>): List<List<Frac>>? {
        val n = m.size
        val a = m.mapIndexed { i, row ->
            (row + List(n) { j -> Frac(if (i == j) 1 else 0) }).toMutableList()
        }.toMutableList()
        for (col in 0 until n) {
            var pivot = -1
            for (r in col until n) if (!a[r][col].isZero()) { pivot = r; break }
            if (pivot < 0) return null
            if (pivot != col) { val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp }
            val pv = a[col][col]
            for (j in 0 until 2 * n) a[col][j] = a[col][j] / pv
            for (r in 0 until n) {
                if (r == col || a[r][col].isZero()) continue
                val f = a[r][col]
                for (j in 0 until 2 * n) a[r][j] = a[r][j] - f * a[col][j]
            }
        }
        return a.map { it.drop(n) }
    }
    private fun resultStep(label: String, m: List<List<Frac>>) = NoteStep(
        matrix = true, label = label,
        rows = m.map { row -> row.map { it.toString() }.toMutableList() }
            .toMutableList())

    // ----- standalone Notes tool -----
    private fun showNotesList() {
        val col = column()
        col.addView(backTitle("Notes") { showTab(1) })
        col.addView(cardView("New note", "Open page: write, insert blocks", "✎") {
            val list = standaloneNotes()
            val doc = NoteDoc(
                id = System.currentTimeMillis().toString(),
                title = "",
                blocks = mutableListOf())
            list.add(0, doc)
            saveStandaloneNotes(list)
            openStandaloneNote(doc.id)
        })
        col.addView(cardView("Photo note",
            "Pick a photo, write under it", "▧") {
            pickImages { uris ->
                val uri = uris.firstOrNull() ?: return@pickImages
                try {
                    contentResolver.takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) { /* best effort */ }
                val list = standaloneNotes()
                val doc = NoteDoc(
                    id = System.currentTimeMillis().toString(),
                    imageUri = uri.toString())
                list.add(0, doc); saveStandaloneNotes(list)
                openStandaloneNote(doc.id)
            }
        })
        val notes = standaloneNotes()
        if (notes.isEmpty()) col.addView(hint("No notes yet."))
        for (doc in notes) {
            val subject = subjects().firstOrNull { it.id == doc.subjectId }?.name
            val sub = listOfNotNull(
                subject?.let { L.iso(it) },
                doc.body.lines().firstOrNull { it.isNotBlank() },
                if (doc.blocks.isEmpty()) null
                else "${doc.blocks.size} " + L.t("blocks"))
                .joinToString(" · ")
            val card = cardView(doc.title.ifEmpty { L.t("Note") }, sub, "✎") {
                openStandaloneNote(doc.id)
            }
            card.setOnLongClickListener {
                AlertDialog.Builder(this, R.style.OrbitDialog)
                    .setTitle(doc.title)
                    .setItems(arrayOf(L.t("Rename"), L.t("Link subject"),
                        L.t("Delete"))) { _, which ->
                        when (which) {
                            0 -> textDialog("Rename", "Name", doc.title) { name ->
                                val list = standaloneNotes()
                                list.firstOrNull { it.id == doc.id }?.title = name
                                saveStandaloneNotes(list); showNotesList()
                            }
                            1 -> {
                                val subs = subjects()
                                val names = listOf(L.t("No linked subject")) +
                                    subs.map { it.name }
                                AlertDialog.Builder(this,
                                    R.style.OrbitDialog)
                                    .setTitle(L.t("Link subject"))
                                    .setItems(names.toTypedArray()) { _, w ->
                                        val list = standaloneNotes()
                                        list.firstOrNull { it.id == doc.id }?.subjectId =
                                            if (w == 0) null else subs[w - 1].id
                                        saveStandaloneNotes(list); showNotesList()
                                    }.show()
                            }
                            2 -> {
                                val list = standaloneNotes()
                                val removed = list.firstOrNull { it.id == doc.id }
                                list.removeAll { it.id == doc.id }
                                saveStandaloneNotes(list); showNotesList()
                                if (removed != null) showUndoBar(L.t("Note deleted")) {
                                    val l2 = standaloneNotes(); l2.add(0, removed)
                                    saveStandaloneNotes(l2); showNotesList()
                                }
                            }
                        }
                    }.show()
                true
            }
            col.addView(card)
        }
        showOverlay(scroll(col)) { showTab(1) }
    }

    private fun openStandaloneNote(id: String) {
        val doc = standaloneNotes().firstOrNull { it.id == id } ?: return
        val col = column().apply { setPaddingRelative(dp(20), dp(24), dp(20), dp(10)) }
        col.addView(backTitle(doc.title.ifEmpty { "Notes" }) { showNotesList() })
        val editor = buildNoteEditor(doc, openPage = true) {
            val list = standaloneNotes()
            val idx = list.indexOfFirst { it.id == id }
            if (idx >= 0) list[idx] = doc else list.add(0, doc)
            saveStandaloneNotes(list)
        }
        col.addView(editor, LinearLayout.LayoutParams(MATCH, 0, 1f))
        showOverlay(col) { showNotesList() }
    }

    // ----- sheet over the PDF page -----
    private var noteSheet: View? = null
    /** Extract text inside the last selection rectangle and solve it:
     *  equations open the system solver, anything else the calculator
     *  expression evaluator. Text stays editable before solving. */
    /** Pull the arithmetic out of selected text: "Total: 12 × 8 = ?"
     *  -> "12×8". Longest digit/operator run wins; a trailing "= ..."
     *  answer side is dropped. */
    private fun extractExpression(text: String): String? {
        val cleaned = text.replace("−", "-").replace("–", "-")
            .replace(",", "").replace(" ", "")
        val candidates = Regex(
            """[0-9πe√(][0-9.πe√()+\-×÷*/^%!²]*(?:sin|cos|tan|log|ln|sqrt|abs)?[0-9.πe√()+\-×÷*/^%!²]*""")
            .findAll(cleaned).map { it.value.trim('+', '-', '×', '÷', '*', '/') }
            .filter { it.any { ch -> ch.isDigit() } }
            .sortedByDescending { it.length }.toList()
        for (cand in candidates) {
            // Prefer a full expression; fall back to a plain number.
            if (ExprParser(cand).parse() != null) return cand
        }
        return candidates.firstOrNull()
    }


    private fun clearWordSelection() {
        selWords = emptyList(); selStart = -1; selEnd = -1; selWordPage = -1
    }
    private fun wordSelectionActive() =
        selWordPage == pdfPage && selStart >= 0 && selEnd >= selStart &&
        selEnd < selWords.size
    private fun selectionWordText(): String {
        if (!wordSelectionActive()) return ""
        val lines = mutableListOf<MutableList<String>>()
        var lastLine = -1
        for (i in selStart..selEnd) {
            val w = selWords[i]
            if (w.line != lastLine) { lines.add(mutableListOf()); lastLine = w.line }
            lines.last().add(w.text)
        }
        return lines.joinToString("\n") { it.joinToString(" ") }.trim()
    }
    private fun buildSelWords(page: Int): List<SelWord> {
        val runs = pdfRuns?.filter { it.page == page && it.text.isNotBlank() }
            ?: return emptyList()
        val sorted = runs.sortedWith(compareBy({ it.top }, { it.left }))
        val lines = mutableListOf<MutableList<PdfText.Run>>()
        for (r in sorted) {
            val cy = (r.top + r.bottom) / 2f
            val line = lines.lastOrNull()
            val lineCy = line?.let { (it.first().top + it.first().bottom) / 2f }
            if (line == null || lineCy == null ||
                kotlin.math.abs(cy - lineCy) > max(0.008f, (r.bottom - r.top) * 0.6f))
                lines.add(mutableListOf(r)) else line.add(r)
        }
        val words = mutableListOf<SelWord>()
        lines.forEachIndexed { li, lineRuns ->
            for (r in lineRuns.sortedBy { it.left }) {
                val len = max(1, r.text.length)
                for (m in Regex("\\S+").findAll(r.text)) {
                    val l = r.left + (r.right - r.left) * m.range.first / len
                    val rr = r.left + (r.right - r.left) * (m.range.last + 1) / len
                    words.add(SelWord(m.value, l, r.top, max(rr, l + 0.004f), r.bottom, li))
                }
            }
        }
        return words
    }
    private fun updateSelectionStroke() {
        if (!wordSelectionActive()) return
        val chosen = selWords.subList(selStart, selEnd + 1)
        val rect = mutableListOf(-4f,
            chosen.minOf { it.left }, chosen.minOf { it.top },
            chosen.maxOf { it.right }, chosen.maxOf { it.bottom })
        val strokes = highlights.getOrPut(pdfPage) { mutableListOf() }
        val idx = strokes.indexOfLast { it.firstOrNull() == -4f }
        if (idx >= 0) strokes[idx] = rect else strokes.add(rect)
        saveHighlights()
    }
    /** Snap the dragged rectangle to whole words; handles then take over. */
    private fun finalizeWordSelection(done: (String) -> Unit) {
        val rect = highlights[pdfPage]?.lastOrNull {
            it.firstOrNull() == -4f && it.size >= 5 }
        if (rect == null) { done(""); return }
        fun snap(): Boolean {
            val words = buildSelWords(pdfPage)
            if (words.isEmpty()) return false
            val x1 = min(rect[1], rect[3]); val x2 = max(rect[1], rect[3])
            val y1 = min(rect[2], rect[4]); val y2 = max(rect[2], rect[4])
            val inside = words.indices.filter { i ->
                val w = words[i]
                w.right >= x1 - 0.01f && w.left <= x2 + 0.01f &&
                w.bottom >= y1 - 0.02f && w.top <= y2 + 0.02f
            }
            if (inside.isEmpty()) return false
            selWords = words; selStart = inside.first(); selEnd = inside.last()
            selWordPage = pdfPage; updateSelectionStroke()
            highlightView?.invalidate(); done(selectionWordText())
            return true
        }
        if (pdfRuns != null) { if (!snap()) done(""); return }
        val uri = pdfUri ?: run { done(""); return }
        Thread {
            val runs = try {
                contentResolver.openInputStream(uri)?.use {
                    PdfText.extract(it.readBytes()) } ?: emptyList()
            } catch (e: Exception) { emptyList() }
            if (pdfUri == uri) pdfRuns = runs
            runOnUiThread { if (!snap()) done("") }
        }.start()
    }
    private fun nearestSelWord(nx: Float, ny: Float): Int {
        var best = -1; var bestD = Float.MAX_VALUE
        for (i in selWords.indices) {
            val w = selWords[i]
            val dx = when { nx < w.left -> w.left - nx; nx > w.right -> nx - w.right; else -> 0f }
            val dy = when { ny < w.top -> w.top - ny; ny > w.bottom -> ny - w.bottom; else -> 0f }
            val d = dx * dx + (dy * 1.6f) * (dy * 1.6f)
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }
    /** Dragging a handle moves that end word by word; the text that
     *  Copy/Solve will use is recomputed on every move. */
    private fun moveSelHandle(start: Boolean, nx: Float, ny: Float): String {
        if (!wordSelectionActive()) return ""
        val idx = nearestSelWord(nx, ny)
        if (idx < 0) return selectionWordText()
        if (start) selStart = min(idx, selEnd) else selEnd = max(idx, selStart)
        updateSelectionStroke()
        return selectionWordText()
    }

    /** Text inside the last selection rectangle, on a background
     *  thread; empty string when there is no selection/text. */
    private fun withPdfSelectionText(cb: (String) -> Unit) {
        if (wordSelectionActive()) { cb(selectionWordText()); return }
        val uri = pdfUri
        val rect = highlights[pdfPage]?.lastOrNull {
            it.firstOrNull() == -4f && it.size >= 5
        }
        if (uri == null || rect == null) { cb(""); return }
        val page = pdfPage
        val x1 = min(rect[1], rect[3]); val x2 = max(rect[1], rect[3])
        val y1 = min(rect[2], rect[4]); val y2 = max(rect[2], rect[4])
        Thread {
            val runs = pdfRuns ?: try {
                contentResolver.openInputStream(uri)?.use {
                    PdfText.extract(it.readBytes())
                } ?: emptyList()
            } catch (e: Exception) { emptyList() }
            pdfRuns = runs
            val inside = runs.filter { r ->
                r.page == page &&
                (r.left + r.right) / 2f in x1..x2 &&
                (r.top + r.bottom) / 2f in y1..y2
            }.sortedWith(compareBy({ it.top }, { it.left }))
            // Join runs line by line so copied multi-line text keeps
            // its line breaks.
            val lines = mutableListOf<MutableList<String>>()
            var lastTop = -1f
            for (r in inside) {
                if (lines.isEmpty() || kotlin.math.abs(r.top - lastTop) > 0.01f) {
                    lines.add(mutableListOf()); lastTop = r.top
                }
                lines.last().add(r.text.trim())
            }
            val text = lines.joinToString("\n") {
                it.joinToString(" ").replace(Regex("\\s+"), " ").trim()
            }.trim()
            runOnUiThread { cb(text) }
        }.start()
    }

    private fun copyPdfSelection() {
        withPdfSelectionText { text ->
            if (text.isBlank()) {
                toast("No text found in the selection")
            } else {
                val cm = getSystemService(CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData
                    .newPlainText("Orbit", text))
                toast("Copied")
            }
        }
    }

    private fun solvePdfSelection() {
        fun showDialog(initial: String) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(dp(20), dp(12), dp(20), dp(4))
            }
            val input = EditText(this).apply {
                setText(initial)
                hint = "2x1 + 3x2 = 7"
                textSize = 16f; setTextColor(textMain)
                setHintTextColor(textDim)
                background = rounded(card, dp(12))
                setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
                minLines = 2
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            box.addView(input)
            if (initial.isBlank()) box.addView(hint(
                "No text found in the selection. Type it here."))
            AlertDialog.Builder(this, R.style.OrbitDialog)
                .setTitle(L.t("Solve selection"))
                .setView(box)
                .setNegativeButton(L.t("Close"), null)
                .setPositiveButton(L.t("Solve")) { _, _ ->
                    val text = input.text.toString().trim()
                    val parsed = parseEquations(text)
                    if (parsed != null) {
                        showSystemTool(NoteStep(type = "step",
                            matrix = true, label = "System",
                            text = parsed.first.joinToString(","),
                            rows = parsed.second.map { row ->
                                row.map { it.toString() }.toMutableList()
                            }.toMutableList()))
                    } else {
                        val expr = extractExpression(text)
                        if (expr == null) toast("Could not read that")
                        else showCalculatorTool(expr) { showPdfViewer() }
                    }
                }.show()
        }
        withPdfSelectionText { text -> showDialog(text) }
    }

    private fun togglePdfNoteSheet() {
        val existing = noteSheet
        if (existing != null) {
            content.removeView(existing); noteSheet = null
            return
        }
        val uri = pdfUri ?: return
        val page = pdfPage
        val doc = pdfPageNote(uri, page)
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, dp(20))
            setPaddingRelative(dp(14), dp(6), dp(14), dp(10))
            layoutParams = FrameLayout.LayoutParams(MATCH, (content.height * 0.5f).toInt())
                .apply { gravity = Gravity.BOTTOM }
        }
        // Drag handle: resize between 30% and 85% of the screen,
        // the page stays visible above the sheet.
        val handle = View(this).apply {
            background = rounded(textDim, dp(3))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(4); bottomMargin = dp(8)
            }
        }
        var dragStartY = 0f; var dragStartH = 0
        handle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = ev.rawY; dragStartH = sheet.height; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val total = content.height.coerceAtLeast(1)
                    val h = (dragStartH + (dragStartY - ev.rawY)).toInt()
                        .coerceIn((total * 0.3f).toInt(), (total * 0.85f).toInt())
                    sheet.layoutParams = FrameLayout.LayoutParams(MATCH, h)
                        .apply { gravity = Gravity.BOTTOM }
                    true
                }
                else -> true
            }
        }
        sheet.addView(handle)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = L.t("Notes") + " · " + L.t("Page") + " ${page + 1}"
            textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        head.addView(TextView(this).apply {
            text = "✕"; textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.CENTER
            setPaddingRelative(dp(12), dp(6), dp(12), dp(6))
            contentDescription = L.t("Close")
            setOnClickListener { togglePdfNoteSheet() }
        })
        sheet.addView(head)
        sheet.addView(buildNoteEditor(doc, openPage = true, showTitle = false) { savePdfPageNote(uri, page, doc) },
            LinearLayout.LayoutParams(MATCH, 0, 1f))
        noteSheet = sheet
        content.addView(sheet)
    }


    // ----- the shared editor: free blocks, no imposed shape -----
    // A note is a list of user-added blocks (question / step / note,
    // any order). Each block: type chip on top (tap to change), free
    // text or a matrix grid, insert buttons (matrix / calculator /
    // converter), drag handle to reorder, long-press menu.
    private fun buildNoteEditor(doc: NoteDoc, openPage: Boolean = false,
                                showTitle: Boolean = openPage,
                                save: () -> Unit): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(0, dp(6), 0, dp(40))
        }
        scroll.addView(col)
        lateinit var render: () -> Unit
        // Undo for text/blocks (drawing removed from notes): snapshot
        // title/body/blocks before each structural change.
        val undoStack = mutableListOf<String>()
        fun snapshot(): String = JSONObject().apply {
            put("title", doc.title); put("body", doc.body)
            put("blocks", JSONArray(doc.blocks.map { stepToJson(it) }))
        }.toString()
        fun pushUndo() {
            undoStack.add(snapshot())
            if (undoStack.size > 30) undoStack.removeAt(0)
        }
        // Typing undo: snapshot before a burst of typing. A burst is
        // continuous typing; only a >4s pause since the LAST change
        // starts a new burst (not 4s since the burst began, which split
        // slow continuous typing into partial undos).
        var lastTextChange = 0L
        var applyingUndo = false
        fun pushTextUndo() {
            if (applyingUndo) return
            val now = System.currentTimeMillis()
            if (now - lastTextChange > 4000) pushUndo()
            lastTextChange = now
        }
        fun doUndo() {
            if (undoStack.isEmpty()) { toast(L.t("Nothing to undo")); return }
            val o = JSONObject(undoStack.removeAt(undoStack.size - 1))
            doc.title = o.optString("title"); doc.body = o.optString("body")
            doc.blocks.clear()
            val arr = o.optJSONArray("blocks")
            if (arr != null) for (i in 0 until arr.length())
                doc.blocks.add(stepFromJson(arr.getJSONObject(i)))
            save()
            applyingUndo = true
            render()
            applyingUndo = false
            lastTextChange = 0L
        }
        // Persistent open-page views (survive block re-renders).
        val titleField = EditText(this).apply {
            setText(doc.title)
            hint = L.t("Title")
            textSize = 26f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); setHintTextColor(textDim)
            background = null; setSingleLine(true)
            setPaddingRelative(dp(4), dp(10), dp(4), dp(2))
            addTextChangedListener(simpleWatcher { pushTextUndo(); doc.title = it; save() })
        }
        val bodyField = EditText(this).apply {
            setText(doc.body)
            hint = L.t("Write freely…")
            textSize = 17f; setTextColor(textMain); setHintTextColor(textDim)
            background = null; setSingleLine(false); minLines = 4
            gravity = Gravity.TOP
            setPaddingRelative(dp(4), dp(8), dp(4), dp(8))
            addTextChangedListener(simpleWatcher { pushTextUndo(); doc.body = it; save() })
        }

        fun typeName(type: String): String = L.t(when (type) {
            "question" -> "Question"
            "step" -> "Step"
            else -> "Note"
        })
        fun addBlock(after: Int, block: NoteStep) {
            pushUndo()
            doc.blocks.add((after + 1).coerceIn(0, doc.blocks.size), block)
            save(); render()
        }
        fun pickType(then: (String) -> Unit) {
            AlertDialog.Builder(this, R.style.OrbitDialog)
                .setTitle(L.t("Block type"))
                .setItems(arrayOf(L.t("Question"), L.t("Step"), L.t("Note"))) {
                        _, which ->
                    then(listOf("question", "step", "note")[which])
                }.show()
        }
        fun blockMenu(index: Int) {
            val block = doc.blocks[index]
            val items = mutableListOf(L.t("Delete block"),
                L.t("Duplicate block"), L.t("Copy block"))
            items.add(L.t(if (block.matrix) "Convert to text"
                else "Convert to matrix"))
            if (block.matrix) items.add(L.t("Calculate"))
            AlertDialog.Builder(this, R.style.OrbitDialog)
                .setItems(items.toTypedArray()) { _, which ->
                    when (which) {
                        0 -> {
                            pushUndo()
                            val removed = doc.blocks.removeAt(index)
                            save(); render()
                            showUndoBar(L.t("Block deleted")) {
                                doc.blocks.add(
                                    index.coerceAtMost(doc.blocks.size), removed)
                                save(); render()
                            }
                        }
                        1 -> {
                            pushUndo()
                            doc.blocks.add(index + 1,
                                stepFromJson(stepToJson(block)))
                            save(); render()
                        }
                        2 -> {
                            val clip = getSystemService(
                                android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            val text = if (block.matrix)
                                block.rows.joinToString("\n") {
                                    it.joinToString("  ")
                                }
                            else block.text
                            clip.setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    "block", text))
                            toast("Copied")
                        }
                        3 -> {
                            pushUndo()
                            val before = stepFromJson(stepToJson(block))
                            if (block.matrix) {
                                block.matrix = false
                                block.text = block.rows.joinToString("\n") {
                                    it.joinToString("  ")
                                }
                                block.rows = mutableListOf()
                            } else {
                                block.matrix = true
                                block.rows = block.text.lines()
                                    .filter { it.isNotBlank() }
                                    .map { line ->
                                        line.trim().split(Regex("[\\s,]+"))
                                            .toMutableList()
                                    }.toMutableList()
                                if (block.rows.isEmpty())
                                    block.rows = mutableListOf(
                                        mutableListOf("", ""),
                                        mutableListOf("", ""))
                                val width = block.rows.maxOf { it.size }
                                block.rows.forEach {
                                    while (it.size < width) it.add("")
                                }
                                block.text = ""
                            }
                            save(); render()
                            showUndoBar(L.t("Block converted")) {
                                doc.blocks[index] = before; save(); render()
                            }
                        }
                        4 -> showCalculator(doc, block) { save(); render() }
                    }
                }.show()
        }

        render = {
            col.removeAllViews()
            if (openPage) {
                if (titleField.text.toString() != doc.title)
                    titleField.setText(doc.title)
                if (bodyField.text.toString() != doc.body)
                    bodyField.setText(doc.body)
                if (showTitle) col.addView(titleField)
                col.addView(bodyField)
                if (doc.imageUri.isNotEmpty()) {
                    val iv = android.widget.ImageView(this).apply {
                        adjustViewBounds = true
                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams(
                            MATCH, WRAP).apply { topMargin = dp(8) }
                    }
                    Thread {
                        val bmp = try {
                            contentResolver.openInputStream(
                                Uri.parse(doc.imageUri))?.use {
                                android.graphics.BitmapFactory.decodeStream(it)
                            }
                        } catch (e: Exception) { null }
                        if (bmp != null) runOnUiThread {
                            iv.setImageBitmap(bmp)
                        }
                    }.start()
                    col.addView(iv)
                }
                for (att in doc.attachments) {
                    col.addView(cardView(att.name.ifEmpty { L.t("Shared file") },
                        att.mime.ifEmpty { L.t("Tap to open") },
                        if (att.mime == "application/pdf") "▤" else "⎘") {
                        openAttachment(doc, att)
                    })
                }
            } else if (doc.blocks.isEmpty()) {
                col.addView(hint("Empty note. Tap + to add a block."))
            }
            doc.blocks.forEachIndexed { index, block ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(card, dp(14))
                    setPaddingRelative(dp(12), dp(8), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                        topMargin = dp(8)
                    }
                }
                // Header: type chip (tap changes), label, drag, menu.
                val head = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                head.addView(chip(typeName(block.type),
                    block.type == "question") {
                    pickType { type ->
                        block.type = type; save(); render()
                    }
                })
                if (block.label.isNotEmpty()) {
                    if (hasFraction(block.label))
                        head.addView(mathLine(block.label, 13f, textDim))
                    else head.addView(TextView(this).apply {
                        text = block.label; textSize = 13f
                        setTextColor(textDim)
                        setPaddingRelative(dp(8), 0, 0, 0)
                    })
                }
                head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                // Drag handle: drag up/down past a neighbour to swap.
                var dragStartY = 0f
                head.addView(TextView(this).apply {
                    text = "⠿"; textSize = 18f; setTextColor(textDim)
                    setPaddingRelative(dp(10), dp(2), dp(10), dp(2))
                    contentDescription = L.t("Drag to reorder")
                    setOnTouchListener { _, ev ->
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                dragStartY = ev.rawY; true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val dy = ev.rawY - dragStartY
                                val step = dp(90)
                                if (dy > step && index < doc.blocks.size - 1) {
                                    val tmp = doc.blocks[index]
                                    doc.blocks[index] = doc.blocks[index + 1]
                                    doc.blocks[index + 1] = tmp
                                    dragStartY = ev.rawY
                                    save(); render()
                                } else if (dy < -step && index > 0) {
                                    val tmp = doc.blocks[index]
                                    doc.blocks[index] = doc.blocks[index - 1]
                                    doc.blocks[index - 1] = tmp
                                    dragStartY = ev.rawY
                                    save(); render()
                                }
                                true
                            }
                            else -> true
                        }
                    }
                })
                head.addView(TextView(this).apply {
                    text = "⋯"; textSize = 18f; setTextColor(textDim)
                    setPaddingRelative(dp(10), dp(2), dp(6), dp(2))
                    setOnClickListener { blockMenu(index) }
                })
                card.addView(head)
                if (block.matrix && block.label == "System") {
                    card.addView(systemBlockView(block, { save() }, { render() }) { text ->
                        addBlock(index, NoteStep(type = "step",
                            label = "Solution", text = text))
                    })
                } else if (block.matrix) {
                    card.addView(matrixGrid(block) { save() })
                    val sizeRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    sizeRow.addView(chip("＋ " + L.t("Row"), false) {
                        if (block.rows.size < 5) {
                            block.rows.add(MutableList(
                                block.rows.firstOrNull()?.size ?: 2) { "" })
                            save(); render()
                        }
                    })
                    sizeRow.addView(chip("− " + L.t("Row"), false) {
                        if (block.rows.size > 1) {
                            block.rows.removeAt(block.rows.size - 1)
                            save(); render()
                        }
                    })
                    sizeRow.addView(chip("＋ " + L.t("Column"), false) {
                        if ((block.rows.firstOrNull()?.size ?: 0) < 5) {
                            block.rows.forEach { it.add("") }
                            save(); render()
                        }
                    })
                    sizeRow.addView(chip("− " + L.t("Column"), false) {
                        if ((block.rows.firstOrNull()?.size ?: 0) > 1) {
                            block.rows.forEach { it.removeAt(it.size - 1) }
                            save(); render()
                        }
                    })
                    card.addView(sizeRow)
                } else if (block.label == "Solution") {
                    val solCol = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = View.LAYOUT_DIRECTION_LTR
                    }
                    for (line in block.text.lines())
                        solCol.addView(mathLine(line, 15f, textMain))
                    card.addView(solCol)
                } else if (block.text.startsWith("det =") &&
                        hasFraction(block.text)) {
                    card.addView(mathLine(block.text, 17f, textMain, bold = true))
                } else {
                    card.addView(EditText(this).apply {
                        setText(block.text)
                        hint = when (block.type) {
                            "question" -> L.t("Write the question…")
                            "step" -> L.t("Write the step…")
                            else -> L.t("Write…")
                        }
                        textSize = if (block.type == "question") 17f else 15f
                        if (block.type == "question")
                            typeface = Typeface.DEFAULT_BOLD
                        setTextColor(textMain); setHintTextColor(textDim)
                        background = null
                        setPaddingRelative(dp(2), dp(8), dp(2), dp(6))
                        setSingleLine(false)
                        addTextChangedListener(simpleWatcher {
                            pushTextUndo(); block.text = it; save()
                        })
                    })
                }
                // Insert tools into / after this block, any block.
                val insertRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPaddingRelative(0, dp(4), 0, 0)
                }
                insertRow.addView(chip("▦ " + L.t("Matrix"), false) {
                    addBlock(index, NoteStep(type = block.type, matrix = true,
                        rows = mutableListOf(mutableListOf("", ""),
                            mutableListOf("", ""))))
                })
                insertRow.addView(chip("∑ " + L.t("Calculator"), false) {
                    if (block.matrix) {
                        showCalculator(doc, block) { save(); render() }
                    } else {
                        showCalcInsert { text ->
                            block.text = listOf(block.text, text)
                                .filter { it.isNotBlank() }.joinToString("\n")
                            save(); render()
                        }
                    }
                })
                insertRow.addView(chip("x₁ " + L.t("System"), false) {
                    addBlock(index, systemBlock())
                })
                insertRow.addView(chip("⇄ " + L.t("Converter"), false) {
                    showConverter { text ->
                        addBlock(index, NoteStep(type = "step", text = text))
                    }
                })
                card.addView(hScroll(insertRow))
                card.setOnLongClickListener { blockMenu(index); true }
                col.addView(card)
            }
            // + under the note: choose a type, adds an empty block.
            val addBtn = TextView(this).apply {
                text = "＋  " + L.t("Add block")
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(textDim)
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), cardStroke)
                }
                setPaddingRelative(0, dp(14), 0, dp(14))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    topMargin = dp(14)
                }
                setOnClickListener {
                    pickType { type ->
                        addBlock(doc.blocks.size - 1, NoteStep(type = type))
                    }
                }
            }
            if (!openPage) col.addView(addBtn)
        }
        render()
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        if (openPage) {
            // Bottom toolbar: writing/blocks/tools only, no drawing.
            // optional block inserts after. Nothing is forced.
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(card, dp(16))
                setPaddingRelative(dp(8), dp(6), dp(8), dp(6))
            }
            bar.addView(chip("↩ " + L.t("Undo"), false) { doUndo() })
            bar.addView(chip("＋ " + L.t("Add block"), false) {
                pickType { type ->
                    addBlock(doc.blocks.size - 1, NoteStep(type = type))
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            })
            bar.addView(chip("▦ " + L.t("Matrix"), false) {
                addBlock(doc.blocks.size - 1, NoteStep(matrix = true,
                    rows = mutableListOf(mutableListOf("", ""),
                        mutableListOf("", ""))))
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            })
            bar.addView(chip("∑ " + L.t("Calculator"), false) {
                showCalcInsert { text ->
                    addBlock(doc.blocks.size - 1,
                        NoteStep(type = "step", text = text))
                }
            })
            bar.addView(chip("x₁ " + L.t("System"), false) {
                addBlock(doc.blocks.size - 1, systemBlock())
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            })
            bar.addView(chip("⇄ " + L.t("Converter"), false) {
                showConverter { text ->
                    addBlock(doc.blocks.size - 1,
                        NoteStep(type = "step", text = text))
                }
            })
            root.addView(hScroll(bar).apply {
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    topMargin = dp(8)
                }
            })
        }
        return root
    }

    /** Small calculator dialog; inserts "expr = result" into a block. */
    private fun showCalcInsert(pin: (String) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(20), dp(12), dp(20), dp(4))
        }
        val input = EditText(this).apply {
            hint = "7 × (3 + 4)"
            textSize = 18f; setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(12))
            setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val out = TextView(this).apply {
            textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            setPaddingRelative(0, dp(12), 0, 0)
        }
        fun refresh() {
            val v = ExprParser(input.text.toString()
                .replace('*', '×').replace('/', '÷').replace('-', '−')).parse()
            out.text = if (v == null) "" else "= " +
                if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15)
                    v.toLong().toString()
                else String.format(java.util.Locale.US, "%.10g", v).trimEnd('0').trimEnd('.')
        }
        input.addTextChangedListener(simpleWatcher { refresh() })
        box.addView(input); box.addView(out)
        AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(L.t("Calculator"))
            .setView(box)
            .setNegativeButton(L.t("Close"), null)
            .setPositiveButton(L.t("Insert")) { _, _ ->
                val expr = input.text.toString().trim()
                if (expr.isNotEmpty() && out.text.isNotEmpty())
                    pin("$expr ${out.text}")
            }.show()
    }

    private fun simpleWatcher(onChange: (String) -> Unit) =
        object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                onChange(s?.toString() ?: "")
            }
        }

    private fun matrixGrid(step: NoteStep, save: () -> Unit): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        wrap.addView(TextView(this).apply {
            text = "["; textSize = 30f; setTextColor(accent)
        })
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        step.rows.forEachIndexed { r, row ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            row.forEachIndexed { c, value ->
                if (hasFraction(value.trim())) {
                    line.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        background = rounded(card, dp(8))
                        layoutParams = LinearLayout.LayoutParams(dp(56), WRAP)
                            .apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
                        setPaddingRelative(0, dp(4), 0, dp(4))
                        addView(mathLine(value.trim(), 15f, textMain))
                        setOnClickListener {
                            textDialog("Matrix", "0", value) { raw ->
                                if (r < step.rows.size &&
                                        c < step.rows[r].size) {
                                    step.rows[r][c] = raw.trim(); save()
                                    // Rebuild editor to show stacked form.
                                    (parent?.parent?.parent?.parent as? View)
                                        ?.let { }
                                }
                            }
                        }
                    })
                } else line.addView(EditText(this).apply {
                    setText(value)
                    hint = "0"; textSize = 15f; gravity = Gravity.CENTER
                    setTextColor(textMain); setHintTextColor(textDim)
                    background = rounded(card, dp(8))
                    setSingleLine(true)
                    inputType = android.text.InputType.TYPE_CLASS_TEXT
                    layoutParams = LinearLayout.LayoutParams(dp(56), WRAP).apply {
                        setMargins(dp(2), dp(2), dp(2), dp(2))
                    }
                    addTextChangedListener(simpleWatcher {
                        if (r < step.rows.size && c < step.rows[r].size) {
                            step.rows[r][c] = it; save()
                        }
                    })
                })
            }
            grid.addView(line)
        }
        wrap.addView(grid)
        wrap.addView(TextView(this).apply {
            text = "]"; textSize = 30f; setTextColor(accent)
        })
        return wrap
    }

    // ----- number base converter -----
    private fun showConverter(pin: (String) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(20), dp(12), dp(20), dp(4))
        }
        val input = EditText(this).apply {
            hint = L.t("Number, e.g. 25 or -25")
            setSingleLine(true)
            setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(14))
            setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
        }
        var fromBase = 10
        val result = TextView(this).apply {
            textSize = 15f; setTextColor(textMain)
            typeface = Typeface.MONOSPACE
            setPaddingRelative(0, dp(12), 0, dp(6))
        }
        lateinit var refresh: () -> Unit
        val baseRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun rebuildBaseRow() {
            baseRow.removeAllViews()
            for ((label, base) in listOf("BIN" to 2, "OCT" to 8,
                    "DEC" to 10, "HEX" to 16)) {
                baseRow.addView(chip(label, fromBase == base) {
                    fromBase = base; rebuildBaseRow(); refresh()
                })
            }
        }
        refresh = refresh@{
            val raw = input.text.toString().trim().replace(" ", "")
            if (raw.isEmpty()) { result.text = ""; return@refresh }
            val neg = raw.startsWith("-")
            val digits = raw.removePrefix("-").removePrefix("+")
            val value = try {
                java.lang.Long.parseLong(digits, fromBase)
            } catch (e: Exception) { null }
            if (value == null) {
                result.text = L.t("Not a valid number in this base")
                return@refresh
            }
            val v = if (neg) -value else value
            fun signed(base: Int): String {
                val s = java.lang.Long.toString(kotlin.math.abs(v), base).uppercase()
                return if (v < 0) "-$s" else s
            }
            fun twos(bits: Int): String {
                val mask = (1L shl bits) - 1
                return java.lang.Long.toBinaryString(v and mask)
                    .padStart(bits, '0')
            }
            result.text = listOf(
                "DEC  $v",
                "BIN  ${signed(2)}",
                "OCT  ${signed(8)}",
                "HEX  ${signed(16)}",
                "2's complement 8-bit   ${twos(8)}",
                "2's complement 16-bit  ${twos(16)}"
            ).joinToString("\n")
        }
        input.addTextChangedListener(simpleWatcher { refresh() })
        rebuildBaseRow()
        box.addView(input); box.addView(baseRow); box.addView(result)
        AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(L.t("Converter"))
            .setView(box)
            .setPositiveButton(L.t("Pin as step")) { _, _ ->
                if (result.text.isNotEmpty() &&
                    result.text != L.t("Not a valid number in this base"))
                    pin(result.text.toString())
            }
            .setNegativeButton(L.t("Close"), null)
            .show()
    }

    // ----- matrix calculator -----
    private fun showCalculator(doc: NoteDoc, step: NoteStep,
                               done: () -> Unit) {
        val m = matrixValues(step)
        if (m == null || m.isEmpty()) {
            toast("Matrix has a value that is not a number")
            return
        }
        val ops = arrayOf("det", "inverse", "transpose", "scalar ×",
            "add", "subtract", "multiply")
        AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(L.t("Calculator"))
            .setItems(ops.map { L.t(it) }.toTypedArray()) { _, which ->
                fun impossible(msg: String) {
                    AlertDialog.Builder(this,
                        R.style.OrbitDialog)
                        .setTitle(L.t("Calculator")).setMessage(L.t(msg))
                        .setPositiveButton(L.t("Close"), null).show()
                }
                fun addResult(s: NoteStep) {
                    doc.blocks.add(doc.blocks.indexOf(step) + 1, s); done()
                }
                val rows = m.size; val cols = m[0].size
                when (which) {
                    0 -> if (rows != cols) impossible(
                            "Determinant needs a square matrix")
                        else addResult(NoteStep(text = "det = ${detOf(m)}"))
                    1 -> when {
                        rows != cols -> impossible("Inverse needs a square matrix")
                        detOf(m).isZero() -> impossible(
                            "No inverse: determinant is zero (singular matrix)")
                        else -> inverseOf(m)?.let {
                            addResult(resultStep("inverse", it))
                        } ?: impossible("No inverse: determinant is zero (singular matrix)")
                    }
                    2 -> addResult(resultStep("transpose",
                        List(cols) { c -> List(rows) { r -> m[r][c] } }))
                    3 -> textDialog("Multiply by", "Number", "") { raw ->
                        val k = Frac.parse(raw)
                        if (k == null) toast("Not a number")
                        else addResult(resultStep("× $k",
                            m.map { row -> row.map { it * k } }))
                    }
                    else -> {
                        val others = doc.blocks.filter {
                            it.matrix && it !== step
                        }
                        if (others.isEmpty()) {
                            impossible("Add another matrix step first")
                            return@setItems
                        }
                        val names = others.mapIndexed { i, s ->
                            s.label.ifEmpty { L.t("Matrix") + " ${i + 1}" } +
                                " (${s.rows.size}×${s.rows.firstOrNull()?.size ?: 0})"
                        }
                        AlertDialog.Builder(this,
                            R.style.OrbitDialog)
                            .setTitle(L.t(ops[which]))
                            .setItems(names.toTypedArray()) { _, w ->
                                val b = matrixValues(others[w])
                                if (b == null || b.isEmpty()) {
                                    toast("Matrix has a value that is not a number")
                                    return@setItems
                                }
                                when (which) {
                                    4, 5 -> if (b.size != rows || b[0].size != cols)
                                        impossible("Add/subtract needs the same size")
                                    else addResult(resultStep(
                                        if (which == 4) "A + B" else "A − B",
                                        m.mapIndexed { r, row ->
                                            row.mapIndexed { c, v ->
                                                if (which == 4) v + b[r][c]
                                                else v - b[r][c]
                                            }
                                        }))
                                    6 -> if (cols != b.size)
                                        impossible("Multiply needs columns of A = rows of B")
                                    else addResult(resultStep("A × B",
                                        List(rows) { r ->
                                            List(b[0].size) { c ->
                                                var sum = Frac(0)
                                                for (k in 0 until cols)
                                                    sum += m[r][k] * b[k][c]
                                                sum
                                            }
                                        }))
                                }
                            }.show()
                    }
                }
            }.show()
    }

    // ---------- System of equations (unknowns solver) ----------
    // Augmented matrix [A|b], unknowns named x1..xn (renamable).
    // Gaussian elimination to RREF with exact fractions, steps in the
    // sheet's style (R2 = R2 - 2R1), classified unique / infinite
    // (free variables) / no solution. No library.
    private class SystemResult(
        val lines: List<String>,
        // (heading or operation, matrix rows or null, isSolution)
        val parts: List<Triple<String, List<List<Frac>>?, Boolean>> =
            lines.map { Triple(it, null, false) }
    )

    /** A real matrix: square brackets, aligned columns, stacked
     *  fractions, optional separator before the last column. */
    private inner class MatrixView(
        private val rows: List<List<Frac>>,
        private val separator: Boolean = true
    ) : View(this@MainActivity) {
        private val paint = Paint().apply {
            isAntiAlias = true; color = textMain
            textSize = 16f * resources.displayMetrics.scaledDensity
        }
        private val fracPaint = Paint(paint).apply {
            textSize = paint.textSize * 0.8f
        }
        private val linePaint = Paint().apply {
            isAntiAlias = true; color = textMain
            strokeWidth = max(1.2f, paint.textSize * 0.06f)
        }
        private val dimPaint = Paint(linePaint).apply { color = textDim }
        private fun cellW(f: Frac): Float =
            if (f.d == 1L) paint.measureText(f.n.toString())
            else max(fracPaint.measureText(f.n.toString()),
                fracPaint.measureText(f.d.toString())) +
                paint.textSize * 0.4f
        private val cols = rows.maxOfOrNull { it.size } ?: 0
        private val colW = (0 until cols).map { c ->
            rows.maxOfOrNull { if (c < it.size) cellW(it[c]) else 0f } ?: 0f
        }
        private val rowH = paint.textSize * 2.1f
        private val gap = paint.textSize * 0.9f
        private val bracketW = paint.textSize * 0.55f
        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = bracketW * 2 + colW.sum() +
                gap * (cols - 1).coerceAtLeast(0) + paint.textSize * 0.6f
            val h = rowH * rows.size + paint.textSize * 0.5f
            setMeasuredDimension(
                resolveSize(w.toInt() + paddingLeft + paddingRight, wSpec),
                resolveSize(h.toInt() + paddingTop + paddingBottom, hSpec))
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val top = paddingTop + paint.textSize * 0.25f
            val bottom = top + rowH * rows.size
            val left = paddingLeft + paint.textSize * 0.3f
            val right = left + bracketW * 2 + colW.sum() +
                gap * (cols - 1).coerceAtLeast(0)
            // Square brackets.
            val tick = paint.textSize * 0.38f
            canvas.drawLine(left, top, left, bottom, linePaint)
            canvas.drawLine(left, top, left + tick, top, linePaint)
            canvas.drawLine(left, bottom, left + tick, bottom, linePaint)
            canvas.drawLine(right, top, right, bottom, linePaint)
            canvas.drawLine(right - tick, top, right, top, linePaint)
            canvas.drawLine(right - tick, bottom, right, bottom, linePaint)
            val fm = paint.fontMetrics
            val ffm = fracPaint.fontMetrics
            for ((ri, row) in rows.withIndex()) {
                val cy = top + rowH * ri + rowH / 2f
                var x = left + bracketW
                for ((ci, f) in row.withIndex()) {
                    val w = colW[ci]
                    if (f.d == 1L) {
                        val t = f.n.toString()
                        canvas.drawText(t, x + (w - paint.measureText(t)) / 2f,
                            cy - (fm.ascent + fm.descent) / 2f, paint)
                    } else {
                        val nw = fracPaint.measureText(f.n.toString())
                        val dw = fracPaint.measureText(f.d.toString())
                        val fw = max(nw, dw) + paint.textSize * 0.35f
                        val fx = x + (w - fw) / 2f
                        canvas.drawText(f.n.toString(),
                            fx + (fw - nw) / 2f,
                            cy - paint.textSize * 0.13f -
                                (ffm.ascent + ffm.descent) / 2f -
                                fracPaint.textSize * 0.42f, fracPaint)
                        canvas.drawLine(fx, cy, fx + fw, cy, linePaint)
                        canvas.drawText(f.d.toString(),
                            fx + (fw - dw) / 2f,
                            cy + paint.textSize * 0.13f -
                                (ffm.ascent + ffm.descent) / 2f +
                                fracPaint.textSize * 0.42f, fracPaint)
                    }
                    x += w + gap
                    if (separator && ci == cols - 2 && cols > 1) {
                        val sx = x - gap / 2f
                        canvas.drawLine(sx, top + paint.textSize * 0.2f,
                            sx, bottom - paint.textSize * 0.2f, dimPaint)
                    }
                }
            }
        }
    }

    private fun solveSystem(
        names: List<String>,
        augIn: List<List<Frac>>
    ): SystemResult {
        val lines = mutableListOf<String>()
        val parts = mutableListOf<Triple<String, List<List<Frac>>?, Boolean>>()
        fun addLine(t: String, sol: Boolean = false) {
            lines.add(t); parts.add(Triple(t, null, sol))
        }
        fun addMatrix(heading: String, rs: List<List<Frac>>) {
            lines.add(heading)
            rs.forEach { lines.add("[ " + it.joinToString("  ") + " ]") }
            parts.add(Triple(heading, rs.map { it.toList() }, false))
        }
        val rows = augIn.map { it.toMutableList() }.toMutableList()
        val m = rows.size
        val n = names.size
        if (m == 0 || n == 0) return SystemResult(listOf(L.t("Empty system")))
        fun fmtRow(r: List<Frac>) = r.joinToString("  ") { it.toString() }
        addMatrix(L.t("Augmented matrix [A|b]:"), rows)
        val pivotColOfRow = mutableListOf<Int>()
        var r = 0
        for (c in 0 until n) {
            if (r >= m) break
            var piv = -1
            for (i in r until m) if (rows[i][c].n != 0L) { piv = i; break }
            if (piv < 0) continue
            if (piv != r) {
                val tmp = rows[r]; rows[r] = rows[piv]; rows[piv] = tmp
                addLine("R${r + 1} ↔ R${piv + 1}")
            }
            val pv = rows[r][c]
            if (pv != Frac(1)) {
                for (j in c..n) rows[r][j] = rows[r][j] / pv
                addLine("R${r + 1} = " + (Frac(1) / pv).toString() + "R${r + 1}")
            }
            for (i in 0 until m) {
                if (i == r) continue
                val factor = rows[i][c]
                if (factor.n == 0L) continue
                for (j in c..n) rows[i][j] = rows[i][j] - factor * rows[r][j]
                val sign = if (factor.n < 0) "+" else "-"
                val mag = if (factor.n < 0) -factor else factor
                addLine("R${i + 1} = R${i + 1} $sign " +
                    (if (mag == Frac(1)) "" else "$mag") + "R${r + 1}")
            }
            pivotColOfRow.add(c)
            r++
        }
        addMatrix(L.t("Reduced form:"), rows)
        // No solution: 0 = nonzero.
        for (row in rows) {
            if ((0 until n).all { row[it].n == 0L } && row[n].n != 0L) {
                addLine(L.t("No solution") + " (0 = ${row[n]})", true)
                return SystemResult(lines, parts)
            }
        }
        val pivotCols = pivotColOfRow.toSet()
        val freeCols = (0 until n).filter { it !in pivotCols }
        if (freeCols.isEmpty()) {
            addLine(L.t("Unique solution:"), true)
            for ((rowIdx, c) in pivotColOfRow.withIndex())
                addLine("${names[c]} = ${rows[rowIdx][n]}", true)
        } else {
            addLine(L.t("Infinite solutions") + " — " +
                L.t("free variable") + ": " +
                freeCols.joinToString(", ") { names[it] }, true)
            for ((rowIdx, c) in pivotColOfRow.withIndex()) {
                val sb = StringBuilder("${names[c]} = ${rows[rowIdx][n]}")
                for (f in freeCols) {
                    val coef = rows[rowIdx][f]
                    if (coef.n == 0L) continue
                    val neg = -coef
                    sb.append(if (neg.n < 0) " - " else " + ")
                    val mag = if (neg.n < 0) -neg else neg
                    if (mag != Frac(1)) sb.append(mag)
                    sb.append(names[f])
                }
                addLine(sb.toString(), true)
            }
            for (f in freeCols) addLine("${names[f]} = " + L.t("free"), true)
        }
        return SystemResult(lines, parts)
    }

    /** Parse lines like "2x1 + 3x2 = 7" / "x - y = 1" into names + [A|b]. */
    private fun parseEquations(
        text: String
    ): Pair<List<String>, List<List<Frac>>>? {
        val eqLines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (eqLines.isEmpty()) return null
        val names = mutableListOf<String>()
        val parsed = mutableListOf<Pair<Map<String, Frac>, Frac>>()
        val termRe = Regex("""([+-]?)\s*(\d+(?:\.\d+)?(?:/\d+)?)?\s*([A-Za-z][A-Za-z0-9]*)?""")
        for (line in eqLines) {
            val sides = line.split("=")
            if (sides.size != 2) return null
            val coef = mutableMapOf<String, Frac>()
            var constant = Frac(0)
            fun side(s: String, signMul: Long): Boolean {
                val cleaned = s.replace("−", "-").replace(" ", "")
                if (cleaned.isEmpty()) return false
                var idx = 0
                while (idx < cleaned.length) {
                    val m = termRe.matchAt(cleaned, idx) ?: return false
                    if (m.value.isEmpty()) return false
                    val sign = if (m.groupValues[1] == "-") -1L else 1L
                    val numStr = m.groupValues[2]
                    val varName = m.groupValues[3]
                    if (varName.isEmpty() && numStr.isEmpty()) return false
                    val value = (if (numStr.isEmpty()) Frac(1)
                        else Frac.parse(numStr) ?: return false) *
                        Frac(sign * signMul)
                    if (varName.isEmpty()) {
                        constant += value
                    } else {
                        if (varName !in names) names.add(varName)
                        coef[varName] = (coef[varName] ?: Frac(0)) + value
                    }
                    idx = m.range.last + 1
                }
                return true
            }
            if (!side(sides[0], 1)) return null
            if (!side(sides[1], -1)) return null
            // constant holds LHS-RHS constants; b = -constant
            parsed.add(coef to -constant)
        }
        // Order x1, x2, ... naturally when names follow that shape.
        val sorted = names.sortedWith(compareBy(
            { it.filter { ch -> !ch.isDigit() } },
            { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }))
        val aug = parsed.map { (coef, b) ->
            sorted.map { coef[it] ?: Frac(0) } + b
        }
        return sorted to aug
    }

    private fun systemBlock(): NoteStep = NoteStep(
        type = "step", matrix = true, label = "System",
        text = "x1,x2,x3",
        rows = mutableListOf(
            mutableListOf("1", "1", "1", "6"),
            mutableListOf("2", "5", "5", "-4"),
            mutableListOf("2", "3", "4", "0")))

    /** Editor body for a system block: names, [A|b] grid, text input, solve. */
    private fun systemBlockView(
        block: NoteStep, save: () -> Unit, render: () -> Unit,
        onSaveSteps: ((String) -> Unit)? = null
    ): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val names = block.text.split(",").map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("x1", "x2", "x3") }
        wrap.addView(TextView(this).apply {
            text = L.t("Unknowns") + ": " + names.joinToString(", ") +
                "   ·   " + L.t("last column is b")
            textSize = 13f; setTextColor(textDim)
            setPaddingRelative(0, dp(6), 0, dp(4))
            setOnClickListener {
                textDialog("Unknowns", "x1,x2,x3", names.joinToString(",")) {
                    block.text = it; save(); render()
                }
            }
        })
        wrap.addView(matrixGrid(block) { save() })
        val sizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        sizeRow.addView(chip("＋ " + L.t("Equation"), false) {
            if (block.rows.size < 6) {
                block.rows.add(MutableList(
                    block.rows.firstOrNull()?.size ?: 4) { "" })
                save(); render()
            }
        })
        sizeRow.addView(chip("− " + L.t("Equation"), false) {
            if (block.rows.size > 1) {
                block.rows.removeAt(block.rows.size - 1); save(); render()
            }
        })
        sizeRow.addView(chip("＋ " + L.t("Unknown"), false) {
            val cols = block.rows.firstOrNull()?.size ?: 0
            if (cols < 7) {
                block.rows.forEach { it.add(it.size - 1, "") }
                val ns = names + "x${names.size + 1}"
                block.text = ns.joinToString(",")
                save(); render()
            }
        })
        sizeRow.addView(chip("− " + L.t("Unknown"), false) {
            val cols = block.rows.firstOrNull()?.size ?: 0
            if (cols > 2) {
                block.rows.forEach { it.removeAt(it.size - 2) }
                block.text = names.dropLast(1).joinToString(",")
                save(); render()
            }
        })
        wrap.addView(hScroll(sizeRow))
        val out = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(0, dp(8), 0, dp(4))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        var lastResult: SystemResult? = null
        fun setOut(result: SystemResult) {
            lastResult = result
            out.removeAllViews()
            for ((label, matrix, sol) in result.parts) {
                if (matrix != null) {
                    out.addView(TextView(this).apply {
                        text = label; textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(textDim)
                        setPaddingRelative(0, dp(8), 0, dp(2))
                    })
                    out.addView(MatrixView(matrix))
                } else {
                    out.addView(mathLine(label, if (sol) 17f else 15f,
                        if (sol) textMain else textDim, bold = sol))
                }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPaddingRelative(0, dp(8), 0, 0)
            }
            row.addView(chip("⧉ " + L.t("Copy solution"), false) {
                val cm = getSystemService(
                    android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "Orbit", result.lines.joinToString("\n")))
                toast("Copied")
            })
            if (onSaveSteps != null)
                row.addView(chip("＋ " + L.t("Save steps as block"), false) {
                    onSaveSteps.invoke(result.lines.joinToString("\n"))
                })
            out.addView(row)
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        btnRow.addView(chip("∑ " + L.t("Solve"), true) {
            val aug = block.rows.map { row ->
                row.map { Frac.parse(it.ifBlank { "0" }) }
            }
            if (aug.any { row -> row.any { it == null } }) {
                setOut(SystemResult(listOf(L.t("Numbers only, fractions are fine."))))
            } else {
                val ns = names.take((block.rows.firstOrNull()?.size ?: 1) - 1)
                setOut(solveSystem(ns,
                    aug.map { row -> row.map { it!! } }))
            }
        })
        btnRow.addView(chip("⌨ " + L.t("Type equations"), false) {
            val box = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(dp(20), dp(12), dp(20), dp(4))
            }
            val input = EditText(this@MainActivity).apply {
                hint = "2x1 + 3x2 = 7\nx1 - x2 = 1"
                textSize = 16f; setTextColor(textMain)
                setHintTextColor(textDim)
                background = rounded(card, dp(12))
                setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
                minLines = 3
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            box.addView(input)
            AlertDialog.Builder(this@MainActivity, R.style.OrbitDialog)
                .setTitle(L.t("Type equations"))
                .setView(box)
                .setNegativeButton(L.t("Close"), null)
                .setPositiveButton(L.t("Solve")) { _, _ ->
                    val parsed = parseEquations(input.text.toString())
                    if (parsed == null) {
                        toast("Could not read those equations")
                    } else {
                        block.text = parsed.first.joinToString(",")
                        block.rows = parsed.second.map { row ->
                            row.map { it.toString() }.toMutableList()
                        }.toMutableList()
                        save(); render()
                    }
                }.show()
        })
        wrap.addView(btnRow)
        wrap.addView(out)
        return wrap
    }

    // ---------- Calculator tool ----------
    private var calcMemory = 0.0
    private fun showCalculatorTool(initialExpr: String = "",
                                   backTo: (() -> Unit)? = null) {
        // Scale to the screen, do not scroll to reach 0: the keypad
        // rows share whatever height remains after the display and
        // history. Short screens first shrink history, then spacing
        // and text; scrolling is only a last resort on tiny heights.
        val heightDp = (resources.displayMetrics.heightPixels /
            resources.displayMetrics.density).toInt()
        // Buttons never go below ~44dp (50dp rows incl. margins).
        // Space comes from history first, then spacing/text; scroll
        // only when even that cannot fit the minimum keypad.
        val tiny = heightDp < 700
        val compact = heightDp < 880
        val histLines = when {
            heightDp >= 880 -> 3
            heightDp >= 820 -> 2
            heightDp >= 760 -> 1
            else -> 0
        }
        val col = column().apply {
            setPaddingRelative(dp(16), dp(if (compact) 8 else 16),
                dp(16), dp(if (compact) 8 else 16))
        }
        col.addView(backTitle("Calculator") {
            if (backTo != null) backTo() else showTab(1) }.apply {
            if (compact) setPaddingRelative(0, 0, 0, dp(4))
        })
        var expr = initialExpr
        var justEvaluated = false
        var deg = prefs.getBoolean("calc_deg", true)
        var inv = false
        val exprView = TextView(this).apply {
            textSize = if (compact) 16f else 18f
            setTextColor(textDim); gravity = Gravity.END
            minHeight = dp(if (compact) 0 else 28)
        }
        val resultView = TextView(this).apply {
            text = "0"
            textSize = when {
                heightDp >= 880 -> 36f
                heightDp >= 760 -> 32f
                else -> 28f
            }
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.END
            maxLines = 1; ellipsize = TextUtils.TruncateAt.START
            setPaddingRelative(0, dp(2), 0, dp(6))
        }
        val memView = TextView(this).apply {
            textSize = 13f; setTextColor(textDim)
            visibility = View.GONE
        }
        val histView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(0, dp(if (compact) 4 else 10), 0, 0)
        }
        val fracView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        fun showHistory() {
            histView.removeAllViews()
            val h = prefs.getString("calc_history", "") ?: ""
            if (h.isEmpty() || histLines == 0) return
            histView.addView(TextView(this).apply {
                text = L.t("History"); textSize = 13f; setTextColor(textDim)
            })
            for (line in h.lines().filter { it.isNotEmpty() }.take(histLines)) {
                // a÷b in history renders as a stacked fraction.
                val clean = line.replace(
                    Regex("""(\d+\.\d*?)0+(?=\s|$)"""), "$1")
                    .replace(Regex("""(\d+)\.(?=\s|$)"""), "$1")
                val math = clean.replace(
                    Regex("""(-?\d+(?:\.\d+)?)÷(-?\d+(?:\.\d+)?)""")) {
                    val a = Frac.parse(it.groupValues[1])
                    val b = Frac.parse(it.groupValues[2])
                    if (a != null && b != null && !b.isZero())
                        (a / b).toString() else it.value
                }
                histView.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    addView(mathLine(math, 14f, textDim))
                })
            }
        }
        fun showFrac(v: Double) {
            fracView.removeAllViews()
            if (v.isNaN() || v.isInfinite() ||
                v == Math.floor(v)) return
            // Exact stacked fraction when the result is a simple rational.
            var best: Frac? = null
            for (d in 2..200) {
                val n = Math.round(v * d)
                if (kotlin.math.abs(v - n.toDouble() / d) < 1e-9) {
                    best = Frac(n, d.toLong()); break
                }
            }
            best?.let {
                fracView.addView(mathLine("= $it", 20f, accent, bold = true))
            }
        }
        fun fmt(v: Double): String = when {
            v.isNaN() || v.isInfinite() -> L.t("Error")
            v == Math.floor(v) && kotlin.math.abs(v) < 1e15 -> v.toLong().toString()
            else -> {
                val raw = if (kotlin.math.abs(v) < 1e7)
                    String.format(java.util.Locale.US, "%.6f", v)
                else String.format(java.util.Locale.US, "%.6g", v)
                if (raw.contains('.') && !raw.contains('e') && !raw.contains('E'))
                    raw.trimEnd('0').trimEnd('.') else raw
            }
        }
        fun refresh() {
            exprView.text = expr
            exprView.visibility =
                if (expr.isEmpty() && compact) View.GONE else View.VISIBLE
            memView.text = if (calcMemory != 0.0) "M = ${fmt(calcMemory)}" else ""
            memView.visibility = if (calcMemory != 0.0) View.VISIBLE else View.GONE
        }
        fun evaluate(): Double? {
            val v = ExprParser(expr, deg).parse()
            if (v == null) { resultView.text = L.t("Error"); return null }
            resultView.text = fmt(v); showFrac(v)
            return v
        }
        fun press(key: String) {
            when (key) {
                "C" -> { expr = ""; resultView.text = "0" }
                "⌫" -> expr = expr.dropLast(1)
                "=" -> {
                    val before = expr
                    evaluate()?.let {
                        val line = "$before = ${fmt(it)}"
                        val old = (prefs.getString("calc_history", "") ?: "")
                            .lines().filter { l -> l.isNotEmpty() }
                        val hist = (listOf(line) + old).take(4).joinToString("\n")
                        prefs.edit().putString("calc_history", hist).apply()
                        showHistory()
                        expr = fmt(it); justEvaluated = true
                    }
                }
                "±" -> {
                    val v = evaluate()
                    if (v != null) { expr = fmt(-v); resultView.text = expr }
                }
                "MC" -> calcMemory = 0.0
                "MR" -> { expr += fmt(calcMemory); justEvaluated = false }
                "M+" -> evaluate()?.let { calcMemory += it }
                "M−" -> evaluate()?.let { calcMemory -= it }
                "sin", "cos", "tan" -> {
                    justEvaluated = false
                    expr += (if (inv) "a$key" else key) + "("
                }
                "log", "ln" -> { justEvaluated = false; expr += "$key(" }
                "√" -> { justEvaluated = false; expr += "√(" }
                "n√" -> { justEvaluated = false; expr += "^(1÷" }
                "x²" -> { justEvaluated = false; expr += "²" }
                "x^y" -> { justEvaluated = false; expr += "^" }
                "1/x" -> { justEvaluated = false; expr = "1÷($expr)" }
                "n!" -> { justEvaluated = false; expr += "!" }
                "abs" -> { justEvaluated = false; expr += "abs(" }
                "ANS" -> {
                    val last = (prefs.getString("calc_history", "") ?: "")
                        .lines().firstOrNull()?.substringAfterLast("= ")?.trim()
                    if (!last.isNullOrEmpty()) { justEvaluated = false; expr += last }
                }
                else -> {
                    if (justEvaluated && key.firstOrNull()?.isDigit() == true) expr = ""
                    justEvaluated = false
                    expr += key
                }
            }
            refresh()
            if (key != "=" && expr.isNotEmpty())
                ExprParser(expr, deg).parse()?.let {
                    resultView.text = fmt(it); showFrac(it)
                }
        }
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        lateinit var degChip: TextView
        lateinit var invChip: TextView
        degChip = chip(if (deg) "DEG" else "RAD", true) {
            deg = !deg
            prefs.edit().putBoolean("calc_deg", deg).apply()
            degChip.text = if (deg) "DEG" else "RAD"
            ExprParser(expr, deg).parse()?.let { resultView.text = fmt(it) }
        }
        invChip = chip("INV", false) {
            inv = !inv
            invChip.background = rounded(if (inv) accent else card, dp(12))
            invChip.setTextColor(if (inv) onAccent else textMain)
        }
        modeRow.addView(degChip); modeRow.addView(invChip)
        val sciKeys = listOf(
            listOf("sin", "cos", "tan", "π", "e"),
            listOf("log", "ln", "√", "x²", "x^y"),
            listOf("n√", "1/x", "n!", "abs", "ANS")
        )
        val keys = listOf(
            listOf("MC", "MR", "M+", "M−", "⌫"),
            listOf("C", "(", ")", "%", "÷"),
            listOf("7", "8", "9", "×", "−"),
            listOf("4", "5", "6", "+", "±"),
            listOf("1", "2", "3", ".", "="),
            listOf("0", "00")
        )
        col.addView(memView); col.addView(exprView); col.addView(resultView)
        col.addView(fracView); col.addView(histView)
        showHistory()
        col.addView(modeRow)
        for (rowKeys in sciKeys) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (key in rowKeys) {
                row.addView(TextView(this).apply {
                    text = key
                    textSize = if (compact) 14f else 15f
                    gravity = Gravity.CENTER
                    setTextColor(accent)
                    background = rounded(card, dp(14))
                    layoutParams = LinearLayout.LayoutParams(0,
                        if (tiny) dp(50) else MATCH, 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                    setOnClickListener { press(key) }
                })
            }
            row.minimumHeight = dp(50)
            col.addView(row, LinearLayout.LayoutParams(MATCH,
                if (tiny) WRAP else 0, 0.72f))
        }
        for (rowKeys in keys) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (key in rowKeys) {
                val isOp = key in listOf("÷", "×", "−", "+", "=", "%", "C", "⌫")
                row.addView(TextView(this).apply {
                    text = key
                    textSize = if (compact) 18f else 20f
                    gravity = Gravity.CENTER
                    typeface = if (isOp) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(when {
                        key == "=" -> onAccent
                        isOp -> accent
                        else -> textMain
                    })
                    background = rounded(if (key == "=") accent else card, dp(16))
                    layoutParams = LinearLayout.LayoutParams(0,
                        if (tiny) dp(50) else MATCH,
                        if (key == "0") 3f else 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                    setOnClickListener { press(key) }
                })
            }
            row.minimumHeight = dp(50)
            col.addView(row, LinearLayout.LayoutParams(MATCH,
                if (tiny) WRAP else 0, 1f))
        }
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPaddingRelative(0, dp(if (compact) 4 else 10), 0, 0)
        }
        toolRow.addView(chip("▦ " + L.t("Matrix calculator"), false) {
            showMatrixCalculatorTool()
        })
        toolRow.addView(chip("x₁ " + L.t("System of equations"), false) {
            showSystemTool()
        })
        // Short screens: Matrix/System stay reachable from Home/
        // Tools; hiding this row is what lets 0/00 fit at 44dp+.
        if (heightDp >= 760) col.addView(hScroll(toolRow))
        refresh()
        if (tiny) {
            // Last resort only: below ~700dp the 44dp minimum key
            // height no longer fits, so allow scrolling, starting
            // at the top with the first rows visible.
            val scroller = scroll(col)
            showOverlay(scroller) {
                if (backTo != null) backTo() else showTab(1) }
            scroller.post { scroller.scrollTo(0, 0) }
        } else {
            showOverlay(col) {
                if (backTo != null) backTo() else showTab(1) }
        }
        if (expr.isNotEmpty()) evaluate()
    }

    private fun showSystemTool(prefill: NoteStep? = null) {
        val doc = NoteDoc(blocks = mutableListOf(prefill ?: systemBlock()))
        val col = column().apply { setPaddingRelative(dp(20), dp(24), dp(20), dp(16)) }
        col.addView(backTitle("System of equations") { showCalculatorTool() })
        col.addView(hint("Grid is [A|b]: coefficients, last column b. " +
            "Or type equations and they fill the grid."))
        col.addView(buildNoteEditor(doc) {},
            LinearLayout.LayoutParams(MATCH, 0, 1f))
        showOverlay(col) { showCalculatorTool() }
    }

    private class ExprParser(private val s: String,
                             private val deg: Boolean = true) {
        private var i = 0
        fun parse(): Double? {
            if (s.isBlank()) return null
            val v = expr() ?: return null
            skip()
            return if (i >= s.length) v else null
        }
        private fun skip() { while (i < s.length && s[i] == ' ') i++ }
        private fun peek(): Char? { skip(); return s.getOrNull(i) }
        private fun expr(): Double? {
            var v = term() ?: return null
            while (true) {
                when (peek()) {
                    '+' -> { i++; v += term() ?: return null }
                    '−', '-' -> { i++; v -= term() ?: return null }
                    else -> return v
                }
            }
        }
        private fun term(): Double? {
            var v = factor() ?: return null
            while (true) {
                when (peek()) {
                    '×', '*' -> { i++; v *= factor() ?: return null }
                    '÷', '/' -> {
                        i++; val d = factor() ?: return null
                        if (d == 0.0) return null
                        v /= d
                    }
                    // implicit multiplication: 2π, 2(3), 3sin(30)
                    '(', 'π', 'e', '√' -> v *= factor() ?: return null
                    else -> {
                        skip()
                        if (i < s.length && s[i].isLetter())
                            v *= factor() ?: return null
                        else return v
                    }
                }
            }
        }
        private fun factor(): Double? {
            var v = unary() ?: return null
            while (true) {
                when (peek()) {
                    '%' -> { i++; v /= 100.0 }
                    '²' -> { i++; v *= v }
                    '!' -> {
                        i++
                        if (v < 0 || v != Math.floor(v) || v > 170) return null
                        var f = 1.0; var k = 2.0
                        while (k <= v) { f *= k; k += 1 }
                        v = f
                    }
                    '^' -> {
                        i++; val e = unary() ?: return null
                        v = Math.pow(v, e)
                    }
                    else -> return v
                }
            }
        }
        private fun unary(): Double? = when (peek()) {
            '−', '-' -> { i++; unary()?.let { -it } }
            '+' -> { i++; unary() }
            else -> primary()
        }
        private fun angle(v: Double) =
            if (deg) Math.toRadians(v) else v
        private fun unangle(v: Double) =
            if (deg) Math.toDegrees(v) else v
        private fun primary(): Double? {
            skip()
            if (i >= s.length) return null
            when (s[i]) {
                '(' -> {
                    i++; val v = expr() ?: return null
                    if (peek() != ')') return null
                    i++; return v
                }
                'π' -> { i++; return Math.PI }
                '√' -> {
                    i++; val v = primary() ?: return null
                    if (v < 0) return null
                    return Math.sqrt(v)
                }
            }
            if (s[i].isLetter()) {
                val start = i
                while (i < s.length && (s[i].isLetter() || s[i].isDigit())) i++
                val name = s.substring(start, i)
                if (name == "e") return Math.E
                if (name == "pi") return Math.PI
                if (peek() != '(') return null
                i++; val arg = expr() ?: return null
                if (peek() != ')') return null
                i++
                return when (name) {
                    "sin" -> Math.sin(angle(arg))
                    "cos" -> Math.cos(angle(arg))
                    "tan" -> Math.tan(angle(arg))
                    "asin" -> if (arg in -1.0..1.0) unangle(Math.asin(arg)) else null
                    "acos" -> if (arg in -1.0..1.0) unangle(Math.acos(arg)) else null
                    "atan" -> unangle(Math.atan(arg))
                    "log" -> if (arg > 0) Math.log10(arg) else null
                    "ln" -> if (arg > 0) Math.log(arg) else null
                    "sqrt" -> if (arg >= 0) Math.sqrt(arg) else null
                    "abs" -> kotlin.math.abs(arg)
                    else -> null
                }
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (start == i) return null
            return s.substring(start, i).toDoubleOrNull()
        }
    }

    private fun showMatrixCalculatorTool() {
        val doc = NoteDoc(blocks = mutableListOf(
            NoteStep(type = "step", matrix = true, label = "A",
                rows = mutableListOf(mutableListOf("1", "2"),
                    mutableListOf("3", "4"))),
            NoteStep(type = "step", matrix = true, label = "B",
                rows = mutableListOf(mutableListOf("5", "6"),
                    mutableListOf("7", "8")))
        ))
        val col = column().apply { setPaddingRelative(dp(20), dp(24), dp(20), dp(16)) }
        col.addView(backTitle("Matrix calculator") { showCalculatorTool() })
        col.addView(hint("Edit A and B, then Calculate on a matrix. " +
            "Results appear as new blocks with exact fractions."))
        col.addView(buildNoteEditor(doc) {},
            LinearLayout.LayoutParams(MATCH, 0, 1f))
        showOverlay(col) { showCalculatorTool() }
    }

    // ---------- Code tools (HTML / C++) ----------
    private fun codeDir(kind: String): java.io.File {
        val dir = java.io.File(filesDir, "code/$kind")
        dir.mkdirs()
        return dir
    }
    private fun showCodeFiles(kind: String) {
        val isHtml = kind == "html"
        val col = column()
        col.addView(backTitle(if (isHtml) "HTML editor" else "C++ editor") {
            showTab(1)
        })
        col.addView(cardView("New file", if (isHtml) "Starts with a page skeleton"
            else "Saved on the phone, no compiler", "＋") {
            textDialog("New file", "File name",
                if (isHtml) "index.html" else "main.cpp") { name ->
                val clean = name.trim().ifEmpty {
                    if (isHtml) "index.html" else "main.cpp"
                }
                val file = java.io.File(codeDir(kind), clean)
                if (!file.exists()) file.writeText(
                    if (isHtml) "<!DOCTYPE html>\n<html>\n<head>\n" +
                        "<meta charset=\"utf-8\">\n<title>Page</title>\n</head>\n" +
                        "<body>\n<h1>Hello</h1>\n</body>\n</html>\n"
                    else "#include <iostream>\nusing namespace std;\n\n" +
                        "int main() {\n    cout << \"Hello\" << endl;\n    return 0;\n}\n")
                showCodeEditor(kind, file)
            }
        })
        val files = codeDir(kind).listFiles()?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        if (files.isEmpty()) col.addView(hint("No files yet."))
        for (file in files) {
            val card = cardView(file.name, "${file.length()} B", "⌨") {
                showCodeEditor(kind, file)
            }
            card.setOnLongClickListener {
                AlertDialog.Builder(this, R.style.OrbitDialog)
                    .setTitle(file.name)
                    .setItems(arrayOf(L.t("Delete"))) { _, _ ->
                        val backup = file.readText()
                        file.delete(); showCodeFiles(kind)
                        showUndoBar(L.t("File deleted")) {
                            file.writeText(backup); showCodeFiles(kind)
                        }
                    }.show()
                true
            }
            col.addView(card)
        }
        showOverlay(scroll(col)) { showTab(1) }
    }

    private fun showCodeEditor(kind: String, file: java.io.File) {
        val isHtml = kind == "html"
        val col = column().apply { setPaddingRelative(dp(16), dp(20), dp(16), dp(12)) }
        col.addView(backTitle(file.name) { showCodeFiles(kind) })
        val editor = EditText(this).apply {
            setText(file.readText())
            typeface = Typeface.MONOSPACE
            textSize = 14f; setTextColor(textMain)
            background = rounded(card, dp(14))
            setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
            gravity = Gravity.TOP or Gravity.START
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val preview = if (isHtml) android.webkit.WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = true
            // A dead renderer must never take the app down with it.
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onRenderProcessGone(
                    view: android.webkit.WebView?,
                    detail: android.webkit.RenderProcessGoneDetail?
                ): Boolean {
                    toast("Preview stopped, tap Preview to retry")
                    return true
                }
            }
        } else null
        var coloring = false
        fun refreshPreview() {
            preview?.loadDataWithBaseURL(null, editor.text.toString(),
                "text/html", "utf-8", null)
        }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var pending: Runnable? = null
        editor.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (coloring || s == null) return
                pending?.let { handler.removeCallbacks(it) }
                val task = Runnable {
                    coloring = true
                    colorizeCode(s, isHtml)
                    coloring = false
                    refreshPreview()
                }
                pending = task
                handler.postDelayed(task, 350)
            }
        })
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(chip("Save", true) {
            file.writeText(editor.text.toString())
            toast("Saved")
        })
        if (isHtml) bar.addView(chip("Preview", false) { refreshPreview() })
        col.addView(bar)
        col.addView(editor, LinearLayout.LayoutParams(MATCH, 0,
            if (isHtml) 1.1f else 1f).apply { topMargin = dp(10) })
        if (preview != null) {
            col.addView(sectionLabel("Preview"))
            col.addView(preview, LinearLayout.LayoutParams(MATCH, 0, 0.9f))
        }
        coloring = true
        editor.text?.let { colorizeCode(it, isHtml) }
        coloring = false
        refreshPreview()
        showOverlay(col) {
            file.writeText(editor.text.toString())
            showCodeFiles(kind)
        }
    }

    private fun colorizeCode(text: android.text.Editable, isHtml: Boolean) {
        val spans = text.getSpans(0, text.length,
            android.text.style.ForegroundColorSpan::class.java)
        for (span in spans) text.removeSpan(span)
        val src = text.toString()
        fun paint(re: Regex, color: Int) {
            for (m in re.findAll(src)) {
                text.setSpan(android.text.style.ForegroundColorSpan(color),
                    m.range.first, m.range.last + 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val keyword = Color.rgb(147, 197, 253)
        val string = Color.rgb(134, 239, 172)
        val comment = Color.rgb(156, 163, 175)
        val number = Color.rgb(252, 211, 77)
        if (isHtml) {
            paint(Regex("</?[a-zA-Z][^>]*>"), keyword)
            paint(Regex("\"[^\"]*\""), string)
            paint(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), comment)
        } else {
            paint(Regex("\\b(int|double|float|char|bool|void|return|if|else|for|while|class|struct|public|private|namespace|using|new|delete|const|static|include|cout|cin|endl|std|string|vector)\\b"), keyword)
            paint(Regex("\"[^\"]*\""), string)
            paint(Regex("//.*"), comment)
            paint(Regex("\\b\\d+(\\.\\d+)?\\b"), number)
            paint(Regex("#\\w+"), Color.rgb(249, 168, 212))
        }
    }

    /**
     * The "next" card as an orbit: a thin ring whose arc is the elapsed
     * share of the last 24h before the item, with a white dot riding the
     * arc; the arc closes as the time arrives. Canvas only, redrawn when
     * Home refreshes (minute ticker) — no continuous animation.
     */
    private inner class OrbitRingView(
        context: android.content.Context,
        private val item: ScheduleItem,
        private val ringColor: Int,
        private val mainColor: Int,
        private val dimColor: Int
    ) : View(context) {
        private val trackPaint = Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = dp(3).toFloat()
            color = blend(bg, ringColor, 0.18f); isAntiAlias = true
        }
        private val arcPaint = Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND; color = ringColor; isAntiAlias = true
        }
        private val dotPaint = Paint().apply { color = mainColor; isAntiAlias = true }
        private val dotOutlinePaint = Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = dp(1).toFloat()
            color = bg; isAntiAlias = true
        }
        private val bigPaint = Paint().apply {
            color = mainColor; isAntiAlias = true; textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD; textSize = dp(24).toFloat()
            fontFeatureSettings = "tnum"
        }
        private val smallPaint = Paint().apply {
            color = dimColor; isAntiAlias = true; textAlign = Paint.Align.CENTER
            textSize = dp(10).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f; val cy = height / 2f
            val r = min(width, height) / 2f - dp(6)
            val rect = RectF(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, 0f, 360f, false, trackPaint)
            val remainingMs = item.at - System.currentTimeMillis()
            val windowMs = 24L * 60 * 60 * 1000
            val elapsed = (1f - remainingMs.toFloat() / windowMs).coerceIn(0.02f, 1f)
            val sweep = 360f * elapsed
            canvas.drawArc(rect, -90f, sweep, false, arcPaint)
            val angle = Math.toRadians((-90f + sweep).toDouble())
            val dotX = cx + (r * kotlin.math.cos(angle)).toFloat()
            val dotY = cy + (r * kotlin.math.sin(angle)).toFloat()
            canvas.drawCircle(dotX, dotY, dp(2).toFloat(), dotPaint)
            canvas.drawCircle(dotX, dotY, dp(2).toFloat(), dotOutlinePaint)
            val (big, small) = countdownParts(item.at)
            canvas.drawText(big, cx, cy + dp(4), bigPaint)
            if (small.isNotEmpty()) canvas.drawText(small, cx, cy + dp(20), smallPaint)
        }
    }

    /**
     * PDF page view: fit-to-width by default, centered, pinch zoom about
     * the fingers, double-tap zoom, pan clamped to the page bounds,
     * horizontal swipe turns the page at 1x, highlight drawing on top.
     * The page rect is computed from the view size every draw, so the
     * page can never drift outside the frame.
     */
    private inner class HighlightView(context: android.content.Context) : View(context) {
        private var bitmap: Bitmap? = null
        private var pageW = 1f
        private var pageH = 1f
        private var zoom = 1f
        private var panX = 0f
        private var panY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var downX = 0f
        private var downY = 0f
        private var currentStroke: MutableList<Float>? = null
        private var multiTouch = false
        private var lastFocusX = 0f
        private var lastFocusY = 0f
        /** Night mode inverts the page bitmap at draw time only
         *  (ColorMatrix on the paint): the file and the rendered
         *  bitmaps are untouched, toggling is instant, and
         *  annotations drawn afterwards keep their own colours. */
        var nightMode = false
            set(value) {
                field = value
                bmpPaint.colorFilter = if (value) invertFilter else null
                pageBgPaint.color = if (value) Color.BLACK else Color.WHITE
                invalidate()
            }
        /** Page rotation in degrees (0/90/180/270), per file.
         *  Applied as a canvas rotation at draw time around the
         *  page centre, so the bitmap and every annotation
         *  (highlight, drawing, selection, search, added text),
         *  all stored in unrotated normalized page space, rotate
         *  together and stay in their correct place. Display
         *  width/height swap at 90/270, so fit-width still fits. */
        var rotationDeg = 0
            set(value) {
                field = ((value % 360) + 360) % 360
                clearRegion(); clampPan(); invalidate()
            }
        private val rotOdd get() = rotationDeg == 90 || rotationDeg == 270
        private val effPageW get() = if (rotOdd) pageH else pageW
        private val effPageH get() = if (rotOdd) pageW else pageH
        fun resetTransform() {
            zoom = 1f; panX = 0f; panY = 0f; scrollY = 0f
            flingVel = 0f; clearRegion(); clampPan(); invalidate()
        }
        /** Unrotated normalized point -> displayed normalized. */
        private fun dispNorm(nx: Float, ny: Float): Pair<Float, Float> =
            when (rotationDeg) {
                90 -> (1f - ny) to nx
                180 -> (1f - nx) to (1f - ny)
                270 -> ny to (1f - nx)
                else -> nx to ny
            }
        var onSwipePage: ((Int) -> Unit)? = null
        var onContinuousPage: ((Int) -> Boolean)? = null
        var continuous = true
        private var scrollY = 0f
        private var prevBmp: Bitmap? = null
        private var nextBmp: Bitmap? = null
        private var prevPageW = 1f; private var prevPageH = 1f
        private var nextPageW = 1f; private var nextPageH = 1f
        private var prevIndex = -1; private var nextIndex = -1
        private var flingVel = 0f
        private var flingLast = 0L
        fun setNeighbours(pb: Bitmap?, pw: Int, ph: Int, pi: Int,
                          nb: Bitmap?, nw: Int, nh: Int, ni: Int) {
            prevBmp = pb; prevPageW = pw.toFloat(); prevPageH = ph.toFloat(); prevIndex = pi
            nextBmp = nb; nextPageW = nw.toFloat(); nextPageH = nh.toFloat(); nextIndex = ni
            invalidate()
        }
        fun snapContinuous() { scrollY = 0f; flingVel = 0f; invalidate() }
        private val pageGap get() = dp(14).toFloat()
        private fun neighbourH(ph: Float, pw: Float) =
            pagePxW() * (if (rotOdd) pw / ph else ph / pw)
        /** Move the continuous stack by dy pixels (finger direction).
         *  Crossing half a page makes the neighbour the current page
         *  and keeps the residual offset, so motion never jumps. */
        private fun scrollContinuous(dy: Float) {
            if (!continuous || zoom > 1.05f) return
            scrollY += dy
            val h = pagePxH()
            val base = if (h <= height - 2 * pad) (height - h) / 2 else pad
            val top = base + scrollY
            if (nextBmp != null && top + h < height / 2f) {
                val residual = top + h + pageGap - base
                if (onContinuousPage?.invoke(1) == true) {
                    scrollY = residual; invalidate(); return
                }
            }
            if (prevBmp != null && top > height / 2f) {
                val ph = neighbourH(prevPageH, prevPageW)
                val residual = top - ph - pageGap - base
                if (onContinuousPage?.invoke(-1) == true) {
                    scrollY = residual; invalidate(); return
                }
            }
            val minScroll = if (nextBmp != null) -(h + pageGap)
                            else -dp(72).toFloat()
            val maxScroll = if (prevBmp != null)
                neighbourH(prevPageH, prevPageW) + pageGap
                else dp(72).toFloat()
            scrollY = scrollY.coerceIn(minScroll, maxScroll)
            invalidate()
        }
        private fun startFling(velY: Float) {
            if (!continuous || zoom > 1.05f || kotlin.math.abs(velY) < 500f) return
            flingVel = velY.coerceIn(-6000f, 6000f)
            flingLast = android.os.SystemClock.uptimeMillis()
            postOnAnimation(object : Runnable {
                override fun run() {
                    val now = android.os.SystemClock.uptimeMillis()
                    val dt = (now - flingLast).coerceIn(1L, 50L) / 1000f
                    flingLast = now
                    scrollContinuous(flingVel * dt)
                    flingVel *= kotlin.math.exp(-2.6f * dt)
                    if (kotlin.math.abs(flingVel) > 60f) postOnAnimation(this)
                    else { flingVel = 0f; onPanSettled?.invoke() }
                }
            })
        }
        var onZoomSettled: ((Float) -> Unit)? = null
        var onPanSettled: (() -> Unit)? = null
        var onEdgeClose: (() -> Unit)? = null
        var onTap: (() -> Unit)? = null
        var onTextTap: ((Float, Float) -> Unit)? = null
        var onSelectionDone: (() -> Unit)? = null
        var onSelectionChanged: ((String) -> Unit)? = null
        private var draggingHandle = -1 // 0 start, 1 end
        var fitWidth = false
        private var regionBmp: Bitmap? = null
        private var regionNorm: RectF? = null
        fun currentZoom() = zoom
        /** Page point at the centre of the screen, normalized 0..1:
         *  this + zoom is the exact place to resume. */
        fun centerNorm(): Pair<Float, Float> {
            if (width == 0 || height == 0) return 0.5f to 0.5f
            return toNormalized(width / 2f, height / 2f)
        }
        fun restorePlace(z: Float, cx: Float, cy: Float) {
            if (width == 0 || height == 0) {
                post { restorePlace(z, cx, cy) }; return
            }
            zoom = z.coerceIn(1f, 5f)
            val (dcx, dcy) = dispNorm(cx, cy)
            panX = width / 2f - dcx * pagePxW() * zoom -
                (width - pagePxW() * zoom) / 2
            val h = pagePxH() * zoom
            val base = if (h <= height - 2 * pad) (height - h) / 2 else pad
            panY = height / 2f - dcy * h - base
            clampPan(); invalidate()
        }
        fun setRegion(bmp: Bitmap, norm: RectF) {
            regionBmp = bmp; regionNorm = RectF(norm); invalidate()
        }
        fun clearRegion() { regionBmp = null; regionNorm = null; invalidate() }
        fun clearPage() { bitmap = null; clearRegion(); invalidate() }
        fun visibleNormRect(): RectF? {
            if (width == 0 || height == 0) return null
            val w = pagePxW() * zoom; val h = pagePxH() * zoom
            val left = ((0f - originX()) / w).coerceIn(0f, 1f)
            val top = ((0f - originY()) / h).coerceIn(0f, 1f)
            val right = ((width - originX()) / w).coerceIn(0f, 1f)
            val bottom = ((height - originY()) / h).coerceIn(0f, 1f)
            return RectF(left, top, right, bottom)
        }
        /** Visible rect in unrotated normalized page space: the
         *  display rect inverse-rotated (same mapping toNormalized
         *  applies to points), so the zoom region can render and
         *  draw in page space at any rotation. */
        fun visiblePageNormRect(): RectF? {
            val d = visibleNormRect() ?: return null
            fun inv(dx: Float, dy: Float): Pair<Float, Float> =
                when (rotationDeg) {
                    90 -> dy to (1f - dx)
                    180 -> (1f - dx) to (1f - dy)
                    270 -> (1f - dy) to dx
                    else -> dx to dy
                }
            val (x1, y1) = inv(d.left, d.top)
            val (x2, y2) = inv(d.right, d.bottom)
            return RectF(min(x1, x2), min(y1, y2),
                         max(x1, x2), max(y1, y2))
        }
        private val bmpPaint = Paint().apply { isFilterBitmap = true; isAntiAlias = true }
        private val invertFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f)))
        private val shadowPaint = Paint().apply {
            color = Color.argb(90, 0, 0, 0); isAntiAlias = true
        }
        private val pageBgPaint = Paint().apply { color = Color.WHITE }

        private val scaler = ScaleGestureDetector(context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                    // Second finger: stop drawing, start zoom/pan.
                    currentStroke = null; multiTouch = true
                    lastFocusX = d.focusX; lastFocusY = d.focusY
                    invalidate()
                    return true
                }
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    // Two-finger pan: follow the fingers' centre,
                    // then pinch-zoom about it.
                    panX += d.focusX - lastFocusX
                    panY += d.focusY - lastFocusY
                    lastFocusX = d.focusX; lastFocusY = d.focusY
                    zoomAbout(d.focusX, d.focusY, zoom * d.scaleFactor)
                    return true
                }
                override fun onScaleEnd(d: ScaleGestureDetector) {
                    onZoomSettled?.invoke(zoom)
                }
            })
        private val gestures = GestureDetector(context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onFling(e1: MotionEvent?, e2: MotionEvent,
                                     velocityX: Float, velocityY: Float): Boolean {
                    if (annotationMode == "none" && continuous &&
                            zoom <= 1.05f &&
                            kotlin.math.abs(velocityY) > kotlin.math.abs(velocityX))
                        startFling(velocityY)
                    return true
                }
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (annotationMode == "text") return true
                    zoomAbout(e.x, e.y, if (zoom > 1.05f) 1f else 2.5f)
                    onZoomSettled?.invoke(zoom)
                    return true
                }
            })

        init {
            background = rounded(blend(bg, if (isLightBg) Color.BLACK else Color.WHITE, 0.04f), dp(16))
            clipToOutline = true
        }

        fun setPage(bmp: Bitmap, w: Int, h: Int, keepTransform: Boolean = false) {
            bitmap = bmp; pageW = w.toFloat(); pageH = h.toFloat()
            if (!keepTransform) clearRegion()
            if (!keepTransform) { zoom = 1f; panX = 0f; panY = 0f }
            clampPan(); invalidate()
        }

        var fullscreen = false
        private val pad get() = if (fullscreen) 0f else dp(10).toFloat()
        private fun pagePxW(): Float {
            val byWidth = max(1f, width - 2f * pad)
            if (fitWidth) return byWidth
            val byHeight = max(1f, height - 2f * pad) * effPageW / effPageH
            return min(byWidth, byHeight)
        }
        private fun pagePxH() = pagePxW() * effPageH / effPageW
        private fun originX() = (width - pagePxW() * zoom) / 2 + panX
        private fun originY(): Float {
            val h = pagePxH() * zoom
            val base = if (h <= height - 2 * pad) (height - h) / 2 else pad
            return base + panY + if (continuous && zoom <= 1.05f) scrollY else 0f
        }

        private fun clampPan() {
            val w = pagePxW() * zoom; val h = pagePxH() * zoom
            val maxPanX = max(0f, (w - width) / 2 + pad)
            panX = panX.coerceIn(-maxPanX, maxPanX)
            panY = if (h <= height - 2 * pad) 0f
                   else panY.coerceIn(height - pad - h - pad, 0f)
        }

        /** Zoom keeping the page point under (fx, fy) fixed on screen. */
        private fun zoomAbout(fx: Float, fy: Float, newZoom: Float) {
            val clamped = newZoom.coerceIn(1f, 5f)
            if (clamped > 1.05f && scrollY != 0f) { panY += scrollY; scrollY = 0f }
            val nx = (fx - originX()) / (pagePxW() * zoom)
            val ny = (fy - originY()) / (pagePxH() * zoom)
            zoom = clamped
            panX = fx - nx * pagePxW() * zoom - (width - pagePxW() * zoom) / 2
            val h = pagePxH() * zoom
            val base = if (h <= height - 2 * pad) (height - h) / 2 else pad
            panY = fy - ny * h - base
            clampPan(); invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = bitmap?.takeIf { !it.isRecycled } ?: return
            val w = pagePxW() * zoom; val h = pagePxH() * zoom
            val ox = originX(); val oy = originY()
            if (continuous && zoom <= 1.05f) {
                prevBmp?.takeIf { !it.isRecycled }?.let { pb ->
                    val ph = neighbourH(prevPageH, prevPageW)
                    drawOnePage(canvas, pb, prevIndex, ox, oy - ph - pageGap, w, ph, false)
                }
                nextBmp?.takeIf { !it.isRecycled }?.let { nb ->
                    val nh = neighbourH(nextPageH, nextPageW)
                    drawOnePage(canvas, nb, nextIndex, ox, oy + h + pageGap, w, nh, false)
                }
            }
            drawOnePage(canvas, bmp, pdfPage, ox, oy, w, h, true)
        }

        private fun drawOnePage(canvas: Canvas, bmp: Bitmap, pageIndex: Int,
                                ox: Float, oy: Float, w: Float, h: Float,
                                isCurrent: Boolean) {
            if (oy + h < 0f || oy > height) return
            val rect = RectF(ox, oy, ox + w, oy + h)
            canvas.drawRoundRect(RectF(ox, oy + dp(3), ox + w, oy + h + dp(3)),
                dp(4).toFloat(), dp(4).toFloat(), shadowPaint)
            canvas.drawRect(rect, pageBgPaint)
            // Everything page-shaped draws inside one rotated
            // canvas in unrotated page space (w2 x h2), so bitmap,
            // search mark, highlights, drawings, selection and
            // added text all rotate together, in place.
            val w2 = if (rotOdd) h else w
            val h2 = if (rotOdd) w else h
            canvas.save()
            canvas.translate(ox + w / 2f, oy + h / 2f)
            if (rotationDeg != 0) canvas.rotate(rotationDeg.toFloat())
            canvas.translate(-w2 / 2f, -h2 / 2f)
            canvas.drawBitmap(bmp, null, RectF(0f, 0f, w2, h2), bmpPaint)
            if (isCurrent) {
                val rb = regionBmp; val rn = regionNorm
                if (rb != null && rn != null && !rb.isRecycled) {
                    canvas.drawBitmap(rb, null, RectF(
                        rn.left * w2, rn.top * h2,
                        rn.right * w2, rn.bottom * h2), bmpPaint)
                }
            }
            val sr = pdfSearchRect
            if (sr != null && pdfSearchPage == pageIndex) {
                canvas.drawRect(RectF(sr.left * w2, sr.top * h2,
                    sr.right * w2, sr.bottom * h2),
                    Paint().apply { color = Color.argb(
                        if (nightMode) 150 else 110, 250, 204, 21) })
            }
            var strokes = highlights[pageIndex]?.toMutableList() ?: mutableListOf()
            if (isCurrent && wordSelectionActive()) {
                val idx = strokes.indexOfLast { it.firstOrNull() == -4f }
                if (idx >= 0) strokes.removeAt(idx)
            }
            if (isCurrent) currentStroke?.let { strokes.add(it) }
            drawStrokes(canvas, strokes, w2, h2, nightMode)
            if (isCurrent && wordSelectionActive()) drawWordSelection(canvas, w2, h2)
            pdfTexts[pageIndex]?.let { drawPdfTexts(canvas, it, w2, h2, nightMode) }
            canvas.restore()
        }

        private fun handleNorm(start: Boolean): Pair<Float, Float> {
            val word = selWords[if (start) selStart else selEnd]
            return (if (start) word.left else word.right) to word.bottom
        }
        private fun drawWordSelection(canvas: Canvas, w: Float, h: Float) {
            val fill = Paint().apply {
                color = Color.argb(if (nightMode) 150 else 95, 255, 235, 59)
                isAntiAlias = true }
            val edge = Paint().apply {
                color = if (nightMode) Color.WHITE else Color.rgb(25, 25, 30)
                style = Paint.Style.STROKE
                strokeWidth = dp(1).toFloat(); isAntiAlias = true }
            for (i in selStart..selEnd) {
                val word = selWords[i]
                val r = RectF(word.left * w, word.top * h,
                    word.right * w, word.bottom * h)
                canvas.drawRect(r, fill); canvas.drawRect(r, edge)
            }
            for (start in listOf(true, false)) {
                val (nx, ny) = handleNorm(start)
                val cx = nx * w; val cy = ny * h
                val stem = Paint().apply {
                    color = if (nightMode) Color.WHITE else Color.rgb(25, 25, 30)
                    strokeWidth = dp(2).toFloat()
                    strokeCap = Paint.Cap.ROUND; isAntiAlias = true }
                canvas.drawLine(cx, cy - dp(2), cx, cy + dp(14), stem)
                canvas.drawCircle(cx, cy + dp(20), dp(11).toFloat(),
                    Paint().apply {
                        color = if (nightMode) Color.WHITE else Color.rgb(25, 25, 30)
                        isAntiAlias = true })
                canvas.drawCircle(cx, cy + dp(20), dp(11).toFloat(),
                    Paint().apply {
                        color = if (nightMode) Color.rgb(25, 25, 30) else Color.WHITE
                        style = Paint.Style.STROKE
                        strokeWidth = dp(2).toFloat(); isAntiAlias = true })
            }
        }
        private fun handleAt(x: Float, y: Float): Int {
            if (!wordSelectionActive()) return -1
            val w = pagePxW() * zoom; val h = pagePxH() * zoom
            for ((which, start) in listOf(0 to true, 1 to false)) {
                val (nx, ny) = handleNorm(start)
                val (dxn, dyn) = dispNorm(nx, ny)
                val cx = originX() + dxn * w
                val cy = originY() + dyn * h + dp(20)
                val dx = x - cx; val dy = y - cy
                if (dx * dx + dy * dy <= dp(38) * dp(38)) return which
            }
            return -1
        }

        /** Screen point -> unrotated normalized page point
         *  (inverse of the display rotation), so strokes and
         *  selection drawn while rotated store correctly. */
        private fun toNormalized(x: Float, y: Float): Pair<Float, Float> {
            val dx = (x - originX()) / (pagePxW() * zoom)
            val dy = (y - originY()) / (pagePxH() * zoom)
            return when (rotationDeg) {
                90 -> dy to (1f - dx)
                180 -> (1f - dx) to (1f - dy)
                270 -> (1f - dy) to dx
                else -> dx to dy
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val annotating = annotationMode != "none"
            parent?.requestDisallowInterceptTouchEvent(
                annotating || continuous || zoom > 1.05f ||
                pagePxH() * zoom > height)
            // Pinch zoom / two-finger pan work even while a tool
            // (highlight, pen, selection…) is active: one finger
            // draws, two fingers move the page.
            scaler.onTouchEvent(event)
            gestures.onTouchEvent(event)
            fun eraseAt(nx: Float, ny: Float) {
                var changed = false
                highlights[pdfPage]?.removeAll { stroke ->
                    val pts = if (stroke.isNotEmpty() && stroke[0] < 0f)
                        stroke.drop(1) else stroke
                    var hit = false; var i = 0
                    while (i + 1 < pts.size) {
                        val dx = pts[i] - nx; val dy = pts[i + 1] - ny
                        if (dx * dx + dy * dy < 0.0012f) hit = true
                        i += 2
                    }
                    if (hit) changed = true
                    hit
                }
                pdfTexts[pdfPage]?.removeAll { (x, y, _) ->
                    val dx = x - nx; val dy = y - ny
                    val hit = dx * dx + dy * dy < 0.002f
                    if (hit) changed = true
                    hit
                }
                if (changed) {
                    saveHighlights(); savePdfTexts(); invalidate()
                }
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    flingVel = 0f
                    lastX = event.x; lastY = event.y
                    downX = event.x; downY = event.y
                    draggingHandle = if (annotationMode == "selection")
                        handleAt(event.x, event.y) else -1
                    val (nx, ny) = toNormalized(event.x, event.y)
                    if (draggingHandle >= 0) {
                        // handle drag: no new stroke
                    } else
                    when (annotationMode) {
                        "highlight" ->
                            currentStroke = mutableListOf(-1f, nx, ny)
                        "pen" -> currentStroke = mutableListOf(-2f, nx, ny)
                        "marker" -> currentStroke = mutableListOf(-3f, nx, ny)
                        "selection" -> {
                            clearWordSelection()
                            currentStroke = mutableListOf(-4f, nx, ny, nx, ny)
                        }
                        "eraser" -> eraseAt(nx, ny)
                        "text" -> onTextTap?.invoke(nx, ny)
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // Second finger cancels the in-progress stroke
                    // (nothing is saved) and takes over as pan/zoom.
                    currentStroke = null; draggingHandle = -1; multiTouch = true
                    invalidate()
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val remain = if (event.actionIndex == 0) 1 else 0
                    if (remain < event.pointerCount) {
                        lastX = event.getX(remain); lastY = event.getY(remain)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (draggingHandle >= 0 && event.pointerCount == 1) {
                        val (nx, ny) = toNormalized(event.x, event.y)
                        val txt = moveSelHandle(draggingHandle == 0, nx, ny)
                        onSelectionChanged?.invoke(txt)
                        invalidate()
                    } else if (multiTouch || event.pointerCount >= 2) {
                        // pan/zoom handled by the scaler
                    } else if (highlightMode) {
                        val (nx, ny) = toNormalized(event.x, event.y)
                        if (annotationMode == "selection") {
                            currentStroke?.let {
                                if (it.size >= 5) { it[3] = nx; it[4] = ny }
                            }
                        } else {
                            currentStroke?.add(nx); currentStroke?.add(ny)
                        }
                        invalidate()
                    } else if (annotationMode == "eraser") {
                        val (nx, ny) = toNormalized(event.x, event.y)
                        eraseAt(nx, ny)
                    } else if (annotationMode == "none" &&
                            event.pointerCount == 1 && !scaler.isInProgress) {
                        if (continuous && zoom <= 1.05f) {
                            // Vertical drag flows into the next page;
                            // horizontal drag still pans a wide page.
                            if (kotlin.math.abs(event.y - lastY) >=
                                    kotlin.math.abs(event.x - lastX))
                                scrollContinuous(event.y - lastY)
                            else { panX += event.x - lastX; clampPan(); invalidate() }
                        } else {
                            panX += event.x - lastX; panY += event.y - lastY
                            clampPan(); invalidate()
                        }
                        lastX = event.x; lastY = event.y
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (draggingHandle >= 0) {
                        draggingHandle = -1
                        onSelectionChanged?.invoke(selectionWordText())
                        invalidate()
                    } else if (multiTouch) {
                        multiTouch = false; currentStroke = null
                        if (event.actionMasked == MotionEvent.ACTION_UP &&
                            zoom > 1.05f) onPanSettled?.invoke()
                        invalidate()
                    } else if (highlightMode) {
                        currentStroke?.let { stroke ->
                            if (stroke.size >= 5) {
                                highlights.getOrPut(pdfPage) { mutableListOf() }
                                    .add(stroke)
                                saveHighlights()
                            }
                        }
                        val wasSelection = annotationMode == "selection"
                        currentStroke = null
                        invalidate()
                        if (wasSelection &&
                                event.actionMasked == MotionEvent.ACTION_UP)
                            onSelectionDone?.invoke()
                    } else if (annotationMode == "none" &&
                            event.actionMasked == MotionEvent.ACTION_UP &&
                            zoom > 1.05f) {
                        onPanSettled?.invoke()
                    } else if (annotationMode == "none" &&
                            event.actionMasked == MotionEvent.ACTION_UP &&
                            zoom <= 1.05f) {
                        val dx = event.x - downX; val dy = event.y - downY
                        val fromStartEdge =
                            if (L.ar) downX > width - dp(28) else downX < dp(28)
                        val inward = if (L.ar) dx < -dp(70) else dx > dp(70)
                        when {
                            fromStartEdge && inward &&
                                kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f ->
                                onEdgeClose?.invoke()
                            !continuous && kotlin.math.abs(dx) > dp(70) &&
                                kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f ->
                                onSwipePage?.invoke(if (dx < 0) 1 else -1)
                            kotlin.math.abs(dx) < dp(12) &&
                                kotlin.math.abs(dy) < dp(12) ->
                                onTap?.invoke()
                        }
                    }
                }
            }
            return true
        }
    }

    // ---------- All apps ----------

    private fun allScreen(initialQuery: String): View {
        val col = column().apply { setPaddingRelative(dp(20), dp(24), dp(20), dp(8)) }
        col.addView(title("All apps"))
        var shown = apps
        val listView = ListView(this).apply { divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT); dividerHeight = dp(8); setBackgroundColor(bg); setPaddingRelative(dp(20), dp(4), dp(20), dp(80)); clipToPadding = false }
        val adapter = appListAdapter { shown }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, p, _ -> launchApp(shown[p].pkg) }
        listView.setOnItemLongClickListener { _, _, p, _ -> allAppMenu(shown[p]); true }
        fun filter(q: String) {
            val groupPkgs = selectedAllGroupId?.let { id ->
                groups().firstOrNull { it.id == id }?.apps?.toSet()
            }
            shown = apps.filter { entry ->
                (groupPkgs == null || entry.pkg in groupPkgs) &&
                (q.isBlank() || entry.label.contains(q, ignoreCase = true))
            }
            adapter.notifyDataSetChanged()
        }
        val search = searchBox("⌕  Search ${apps.size} apps") { filter(it) }
        if (initialQuery.isNotBlank()) search.setText(initialQuery)
        filter(initialQuery)
        col.addView(search)
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chipRow.addView(chip("All", selectedAllGroupId == null) {
            selectedAllGroupId = null; showTab(3)
        })
        for (g in groups()) {
            chipRow.addView(chip(g.name, selectedAllGroupId == g.id) {
                selectedAllGroupId = g.id; showTab(3)
            })
        }
        col.addView(hScroll(chipRow).apply {
            setPaddingRelative(0, dp(14), dp(16), dp(6))
        })
        col.addView(hint("Tap to open. Long-press to pin or add to a group."))
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(col)
        wrap.addView(listView, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return wrap
    }

    private fun allAppMenu(entry: AppEntry) {
        val pinned = pinnedPkgs()
        val pinLabel = L.t(if (entry.pkg in pinned) "Remove from Home" else "Pin to Home")
        AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(entry.label)
            .setItems(arrayOf(pinLabel, L.t("Add to group…"))) { _, which ->
                if (which == 0) {
                    val list = pinnedPkgs()
                    if (entry.pkg in list) list.remove(entry.pkg) else list.add(entry.pkg)
                    savePinned(list)
                    toast(if (entry.pkg in list) "Pinned to Home" else "Removed from Home")
                } else {
                    val gs = groups()
                    val names = gs.map { it.name } + L.t("+ New group")
                    AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(L.t("Add to group"))
                        .setItems(names.toTypedArray()) { _, i ->
                            if (i < gs.size) {
                                val all = groups()
                                all.firstOrNull { it.id == gs[i].id }?.let {
                                    if (entry.pkg !in it.apps) it.apps.add(entry.pkg)
                                }
                                saveGroups(all)
                                toast("Added to ${gs[i].name}")
                            } else {
                                createGroup { g ->
                                    val all = groups()
                                    all.firstOrNull { it.id == g.id }?.apps?.add(entry.pkg)
                                    saveGroups(all)
                                    toast("Added to ${g.name}")
                                }
                            }
                        }.show()
                }
            }.show()
    }

    // ---------- activity results ----------

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) {
            if (requestCode == REQ_CREATE) {
                pendingExport = null; pendingCreate = null
                pendingExportLabel = null
            }
            return
        }
        when (requestCode) {
            REQ_TREE -> {
                val uri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (e: Exception) {}
                val folderName = DocumentsContract.getTreeDocumentId(uri)
                    .substringAfterLast(':').substringAfterLast('/')
                val name = pendingSubjectName?.ifBlank { null } ?: folderName.ifBlank { "Subject" }
                pendingSubjectName = null
                val list = subjects()
                list.add(Subject(UUID.randomUUID().toString(), name, uri.toString()))
                saveSubjects(list)
                showTab(2)
            }
            REQ_CREATE -> {
                val uri = data.data ?: return
                val createCb = pendingCreate
                if (createCb != null) { pendingCreate = null; createCb(uri); return }
                val writer = pendingExport ?: return
                pendingExport = null
                val label = pendingExportLabel
                    ?: ("Saving PDF…" to "PDF saved")
                pendingExportLabel = null
                toast(label.first)
                Thread {
                    val ok = try {
                        contentResolver.openOutputStream(uri)?.use { writer(it) }
                        true
                    } catch (e: Exception) { false }
                    runOnUiThread { toast(if (ok) label.second else "Saving failed") }
                }.start()
            }
            REQ_IMAGES -> {
                val uris = pickedUris(data)
                uris.forEach { takePersistable(it) }
                val cb = pendingImagePick; pendingImagePick = null
                cb?.invoke(uris)
            }
            REQ_PDFS -> {
                val uris = pickedUris(data)
                uris.forEach { takePersistable(it) }
                val cb = pendingPdfPick; pendingPdfPick = null
                cb?.invoke(uris)
            }
            REQ_BACKUP_IMPORT -> {
                data.data?.let { confirmImportBackup(it) }
            }
        }
    }

    private fun takePersistable(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {}
    }

    private fun pickedUris(data: Intent): List<Uri> {
        val out = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { out.add(it) }
        } else data.data?.let { out.add(it) }
        return out
    }

    // ---------- view helpers ----------

    private fun iconFor(pkg: String): android.graphics.drawable.Drawable? {
        if (!iconCache.containsKey(pkg)) {
            iconCache[pkg] = try { packageManager.getApplicationIcon(pkg) }
                             catch (e: Exception) { null }
        }
        return iconCache[pkg]
    }

    private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPaddingRelative(dp(20), dp(24), dp(20), dp(110))
    }

    private fun scroll(child: View) = ScrollView(this).apply {
        setBackgroundColor(bg)
        isFillViewport = false
        clipToPadding = false
        addView(child)
    }

    /** Horizontal row that visibly scrolls. A clear chevron pill sits
     *  at the trailing edge (instead of relying on a cut-off button)
     *  and disappears once the row is scrolled to its end. */
    private fun hScroll(child: View): View {
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            setHorizontalFadingEdgeEnabled(true)
            setFadingEdgeLength(dp(12))
            clipToPadding = false
            setPaddingRelative(0, 0, dp(16), dp(6))
            addView(child, LinearLayout.LayoutParams(WRAP, WRAP))
        }
        val chevron = TextView(this).apply {
            text = if (L.ar) "‹" else "›"
            textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.CENTER
            background = rounded(card, dp(14))
            setPaddingRelative(dp(9), dp(3), dp(9), dp(5))
            contentDescription = L.t("Scroll for more")
            isClickable = false; isFocusable = false
        }
        fun refreshChevron() {
            chevron.visibility =
                if (scroller.canScrollHorizontally(if (L.ar) -1 else 1))
                    View.VISIBLE else View.GONE
        }
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> refreshChevron() }
        // Reserve a gutter for the chevron so it never sits on top
        // of a chip word (e.g. "Calculat" + chevron). The gutter
        // stays reserved at the end too, so nothing jumps. Checked
        // on global layout: at post() time the child may not be
        // measured yet.
        scroller.viewTreeObserver.addOnGlobalLayoutListener(
            object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (child.width > scroller.width &&
                        (scroller.layoutParams as FrameLayout.LayoutParams)
                            .marginEnd == 0) {
                        (scroller.layoutParams as FrameLayout.LayoutParams)
                            .marginEnd = dp(40)
                        scroller.requestLayout()
                    }
                    refreshChevron()
                }
            })
        return FrameLayout(this).apply {
            addView(scroller, FrameLayout.LayoutParams(MATCH, WRAP))
            addView(chevron, FrameLayout.LayoutParams(WRAP, WRAP).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = dp(2)
            })
        }
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = L.t(text)
        textSize = 30f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        setPaddingRelative(0, 0, 0, dp(2))
    }

    /** File-viewer title row: back arrow, name, and an ✕ close button. */
    private fun viewerTitle(text: String, back: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, 0, 0, dp(16))
        }
        row.addView(TextView(this).apply {
            this.text = if (L.ar) "›" else "‹"
            textSize = 30f; setTextColor(accent)
            setPaddingRelative(0, 0, dp(14), 0)
            setOnClickListener { back() }
        })
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 24f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(TextView(this).apply {
            this.text = "✕"
            textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            gravity = Gravity.CENTER
            background = rounded(card, dp(12))
            setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
            contentDescription = L.t("Close")
            setOnClickListener { back() }
        })
        return row
    }

    private fun backTitle(text: String, back: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, 0, 0, dp(16))
        }
        row.addView(TextView(this).apply {
            this.text = if (L.ar) "›" else "‹"
            textSize = 30f; setTextColor(accent)
            setPaddingRelative(0, 0, dp(14), 0)
            setOnClickListener { back() }
        })
        row.addView(TextView(this).apply {
            this.text = L.t(text)
            textSize = 24f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        return row
    }

    private fun sectionLabel(text: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, dp(24), 0, dp(12))
        }
        row.addView(View(this).apply {
            background = rounded(accent, dp(2))
        }, LinearLayout.LayoutParams(dp(3), dp(16)).apply { marginEnd = dp(9) })
        row.addView(TextView(this).apply {
            this.text = L.t(text).uppercase(L.locale())
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            letterSpacing = if (L.ar) 0f else 0.14f; setTextColor(textMain)
        })
        return row
    }

    private fun warningBanner(text: String) = TextView(this).apply {
        this.text = "⚠  " + L.t(text)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(blend(card, accent, 0.18f))
            setStroke(dp(1), blend(cardStroke, accent, 0.65f))
        }
        setPaddingRelative(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = dp(8); bottomMargin = dp(4)
        }
    }

    private fun hint(text: String) = TextView(this).apply {
        this.text = L.t(text)
        maxLines = 1
        textSize = 13f
        setTextColor(textDim)
        setPaddingRelative(0, dp(8), 0, dp(4))
    }

    private fun chip(text: String, selected: Boolean, outline: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        this.text = L.t(text)
        textSize = 13f
        gravity = Gravity.CENTER
        minHeight = dp(32)
        maxLines = 1
        setTextColor(if (selected) accent else textDim)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (outline) Color.TRANSPARENT else if (selected) blend(bg, accent, 0.12f) else card)
            setStroke(dp(1), if (selected) blend(cardStroke, accent, 0.55f) else cardStroke)
        }
        setPaddingRelative(dp(10), dp(6), dp(10), dp(6))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun smallBtn(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(accent)
        gravity = Gravity.CENTER
        background = rounded(card, dp(10))
        setPaddingRelative(dp(8), dp(4), dp(8), dp(4))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            marginStart = dp(2); marginEnd = dp(2); topMargin = dp(6)
        }
        setOnClickListener { onClick() }
    }

    private fun searchBox(hintText: String, debounceMs: Long = 0,
                          onChange: (String) -> Unit) = EditText(this).apply {
        hint = L.t(hintText)
        setHintTextColor(textDim)
        setTextColor(textMain)
        textSize = 16f
        background = rounded(card, dp(16))
        setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        setSingleLine(true)
        setOnEditorActionListener { _, _, _ ->
            onChange(text.toString()); true }
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                if (debounceMs == 0L) onChange(q)
                else if (debounceMs < 0) { /* IME search action only */ }
                else {
                    // Wait for the whole word: opening results on the
                    // first keystroke would steal the keyboard.
                    tickerHandler.removeCallbacksAndMessages("searchDebounce")
                    tickerHandler.postAtTime({ onChange(q) },
                        "searchDebounce",
                        android.os.SystemClock.uptimeMillis() + debounceMs)
                }
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private fun cardGradient(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(blend(card, if (isLightBg) Color.BLACK else Color.WHITE, 0.04f), card)
    ).apply {
        cornerRadius = dp(18).toFloat()
        setStroke(dp(1), cardStroke)
    }

    private fun iconChip(icon: String): View = TextView(this).apply {
        text = icon; textSize = 18f; gravity = Gravity.CENTER
        background = rounded(blend(card, accent, 0.14f), dp(13))
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) }
    }

    private fun cardView(title: String, subtitle: String, icon: String? = null,
                         chevron: Boolean = true, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardGradient()
            setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }
            setOnClickListener { onClick() }
        }
        if (icon != null) row.addView(iconChip(icon))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = L.t(title); textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        if (subtitle.isNotBlank()) texts.addView(TextView(this).apply {
            text = L.t(subtitle); textSize = 13f; setTextColor(textDim); setPaddingRelative(0, dp(3), 0, 0)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (chevron) row.addView(TextView(this).apply {
            text = if (L.ar) "‹" else "›"; textSize = 20f; setTextColor(textDim)
        })
        return row
    }

    private fun textDialog(title: String, hintText: String, initial: String,
                           onDone: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = L.t(hintText)
            setSingleLine(true)
            setText(initial)
            setSelection(text.length)
            setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(16))
            setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        }
        AlertDialog.Builder(this, R.style.OrbitDialog)
            .setTitle(L.t(title))
            .setView(input)
            .setPositiveButton(L.t("Save")) { _, _ -> onDone(input.text.toString().trim()) }
            .setNegativeButton(L.t("Cancel"), null)
            .show()
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), cardStroke)
    }

    private fun toast(text: String) = Toast.makeText(this, L.t(text), Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val REQ_TREE = 11
        private const val REQ_CREATE = 12
        private const val MERGE_JS = """
            (async () => {
              try {
                const out = await PDFLib.PDFDocument.create();
                const count = OrbitMerge.inputCount();
                for (let i = 0; i < count; i++) {
                  const size = OrbitMerge.inputSize(i);
                  let bytes;
                  if (size > 0) {
                    bytes = new Uint8Array(size);
                    let off = 0;
                    while (off < size) {
                      const b64 = OrbitMerge.readChunk(i);
                      if (!b64) break;
                      const bin = atob(b64);
                      for (let j = 0; j < bin.length && off < size; j++)
                        bytes[off++] = bin.charCodeAt(j);
                    }
                    if (off < size) bytes = bytes.slice(0, off);
                  } else {
                    const parts = []; let total = 0;
                    while (true) {
                      const b64 = OrbitMerge.readChunk(i);
                      if (!b64) break;
                      const bin = atob(b64);
                      const part = new Uint8Array(bin.length);
                      for (let j = 0; j < bin.length; j++)
                        part[j] = bin.charCodeAt(j);
                      parts.push(part); total += part.length;
                    }
                    bytes = new Uint8Array(total);
                    let off = 0;
                    for (const part of parts) { bytes.set(part, off); off += part.length; }
                  }
                  const src = await PDFLib.PDFDocument.load(bytes);
                  const copied = await out.copyPages(src, src.getPageIndices());
                  for (const page of copied) out.addPage(page);
                }
                const data = await out.save();
                const CH = 192 * 1024;
                for (let off = 0; off < data.length; off += CH) {
                  const slice = data.subarray(off, Math.min(off + CH, data.length));
                  let bin = '';
                  for (let j = 0; j < slice.length; j += 8192)
                    bin += String.fromCharCode.apply(null, slice.subarray(j, j + 8192));
                  OrbitMerge.writeChunk(btoa(bin));
                }
                OrbitMerge.done(out.getPageCount());
              } catch (e) {
                OrbitMerge.error(String(e && e.message ? e.message : e));
              }
            })();
        """
        private const val REQ_IMAGES = 13
        private const val REQ_PDFS = 14
        private const val REQ_BACKUP_IMPORT = 15
        private val TOOLS = listOf(
            "Scheduled tool" to "Runs once a day on its own",
            "Expenses" to "Light money and expense tracking",
            "Trim & compress" to "Video and audio, to save space",
            "My files" to "Cloud drive and course materials",
            "Screen recording" to "Later phase"
        )
    }
}
