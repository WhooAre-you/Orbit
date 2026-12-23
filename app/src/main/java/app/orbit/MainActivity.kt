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
import android.widget.TextView
import android.widget.Toast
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
 * Orbit v0.2: Home / Tools / Study / All.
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

    // Pending SAF flows.
    private var pendingSubjectName: String? = null
    private var pendingExport: ((OutputStream) -> Unit)? = null
    private var pendingImagePick: ((List<Uri>) -> Unit)? = null
    private var pendingPdfPick: ((List<Uri>) -> Unit)? = null

    // Open PDF state.
    private var pdfFd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfUri: Uri? = null
    private var pdfPage = 0
    private var pdfBitmap: Bitmap? = null
    private var regionBitmap: Bitmap? = null
    private var highlightMode = false
    private var highlights = HashMap<Int, MutableList<MutableList<Float>>>()
    private var highlightView: HighlightView? = null
    private var pdfPageLabel: TextView? = null
    private var pdfTitle = ""
    private val pdfLock = Any()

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
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        navView = buildNav()
        root.addView(navView)
        setContentView(root)
        showTab(currentTab)
        UpdateChecker.maybeCheck(this)
        startMinuteTicker()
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
        val labels = listOf("⌂\nHome", "⚙\nTools", "▤\nStudy", "▦\nAll").map { L.t(it) }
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
        val col = column()
        col.addView(title(greeting()))
        col.addView(TextView(this).apply {
            text = SimpleDateFormat("EEEE, d MMMM", L.locale()).format(Date())
            textSize = 14f; setTextColor(textDim); setPaddingRelative(0, 0, 0, dp(16))
        })
        col.addView(searchBox("⌕  Search apps and tools") { q ->
            if (q.isNotBlank()) {
                content.removeAllViews(); content.addView(allScreen(q))
                navButtons.forEachIndexed { i, b -> b.setTextColor(if (i == 3) accent else textDim) }
            }
        })
        val hidden = hiddenSections()
        for (section in homeSections()) {
            if (section in hidden) continue
            when (section) {
                "nearest" -> addNearestSection(col)
                "groups" -> col.addView(groupChips())
                "apps" -> addAppsSection(col)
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
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPaddingRelative(0, dp(18), 0, 0)
            addView(row)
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
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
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
        box.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) }
            addView(catRow)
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
        col.addView(cardView("Merge PDFs", "Pick PDFs in order, get one PDF", "⧉") {
            pickPdfs(multiple = true) { uris -> if (uris.isNotEmpty()) exportMergedPdfs(uris) }
        })
        col.addView(sectionLabel("Notes"))
        col.addView(cardView("Notes", "Solution sheets: questions, steps, matrices", "✎") {
            showNotesList()
        })
        col.addView(sectionLabel("Calculator"))
        col.addView(cardView("Calculator", "Normal and matrix calculator", "∑") {
            showCalculatorTool()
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
        col.addView(sectionLabel("Coming later"))
        for ((name, desc) in TOOLS) {
            col.addView(cardView(name, desc) {
                toast("$name is coming in a later version")
            })
        }
        col.addView(cardView("Check for updates", "Orbit ${UpdateChecker.currentVersion(this)}", "↻") {
            UpdateChecker.checkNow(this)
        })
        return scroll(col)
    }

    private fun toolGrid(): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val shown = listOf(
            "PDF tools" to "Open, highlight, merge",
            "Schedule" to "Your nearest things",
            "Study files" to "Subject folders",
            "All apps" to "Search everything"
        )
        var i = 0
        while (i < shown.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in 0 until 2) {
                val (name, desc) = shown[i + j]
                val icons = mapOf("PDF tools" to "▤", "Schedule" to "◷",
                    "Study files" to "▤", "All apps" to "▦")
                val c = cardView(name, desc, icons[name], chevron = false) {
                    when (name) {
                        "Schedule" -> showSchedule()
                        "Study files" -> showTab(2)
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
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(row)
        }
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
        col.addView(title("Study"))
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
        col.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPaddingRelative(0, 0, 0, dp(10))
            addView(crumbs)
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
        var zoom = 1f
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(chip("− Zoom", false) {
            zoom = max(1f, zoom - 0.5f); img.scaleX = zoom; img.scaleY = zoom
        })
        controls.addView(chip("+ Zoom", false) {
            zoom = min(4f, zoom + 0.5f); img.scaleX = zoom; img.scaleY = zoom
        })
        col.addView(controls)
        col.addView(img, LinearLayout.LayoutParams(MATCH, WRAP))
        showOverlay(scroll(col)) { back() }
    }

    private fun openVideo(uri: Uri, name: String, backTo: (() -> Unit)? = null) {
        val back = backTo ?: { showTab(2) }
        val col = column()
        col.addView(viewerTitle(name, back))
        val video = VideoView(this)
        val controller = MediaController(this)
        controller.setAnchorView(video)
        video.setMediaController(controller)
        video.setVideoURI(uri)
        video.setOnPreparedListener { it.start() }
        video.setOnErrorListener { _, _, _ -> toast("Could not play this video"); true }
        col.addView(video, LinearLayout.LayoutParams(MATCH, dp(280)))
        col.addView(hint("Tap the video for play/pause and seek controls."))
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

    private fun openPdf(uri: Uri, backTo: (() -> Unit)? = null) {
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
        pdfRuns = null; pdfSearchRect = null; pdfSearchPage = -1
        pdfPage = 0
        highlightMode = false
        pdfTitle = displayName(uri)
        highlights = loadHighlights(uri)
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

    private fun closePdf() {
        noteSheet?.let { content.removeView(it) }; noteSheet = null
        highlightView?.clearPage()
        synchronized(pdfLock) {
            try { pdfRenderer?.close() } catch (e: Exception) {}
            try { pdfFd?.close() } catch (e: Exception) {}
            pdfRenderer = null; pdfFd = null; pdfUri = null
        }
        pdfBitmap?.recycle(); pdfBitmap = null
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
        setTextColor(if (selected) onAccent else textMain)
        background = rounded(if (selected) accent else card, dp(12))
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
        top.addView(chip("‹", false) { gotoPage(pdfPage - 1) })
        pdfPageLabel = TextView(this).apply {
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            gravity = Gravity.CENTER
            background = rounded(card, dp(12))
            setPaddingRelative(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) }
        }
        top.addView(pdfPageLabel)
        top.addView(chip("›", false) { gotoPage(pdfPage + 1) })
        top.addView(chip("⌕", false) { showPdfSearch() })
        lateinit var toggleChrome: () -> Unit
        top.addView(chip("⛶", false) { toggleChrome() })
        top.addView(TextView(this).apply {
            text = "✕"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.CENTER
            background = rounded(card, dp(12))
            setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) }
            contentDescription = L.t("Close")
            setOnClickListener { closePdfToFiles() }
        })
        root.addView(top)

        val hv = HighlightView(this)
        highlightView = hv
        hv.onSwipePage = { delta -> gotoPage(pdfPage + delta) }
        hv.onZoomSettled = { zoom ->
            tickerHandler.removeCallbacksAndMessages("zoomRender")
            tickerHandler.postAtTime({
                if (pdfRenderer != null) {
                    if (zoom > 1.05f) renderVisibleRegion() else hv.clearRegion()
                }
            }, "zoomRender", android.os.SystemClock.uptimeMillis() + 150)
        }
        hv.onPanSettled = { if (hv.currentZoom() > 1.05f) renderVisibleRegion() }
        hv.onEdgeClose = { closePdfToFiles() }
        root.addView(hv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Bottom toolbar: four grouped actions, secondary ones in Pages sheet.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPaddingRelative(0, dp(10), 0, 0)
        }
        lateinit var highlightBtn: TextView
        fun refreshHighlightBtn() {
            highlightBtn.text = "✎\n" + L.t(if (highlightMode) "Highlight ON" else "Highlight")
            highlightBtn.setTextColor(if (highlightMode) onAccent else textMain)
            highlightBtn.background = rounded(if (highlightMode) accent else card, dp(12))
            highlightBtn.typeface = if (highlightMode) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        highlightBtn = toolButton("✎", "Mark", highlightMode) {
            highlightMode = !highlightMode; refreshHighlightBtn()
        }
        bar.addView(highlightBtn)
        bar.addView(toolButton("✎", "Notes", true) { togglePdfNoteSheet() })
        bar.addView(toolButton("↩", "Undo", false) {
            val strokes = highlights[pdfPage]
            if (!strokes.isNullOrEmpty()) {
                strokes.removeAt(strokes.size - 1)
                saveHighlights(); hv.invalidate()
            }
        })
        bar.addView(toolButton("＋", "New", false) {
            AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(L.t("Add page after ${pdfPage + 1}"))
                .setItems(arrayOf(L.t("Blank page"), "Image page")) { _, which ->
                    if (which == 0) addBlankPage()
                    else pickImages { uris -> uris.firstOrNull()?.let { addImagePage(it) } }
                }.show()
        })
        bar.addView(toolButton("✕", "Delete", false) { deleteCurrentPage() })
        bar.addView(toolButton("▧", "Pics", false) {
            pickImages { uris -> if (uris.isNotEmpty()) exportImagesToPdf(uris) }
        })
        bar.addView(toolButton("⧉", "Merge", false) {
            pickPdfs(multiple = true) { uris -> if (uris.isNotEmpty()) exportMergedPdfs(uris) }
        })
        bar.addView(toolButton("⋯", "More", false) {
            AlertDialog.Builder(this, R.style.OrbitDialog).setTitle(pdfTitle)
                .setItems(arrayOf(L.t("Save copy with highlights"),
                    L.t("Clear highlights on this page"))) { _, which ->
                    if (which == 0) savePdfCopy()
                    else { highlights.remove(pdfPage); saveHighlights(); hv.invalidate() }
                }.show()
        })
        bar.addView(toolButton("⌄", "", false, weight = 0.55f) { toggleChrome() })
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
            root.addView(hint("Pinch or double-tap to zoom · swipe for pages · edits save as a new PDF, original untouched."))
            prefs.edit().putBoolean("pdf_hint_seen", true).apply()
        }

        showOverlay(root) { closePdfToFiles() }
        gotoPage(pdfPage)
    }


    /**
     * Sharp zoom without a giant bitmap: render only the visible region
     * of the page at screen resolution via a transform matrix, drawn over
     * the full-page preview. Memory stays constant at any zoom.
     */
    private fun renderVisibleRegion() {
        val renderer = pdfRenderer ?: return
        val hv = highlightView ?: return
        val norm = hv.visibleNormRect() ?: return
        if (norm.width() <= 0f || norm.height() <= 0f) return
        val bmpW = min(1440, max(1, hv.width))
        val bmpH = min(2400, max(1, (bmpW * norm.height() / norm.width()).toInt()))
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

    private fun gotoPage(index: Int, zoomForRender: Float = 1f, keepTransform: Boolean = false) {
        if (index != pdfPage) { noteSheet?.let { content.removeView(it) }; noteSheet = null }
        synchronized(pdfLock) { gotoPageLocked(index, zoomForRender, keepTransform) }
    }

    private fun gotoPageLocked(index: Int, zoomForRender: Float, keepTransform: Boolean) {
        val renderer = pdfRenderer ?: return
        if (renderer.pageCount == 0) return
        pdfPage = index.coerceIn(0, renderer.pageCount - 1)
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
        pdfPageLabel?.text = "${pdfPage + 1} / ${renderer.pageCount}"
    }

    /** One output page: size in points plus how to draw it. */
    private class PageSpec(val w: Int, val h: Int, val draw: (Canvas) -> Unit)

    private fun rendererPageSpec(renderer: PdfRenderer, index: Int,
                                 strokes: List<List<Float>>?): PageSpec {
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
          }
        }
    }

    private fun drawStrokes(canvas: Canvas, strokes: List<List<Float>>, w: Float, h: Float) {
        val paint = Paint().apply {
            color = Color.argb(90, 255, 235, 59)
            style = Paint.Style.STROKE
            strokeWidth = w * 0.03f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
        }
        for (stroke in strokes) {
            if (stroke.size < 4) continue
            val path = Path()
            path.moveTo(stroke[0] * w, stroke[1] * h)
            var i = 2
            while (i + 1 < stroke.size) {
                path.lineTo(stroke[i] * w, stroke[i + 1] * h); i += 2
            }
            canvas.drawPath(path, paint)
        }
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
            specs.add(rendererPageSpec(renderer, i, highlights[i]))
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

    private fun exportMergedPdfs(uris: List<Uri>) {
        startExport("merged.pdf") { out ->
            val specs = mutableListOf<PageSpec>()
            val opened = mutableListOf<Pair<PdfRenderer, ParcelFileDescriptor>>()
            try {
                for (uri in uris) {
                    val fd = contentResolver.openFileDescriptor(uri, "r") ?: continue
                    val renderer = PdfRenderer(fd)
                    opened.add(renderer to fd)
                    for (i in 0 until renderer.pageCount) {
                        specs.add(rendererPageSpec(renderer, i, null))
                    }
                }
                writePdf(out, specs)
            } finally {
                for ((r, fd) in opened) { try { r.close() } catch (e: Exception) {}
                    try { fd.close() } catch (e: Exception) {} }
            }
        }
    }

    private fun startExport(suggestedName: String, writer: (OutputStream) -> Unit) {
        pendingExport = writer
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, suggestedName)
        }
        startActivityForResult(intent, REQ_CREATE)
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

    private fun displayName(uri: Uri): String {
        var name = "Document.pdf"
        try {
            contentResolver.query(uri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
        } catch (e: Exception) {}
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
        var blocks: MutableList<NoteStep> = mutableListOf()
    )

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
    }
    private fun docFromJson(o: JSONObject): NoteDoc {
        val d = NoteDoc(o.optString("id"), o.optString("title"),
            o.optString("subject").ifEmpty { null })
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
        saveHighlights()
        showUndoBar(L.t("Notes and highlights moved with the pages")) {
            prefs.edit().putString(notesKey, oldNotes).apply()
            highlights = oldHl
            saveHighlights()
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
        col.addView(cardView("New note", "Free blocks: question, step or note", "✎") {
            val list = standaloneNotes()
            val doc = NoteDoc(
                id = System.currentTimeMillis().toString(),
                title = L.t("Note") + " " + (list.size + 1),
                blocks = mutableListOf())
            list.add(0, doc)
            saveStandaloneNotes(list)
            openStandaloneNote(doc.id)
        })
        val notes = standaloneNotes()
        if (notes.isEmpty()) col.addView(hint("No notes yet."))
        for (doc in notes) {
            val subject = subjects().firstOrNull { it.id == doc.subjectId }?.name
            val sub = listOfNotNull(
                subject?.let { L.iso(it) },
                "${doc.blocks.size} " + L.t("blocks")).joinToString(" · ")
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
        val editor = buildNoteEditor(doc) {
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
        sheet.addView(buildNoteEditor(doc) { savePdfPageNote(uri, page, doc) },
            LinearLayout.LayoutParams(MATCH, 0, 1f))
        noteSheet = sheet
        content.addView(sheet)
    }

    // ----- the shared editor: free blocks, no imposed shape -----
    // A note is a list of user-added blocks (question / step / note,
    // any order). Each block: type chip on top (tap to change), free
    // text or a matrix grid, insert buttons (matrix / calculator /
    // converter), drag handle to reorder, long-press menu.
    private fun buildNoteEditor(doc: NoteDoc, save: () -> Unit): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(0, dp(6), 0, dp(90))
        }
        scroll.addView(col)
        lateinit var render: () -> Unit

        fun typeName(type: String): String = L.t(when (type) {
            "question" -> "Question"
            "step" -> "Step"
            else -> "Note"
        })
        fun addBlock(after: Int, block: NoteStep) {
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
                            val removed = doc.blocks.removeAt(index)
                            save(); render()
                            showUndoBar(L.t("Block deleted")) {
                                doc.blocks.add(
                                    index.coerceAtMost(doc.blocks.size), removed)
                                save(); render()
                            }
                        }
                        1 -> {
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
            if (doc.blocks.isEmpty())
                col.addView(hint("Empty note. Tap + to add a block."))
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
                if (block.label.isNotEmpty()) head.addView(TextView(this).apply {
                    text = block.label; textSize = 13f; setTextColor(textDim)
                    setPaddingRelative(dp(8), 0, 0, 0)
                })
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
                    card.addView(systemBlockView(block, { save() }) { render() })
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
                            block.text = it; save()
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
                card.addView(android.widget.HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false; addView(insertRow) })
                card.setOnLongClickListener { blockMenu(index); true }
                col.addView(card)
            }
            // + under the note: choose a type, adds an empty block.
            val addBtn = TextView(this).apply {
                text = "＋  " + L.t("Add block")
                textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(onAccent)
                background = rounded(accent, dp(14))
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
            col.addView(addBtn)
        }
        render()
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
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
                line.addView(EditText(this).apply {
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
    private class SystemResult(val lines: List<String>)

    private fun solveSystem(
        names: List<String>,
        augIn: List<List<Frac>>
    ): SystemResult {
        val lines = mutableListOf<String>()
        val rows = augIn.map { it.toMutableList() }.toMutableList()
        val m = rows.size
        val n = names.size
        if (m == 0 || n == 0) return SystemResult(listOf(L.t("Empty system")))
        fun fmtRow(r: List<Frac>) = r.joinToString("  ") { it.toString() }
        lines.add(L.t("Augmented matrix [A|b]:"))
        rows.forEach { lines.add("[ ${fmtRow(it)} ]") }
        val pivotColOfRow = mutableListOf<Int>()
        var r = 0
        for (c in 0 until n) {
            if (r >= m) break
            var piv = -1
            for (i in r until m) if (rows[i][c].n != 0L) { piv = i; break }
            if (piv < 0) continue
            if (piv != r) {
                val tmp = rows[r]; rows[r] = rows[piv]; rows[piv] = tmp
                lines.add("R${r + 1} ↔ R${piv + 1}")
            }
            val pv = rows[r][c]
            if (pv != Frac(1)) {
                for (j in c..n) rows[r][j] = rows[r][j] / pv
                lines.add("R${r + 1} = R${r + 1} / $pv")
            }
            for (i in 0 until m) {
                if (i == r) continue
                val factor = rows[i][c]
                if (factor.n == 0L) continue
                for (j in c..n) rows[i][j] = rows[i][j] - factor * rows[r][j]
                val sign = if (factor.n < 0) "+" else "-"
                val mag = if (factor.n < 0) -factor else factor
                lines.add("R${i + 1} = R${i + 1} $sign " +
                    (if (mag == Frac(1)) "" else "$mag") + "R${r + 1}")
            }
            pivotColOfRow.add(c)
            r++
        }
        lines.add(L.t("Reduced form:"))
        rows.forEach { lines.add("[ ${fmtRow(it)} ]") }
        // No solution: 0 = nonzero.
        for (row in rows) {
            if ((0 until n).all { row[it].n == 0L } && row[n].n != 0L) {
                lines.add(L.t("No solution") + " (0 = ${row[n]})")
                return SystemResult(lines)
            }
        }
        val pivotCols = pivotColOfRow.toSet()
        val freeCols = (0 until n).filter { it !in pivotCols }
        if (freeCols.isEmpty()) {
            lines.add(L.t("Unique solution:"))
            for ((rowIdx, c) in pivotColOfRow.withIndex())
                lines.add("${names[c]} = ${rows[rowIdx][n]}")
        } else {
            lines.add(L.t("Infinite solutions") + " — " +
                L.t("free variable") + ": " +
                freeCols.joinToString(", ") { names[it] })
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
                lines.add(sb.toString())
            }
            for (f in freeCols) lines.add("${names[f]} = " + L.t("free"))
        }
        return SystemResult(lines)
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
        block: NoteStep, save: () -> Unit, render: () -> Unit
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
        wrap.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(sizeRow) })
        val out = TextView(this).apply {
            textSize = 14f; setTextColor(textMain)
            typeface = Typeface.MONOSPACE
            setPaddingRelative(0, dp(8), 0, dp(4))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        btnRow.addView(chip("∑ " + L.t("Solve"), true) {
            val aug = block.rows.map { row ->
                row.map { Frac.parse(it.ifBlank { "0" }) }
            }
            if (aug.any { row -> row.any { it == null } }) {
                out.text = L.t("Numbers only, fractions like 3/4 are fine.")
            } else {
                val ns = names.take((block.rows.firstOrNull()?.size ?: 1) - 1)
                out.text = solveSystem(ns,
                    aug.map { row -> row.map { it!! } }).lines
                    .joinToString("\n")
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
    private fun showCalculatorTool() {
        val col = column().apply { setPaddingRelative(dp(20), dp(24), dp(20), dp(16)) }
        col.addView(backTitle("Calculator") { showTab(1) })
        var expr = ""
        var justEvaluated = false
        var deg = prefs.getBoolean("calc_deg", true)
        var inv = false
        val exprView = TextView(this).apply {
            textSize = 18f; setTextColor(textDim); gravity = Gravity.END
            minHeight = dp(28)
        }
        val resultView = TextView(this).apply {
            text = "0"; textSize = 44f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.END
            maxLines = 1; ellipsize = TextUtils.TruncateAt.START
            setPaddingRelative(0, dp(4), 0, dp(14))
        }
        val memView = TextView(this).apply {
            textSize = 13f; setTextColor(textDim)
        }
        val histView = TextView(this).apply {
            textSize = 13f; setTextColor(textDim)
            val h = prefs.getString("calc_history", "") ?: ""
            text = if (h.isEmpty()) "" else L.t("History") + "\n" + h
            setPaddingRelative(0, dp(10), 0, 0)
        }
        fun fmt(v: Double): String = when {
            v.isNaN() || v.isInfinite() -> L.t("Error")
            v == Math.floor(v) && kotlin.math.abs(v) < 1e15 -> v.toLong().toString()
            else -> String.format(java.util.Locale.US, "%.10g", v).trimEnd('0').trimEnd('.')
        }
        fun refresh() {
            exprView.text = expr
            memView.text = if (calcMemory != 0.0) "M = ${fmt(calcMemory)}" else ""
        }
        fun evaluate(): Double? {
            val v = ExprParser(expr, deg).parse()
            if (v == null) { resultView.text = L.t("Error"); return null }
            resultView.text = fmt(v)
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
                        val hist = (listOf(line) + old).take(8).joinToString("\n")
                        prefs.edit().putString("calc_history", hist).apply()
                        histView.text = L.t("History") + "\n" + hist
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
                ExprParser(expr, deg).parse()?.let { resultView.text = fmt(it) }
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
        col.addView(histView)
        col.addView(modeRow)
        for (rowKeys in sciKeys) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (key in rowKeys) {
                row.addView(TextView(this).apply {
                    text = key; textSize = 15f; gravity = Gravity.CENTER
                    setTextColor(accent)
                    background = rounded(card, dp(14))
                    setPaddingRelative(0, dp(11), 0, dp(11))
                    layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                    setOnClickListener { press(key) }
                })
            }
            col.addView(row)
        }
        for (rowKeys in keys) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (key in rowKeys) {
                val isOp = key in listOf("÷", "×", "−", "+", "=", "%", "C", "⌫")
                row.addView(TextView(this).apply {
                    text = key; textSize = 20f; gravity = Gravity.CENTER
                    typeface = if (isOp) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(when {
                        key == "=" -> onAccent
                        isOp -> accent
                        else -> textMain
                    })
                    background = rounded(if (key == "=") accent else card, dp(16))
                    setPaddingRelative(0, dp(16), 0, dp(16))
                    layoutParams = LinearLayout.LayoutParams(0, WRAP,
                        if (key == "0") 3f else 1f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                    setOnClickListener { press(key) }
                })
            }
            col.addView(row)
        }
        col.addView(cardView("Matrix calculator",
            "Determinant, inverse, transpose and more", "▦") {
            showMatrixCalculatorTool()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(14)
        })
        col.addView(cardView("System of equations",
            "Solve unknowns x1, x2, x3 with exact fractions", "x₁") {
            showSystemTool()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        })
        refresh()
        showOverlay(scroll(col)) { showTab(1) }
    }

    private fun showSystemTool() {
        val doc = NoteDoc(blocks = mutableListOf(systemBlock()))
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
        var onSwipePage: ((Int) -> Unit)? = null
        var onZoomSettled: ((Float) -> Unit)? = null
        var onPanSettled: (() -> Unit)? = null
        var onEdgeClose: (() -> Unit)? = null
        var onTap: (() -> Unit)? = null
        private var regionBmp: Bitmap? = null
        private var regionNorm: RectF? = null
        fun currentZoom() = zoom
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
        private val bmpPaint = Paint().apply { isFilterBitmap = true; isAntiAlias = true }
        private val shadowPaint = Paint().apply {
            color = Color.argb(90, 0, 0, 0); isAntiAlias = true
        }
        private val pageBgPaint = Paint().apply { color = Color.WHITE }

        private val scaler = ScaleGestureDetector(context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    zoomAbout(d.focusX, d.focusY, zoom * d.scaleFactor)
                    return true
                }
                override fun onScaleEnd(d: ScaleGestureDetector) {
                    onZoomSettled?.invoke(zoom)
                }
            })
        private val gestures = GestureDetector(context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (highlightMode) return true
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
            val byHeight = max(1f, height - 2f * pad) * pageW / pageH
            return min(byWidth, byHeight)
        }
        private fun pagePxH() = pagePxW() * pageH / pageW
        private fun originX() = (width - pagePxW() * zoom) / 2 + panX
        private fun originY(): Float {
            val h = pagePxH() * zoom
            val base = if (h <= height - 2 * pad) (height - h) / 2 else pad
            return base + panY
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
            val rect = RectF(ox, oy, ox + w, oy + h)
            canvas.drawRoundRect(RectF(ox, oy + dp(3), ox + w, oy + h + dp(3)),
                dp(4).toFloat(), dp(4).toFloat(), shadowPaint)
            canvas.drawRect(rect, pageBgPaint)
            canvas.drawBitmap(bmp, null, rect, bmpPaint)
            val rb = regionBmp; val rn = regionNorm
            if (rb != null && rn != null && !rb.isRecycled) {
                canvas.drawBitmap(rb, null, RectF(
                    ox + rn.left * w, oy + rn.top * h,
                    ox + rn.right * w, oy + rn.bottom * h), bmpPaint)
            }
            val sr = pdfSearchRect
            if (sr != null && pdfSearchPage == pdfPage) {
                canvas.drawRect(RectF(ox + sr.left * w, oy + sr.top * h,
                    ox + sr.right * w, oy + sr.bottom * h),
                    Paint().apply { color = Color.argb(110, 250, 204, 21) })
            }
            canvas.save()
            canvas.translate(ox, oy)
            val strokes = highlights[pdfPage]?.toMutableList() ?: mutableListOf()
            currentStroke?.let { strokes.add(it) }
            drawStrokes(canvas, strokes, w, h)
            canvas.restore()
        }

        private fun toNormalized(x: Float, y: Float): Pair<Float, Float> =
            ((x - originX()) / (pagePxW() * zoom)) to
            ((y - originY()) / (pagePxH() * zoom))

        override fun onTouchEvent(event: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(
                highlightMode || zoom > 1.05f || pagePxH() * zoom > height)
            if (!highlightMode) {
                scaler.onTouchEvent(event)
                gestures.onTouchEvent(event)
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.x; lastY = event.y
                    downX = event.x; downY = event.y
                    if (highlightMode) {
                        val (nx, ny) = toNormalized(event.x, event.y)
                        currentStroke = mutableListOf(nx, ny)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (highlightMode) {
                        val (nx, ny) = toNormalized(event.x, event.y)
                        currentStroke?.add(nx); currentStroke?.add(ny)
                        invalidate()
                    } else if (event.pointerCount == 1 && !scaler.isInProgress) {
                        panX += event.x - lastX; panY += event.y - lastY
                        lastX = event.x; lastY = event.y
                        clampPan(); invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (highlightMode) {
                        currentStroke?.let { stroke ->
                            if (stroke.size >= 4) {
                                highlights.getOrPut(pdfPage) { mutableListOf() }.add(stroke)
                                saveHighlights()
                            }
                        }
                        currentStroke = null
                        invalidate()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && zoom > 1.05f) {
                        onPanSettled?.invoke()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && zoom <= 1.05f) {
                        val dx = event.x - downX; val dy = event.y - downY
                        val fromStartEdge = if (L.ar) downX > width - dp(28) else downX < dp(28)
                        val inward = if (L.ar) dx < -dp(70) else dx > dp(70)
                        when {
                            fromStartEdge && inward &&
                                kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f ->
                                onEdgeClose?.invoke()
                            kotlin.math.abs(dx) > dp(70) &&
                                kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f ->
                                onSwipePage?.invoke(if (dx < 0) 1 else -1)
                            kotlin.math.abs(dx) < dp(12) && kotlin.math.abs(dy) < dp(12) ->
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
        col.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPaddingRelative(0, dp(14), 0, 0)
            addView(chipRow)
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
            if (requestCode == REQ_CREATE) pendingExport = null
            return
        }
        when (requestCode) {
            REQ_TREE -> {
                val uri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
                val writer = pendingExport ?: return
                pendingExport = null
                toast("Saving PDF…")
                Thread {
                    val ok = try {
                        contentResolver.openOutputStream(uri)?.use { writer(it) }
                        true
                    } catch (e: Exception) { false }
                    runOnUiThread { toast(if (ok) "PDF saved" else "Saving failed") }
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
        addView(child)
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
        setTextColor(if (selected) accent else textDim)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (outline) Color.TRANSPARENT else if (selected) blend(bg, accent, 0.12f) else card)
            setStroke(dp(1), if (selected) blend(cardStroke, accent, 0.55f) else cardStroke)
        }
        setPaddingRelative(dp(14), dp(6), dp(14), dp(6))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) }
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

    private fun searchBox(hintText: String, onChange: (String) -> Unit) = EditText(this).apply {
        hint = L.t(hintText)
        setHintTextColor(textDim)
        setTextColor(textMain)
        textSize = 16f
        background = rounded(card, dp(16))
        setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = onChange(s?.toString() ?: "")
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
        private const val REQ_IMAGES = 13
        private const val REQ_PDFS = 14
        private val TOOLS = listOf(
            "Scheduled tool" to "Runs once a day on its own",
            "Expenses" to "Light money and expense tracking",
            "Trim & compress" to "Video and audio, to save space",
            "My files" to "Cloud drive and course materials",
            "Screen recording" to "Later phase"
        )
    }
}
