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
        currentTab = savedInstanceState?.getInt("tab", 0) ?: 0
        apps = loadLaunchableApps()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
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
        val labels = listOf("⌂\nHome", "⚙\nTools", "▤\nStudy", "▦\nAll")
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(card)
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        navButtons = labels.mapIndexed { index, label ->
            TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 13f
                setLineSpacing(0f, 1.15f)
                setPadding(0, dp(7), 0, dp(7))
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
            text = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date())
            textSize = 14f; setTextColor(textDim); setPadding(0, 0, 0, dp(16))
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
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener { showSchedule() }
        }
        row.addView(iconChip("◷"))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = "Nothing scheduled"; textSize = 17f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
        })
        texts.addView(TextView(this).apply {
            text = "Your nearest thing will live here"
            textSize = 13f; setTextColor(textDim); setPadding(0, dp(3), 0, 0)
        })
        texts.addView(TextView(this).apply {
            text = "＋  Add schedule"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(onAccent)
            background = rounded(accent, dp(12))
            setPadding(dp(12), dp(8), dp(12), dp(8))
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
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }
            setOnClickListener { showSchedule() }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val catRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        catRow.addView(TextView(this).apply {
            text = (if (priority) "★ " else "") + categoryName(item.categoryId).uppercase()
            textSize = 11f; typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f; setTextColor(textDim)
        })
        texts.addView(catRow)
        texts.addView(TextView(this).apply {
            text = item.title; textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(5), 0, 0)
        })
        val countdownText = TextView(this).apply {
            text = formatWhen(item.at)
            textSize = 13f; setTextColor(textDim)
            fontFeatureSettings = "tnum"
            setPadding(0, dp(3), 0, 0)
        }
        texts.addView(countdownText)
        countdownTexts.add(countdownText to item)
        val linked = subjects().firstOrNull { it.id == item.subjectId }
        texts.addView(TextView(this).apply {
            text = if (linked != null) "Open ${linked.name} files" else "Open subject files"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(onAccent)
            background = rounded(accent, dp(12))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) }
            setOnClickListener {
                if (linked != null) openSubject(linked,
                    DocumentsContract.getTreeDocumentId(Uri.parse(linked.treeUri)), linked.name)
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
        if (diff <= 0) return "now" to ""
        val mins = diff / 60000
        val days = mins / 1440; val hours = (mins % 1440) / 60; val m = mins % 60
        return when {
            days > 0 -> "$days" to if (days == 1L) "day" else "days"
            hours > 0 -> "$hours" to if (hours == 1L) "hour" else "hours"
            else -> "${max(1, m)}" to "min"
        }
    }

    private fun addAppsSection(col: LinearLayout) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(18), 0, dp(10))
        }
        val groupName = selectedGroupId?.let { id -> groups().firstOrNull { it.id == id }?.name }
        header.addView(View(this).apply {
            background = rounded(accent, dp(2))
        }, LinearLayout.LayoutParams(dp(3), dp(16)).apply { marginEnd = dp(9) })
        header.addView(TextView(this).apply {
            text = (groupName ?: "Daily apps").uppercase()
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.14f; setTextColor(textMain)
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
            setPadding(0, dp(18), 0, 0)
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
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(g.name)
            .setItems(arrayOf("Rename", "Delete group")) { _, which ->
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
            setPadding(dp(2), dp(8), dp(2), dp(8))
        }
        val tile = FrameLayout(this).apply {
            background = rounded(blend(card, accent, 0.07f), dp(16))
            setPadding(dp(7), dp(7), dp(7), dp(7))
        }
        tile.addView(ImageView(this).apply { setImageDrawable(iconFor(pkg)) },
            FrameLayout.LayoutParams(dp(46), dp(46)))
        cell.addView(tile, LinearLayout.LayoutParams(WRAP, WRAP))
        cell.addView(TextView(this).apply {
            text = entry?.label ?: pkg
            textSize = 12f; setTextColor(textMain); gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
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
        val listView = ListView(this).apply { divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT); dividerHeight = dp(8); setPadding(dp(2), dp(4), dp(2), dp(4)); clipToPadding = false }
        val adapter = appListAdapter { shown }
        listView.adapter = adapter
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        box.addView(searchBox("Search apps") { q ->
            shown = if (q.isBlank()) apps else apps.filter { it.label.contains(q, true) }
            adapter.notifyDataSetChanged()
        })
        box.addView(listView, LinearLayout.LayoutParams(MATCH, dp(420)))
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Add app").setView(box)
            .setNegativeButton("Cancel", null).show()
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
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    layoutParams = android.widget.AbsListView.LayoutParams(MATCH, WRAP).apply {
                        // vertical gap comes from the divider height set on the list
                    }
                    addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(42), dp(42)))
                    addView(TextView(this@MainActivity).apply {
                        textSize = 16f; setTextColor(textMain); setPadding(dp(14), 0, 0, 0)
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
        if (id.isBlank()) "" else schedCategories().firstOrNull { it.id == id }?.name ?: ""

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
                setPadding(dp(20), dp(36), dp(20), dp(36))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(24) }
            }
            empty.addView(TextView(this).apply {
                text = "Nothing scheduled yet"
                textSize = 16f; setTextColor(textDim); gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(18))
            })
            empty.addView(TextView(this).apply {
                text = "＋  Add schedule"
                textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(bg); gravity = Gravity.CENTER
                background = rounded(accent, dp(12))
                setPadding(dp(22), dp(12), dp(22), dp(12))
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
            val label = if (c.id == priorityId) "★ ${c.name}" else c.name
            val chipView = chip(label, schedFilterCatId == c.id) {
                schedFilterCatId = c.id; showSchedule()
            }
            chipView.setOnLongClickListener { schedCategoryMenu(c); true }
            row.addView(chipView)
        }
        row.addView(TextView(this).apply {
            text = "ⓘ"; textSize = 16f; setTextColor(textDim)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity, android.R.style.Theme_Material_Dialog_Alert)
                    .setMessage("Long-press a category to rename, delete, or make it the ★ priority shown first on Home.")
                    .setPositiveButton("OK", null).show()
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
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(c.name)
            .setItems(arrayOf("★ Make priority on Home", "Rename", "Delete category")) { _, which ->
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
            setPadding(dp(14), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) }
            alpha = if (isPast) 0.55f else 1f
            setOnClickListener { editScheduleItem(item) }
        }
        val dateBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(blend(card, categoryColor(item.categoryId), 0.20f), dp(14))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        dateBlock.addView(TextView(this).apply {
            text = cal.get(Calendar.DAY_OF_MONTH).toString()
            textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); gravity = Gravity.CENTER
        })
        dateBlock.addView(TextView(this).apply {
            text = SimpleDateFormat("MMM", Locale.getDefault()).format(Date(item.at)).uppercase()
            textSize = 10f; letterSpacing = 0.1f; setTextColor(textDim); gravity = Gravity.CENTER
        })
        row.addView(dateBlock)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = item.title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        subRow.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(categoryColor(item.categoryId))
            }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
        subRow.addView(TextView(this).apply {
            text = (categoryName(item.categoryId).takeIf { it.isNotBlank() }
                        ?.plus(" · ") ?: "") +
                SimpleDateFormat("EEE, h:mm a", Locale.getDefault()).format(Date(item.at)) +
                if (isPast) "" else "  ·  " + remaining(item.at)
            textSize = 13f; setTextColor(textDim)
        })
        texts.addView(subRow)
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.setOnLongClickListener {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(item.title)
                .setItems(arrayOf("Edit", "Delete")) { _, which ->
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
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val titleInput = EditText(this).apply {
            hint = "Title"
            setSingleLine(true)
            setText(existing?.title ?: "")
            setSelection(text.length)
            setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(16))
            setPadding(dp(16), dp(14), dp(16), dp(14))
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
            setPadding(dp(10), dp(12), dp(10), dp(12))
        }
        val dateBtn = whenButton()
        val timeBtn = whenButton()
        fun refreshWhen() {
            dateBtn.text = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(cal.time)
            timeBtn.text = SimpleDateFormat("h:mm a", Locale.getDefault()).format(cal.time)
        }
        refreshWhen()
        dateBtn.setOnClickListener {
            DatePickerDialog(this, android.R.style.Theme_Material_Dialog_Alert, { _, y, m, d -> cal.set(y, m, d); refreshWhen() },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        timeBtn.setOnClickListener {
            TimePickerDialog(this, android.R.style.Theme_Material_Dialog_Alert, { _, h, min ->
                cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, min)
                cal.set(Calendar.SECOND, 0); refreshWhen()
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), false).show()
        }
        fun labeled(label: String, btn: TextView): View =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = label; textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = 0.12f; setTextColor(textDim)
                    setPadding(dp(2), 0, 0, dp(6))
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
            text = "★  Make this category the priority"
            textSize = 15f; setTextColor(accent)
            setPadding(0, dp(14), 0, dp(4))
            setOnClickListener {
                prefs.edit().putString("priority_cat", chosenCatId).apply()
                refreshCats()
            }
        }
        refreshCats = {
            catRow.removeAllViews()
            val priorityId = prefs.getString("priority_cat", null)
            for (c in schedCategories()) {
                val label = if (c.id == priorityId) "★ ${c.name}" else c.name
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
            setPadding(0, dp(14), 0, dp(8))
        }
        fun refreshSubj() {
            val name = subjects().firstOrNull { it.id == chosenSubjectId }?.name
            subjBtn.text = "▤  " + (name ?: "No linked subject")
        }
        refreshSubj()
        subjBtn.setOnClickListener {
            val subs = subjects()
            val names = listOf("No linked subject") + subs.map { it.name }
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Linked subject")
                .setItems(names.toTypedArray()) { _, i ->
                    chosenSubjectId = if (i == 0) "" else subs[i - 1].id
                    refreshSubj()
                }.show()
        }
        box.addView(subjBtn)
        lateinit var dialog: AlertDialog
        if (existing != null) {
            box.addView(TextView(this).apply {
                text = "Delete"
                textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#FF5252")); gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), Color.parseColor("#FF5252"))
                }
                setPadding(dp(12), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
                setOnClickListener {
                    saveSchedule(scheduleItems().filter { it.id != existing.id })
                    dialog.dismiss(); showSchedule()
                }
            })
        }
        dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (existing == null) "Add item" else "Edit item")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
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
            .setNegativeButton("Cancel", null)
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
        SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(at))

    private fun remaining(at: Long): String {
        val diff = at - System.currentTimeMillis()
        if (diff <= 0) return "now"
        val mins = diff / 60000
        val days = mins / 1440
        val hours = (mins % 1440) / 60
        val m = mins % 60
        return when {
            days > 0 -> "in ${days}d ${hours}h"
            hours > 0 -> "in ${hours}h ${m}m"
            else -> "in ${max(1, m)}m"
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
            setPadding(0, dp(12), 0, 0)
        }
        val input = EditText(this).apply {
            hint = hintText
            setHintTextColor(textDim); setTextColor(textMain); textSize = 15f
            background = rounded(card, dp(14))
            setPadding(dp(14), dp(12), dp(14), dp(12))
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
                setPadding(dp(16), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    bottomMargin = dp(10)
                }
            }
            row.addView(TextView(this).apply {
                text = names[key] ?: key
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
                openSubject(s, DocumentsContract.getTreeDocumentId(Uri.parse(s.treeUri)), s.name)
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
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(s.name)
            .setItems(arrayOf("Rename", "Remove subject")) { _, which ->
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

    private fun openSubject(s: Subject, docId: String, heading: String) {
        val treeUri = Uri.parse(s.treeUri)
        val col = column()
        col.addView(backTitle(heading) {
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            if (docId == rootId) showTab(2)
            else openSubject(s, rootId, s.name)
        })
        val files = listFolder(treeUri, docId)
        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        headRow.addView(TextView(this).apply {
            text = if (files.isEmpty()) "No supported files here"
                   else "${files.size} file" + if (files.size == 1) "" else "s"
            textSize = 13f; setTextColor(textDim)
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        headRow.addView(chip("↻ Refresh", false) { openSubject(s, docId, heading) })
        col.addView(headRow)
        if (files.isEmpty()) col.addView(hint("Supported: PDF, Word, PowerPoint, images, video."))
        for (f in files) col.addView(fileCard(treeUri, f) {
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, f.docId)
            when {
                f.isDir -> openSubject(s, f.docId, f.name)
                isPdf(f) -> openPdf(uri)
                isImage(f) -> openImage(uri, f.name)
                isVideo(f) -> openVideo(uri, f.name)
                else -> openExternal(uri, f.mime)
            }
        })
        showOverlay(scroll(col)) { showTab(2) }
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
            setPadding(dp(12), dp(12), dp(16), dp(12))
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
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        thumbFrame.addView(badge, FrameLayout.LayoutParams(WRAP, WRAP,
            Gravity.BOTTOM or Gravity.START).apply { marginStart = dp(5); bottomMargin = dp(5) })
        row.addView(thumbFrame)
        if (!f.isDir && (isPdf(f) || isImage(f) || isVideo(f))) {
            loadThumbnail(uri, f, thumb)
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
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
            text = kind + if (f.size >= 0 && !f.isDir) "  ·  " + formatSize(f.size) else ""
            textSize = 13f; setTextColor(textDim); setPadding(0, dp(4), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(TextView(this).apply {
            text = "›"; textSize = 20f; setTextColor(textDim)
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

    private fun openImage(uri: Uri, name: String) {
        val col = column()
        col.addView(backTitle(name) { showTab(2) })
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
        showOverlay(scroll(col)) { showTab(2) }
    }

    private fun openVideo(uri: Uri, name: String) {
        val col = column()
        col.addView(backTitle(name) { showTab(2) })
        val video = VideoView(this)
        val controller = MediaController(this)
        controller.setAnchorView(video)
        video.setMediaController(controller)
        video.setVideoURI(uri)
        video.setOnPreparedListener { it.start() }
        video.setOnErrorListener { _, _, _ -> toast("Could not play this video"); true }
        col.addView(video, LinearLayout.LayoutParams(MATCH, dp(280)))
        col.addView(hint("Tap the video for play/pause and seek controls."))
        showOverlay(scroll(col)) { video.stopPlayback(); showTab(2) }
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

    private fun openPdf(uri: Uri) {
        closePdf()
        try {
            pdfFd = contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalStateException("no fd")
            pdfRenderer = PdfRenderer(pdfFd!!)
        } catch (e: Exception) {
            toast("Could not open this PDF"); closePdf(); return
        }
        pdfUri = uri
        pdfPage = 0
        highlightMode = false
        pdfTitle = displayName(uri)
        highlights = loadHighlights(uri)
        showPdfViewer()
    }

    private fun closePdf() {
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
                           onClick: () -> Unit): TextView = TextView(this).apply {
        text = "$icon\n$label"
        textSize = 11f; gravity = Gravity.CENTER
        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        setSingleLine(false)
        includeFontPadding = false
        setLineSpacing(0f, 1.2f)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setTextColor(if (selected) onAccent else textMain)
        background = rounded(if (selected) accent else card, dp(12))
        setPadding(dp(4), dp(8), dp(4), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            marginStart = dp(4); marginEnd = dp(4)
        }
        setOnClickListener { onClick() }
    }

    private fun showPdfViewer() {
        pdfRenderer ?: return
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(14), dp(14), dp(14), dp(10))
        }
        // Top bar: back, title, page indicator, prev/next.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        top.addView(TextView(this).apply {
            text = "‹"; textSize = 30f; setTextColor(accent)
            setPadding(0, 0, dp(12), 0)
            setOnClickListener { closePdf(); showTab(currentTab) }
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
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) }
        }
        top.addView(pdfPageLabel)
        top.addView(chip("›", false) { gotoPage(pdfPage + 1) })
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
        root.addView(hv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Bottom toolbar: four grouped actions, secondary ones in Pages sheet.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        lateinit var highlightBtn: TextView
        fun refreshHighlightBtn() {
            highlightBtn.text = "✎\n" + if (highlightMode) "Highlight ON" else "Highlight"
            highlightBtn.setTextColor(if (highlightMode) onAccent else textMain)
            highlightBtn.background = rounded(if (highlightMode) accent else card, dp(12))
            highlightBtn.typeface = if (highlightMode) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        highlightBtn = toolButton("✎", "Mark", highlightMode) {
            highlightMode = !highlightMode; refreshHighlightBtn()
        }
        bar.addView(highlightBtn)
        bar.addView(toolButton("↩", "Undo", false) {
            val strokes = highlights[pdfPage]
            if (!strokes.isNullOrEmpty()) {
                strokes.removeAt(strokes.size - 1)
                saveHighlights(); hv.invalidate()
            }
        })
        bar.addView(toolButton("＋", "New", false) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Add page after ${pdfPage + 1}")
                .setItems(arrayOf("Blank page", "Image page")) { _, which ->
                    if (which == 0) addBlankPage()
                    else pickImages { uris -> uris.firstOrNull()?.let { addImagePage(it) } }
                }.show()
        })
        bar.addView(toolButton("✕", "Delete", false) { deleteCurrentPage() })
        bar.addView(toolButton("▧", "Images", false) {
            pickImages { uris -> if (uris.isNotEmpty()) exportImagesToPdf(uris) }
        })
        bar.addView(toolButton("⧉", "Merge", false) {
            pickPdfs(multiple = true) { uris -> if (uris.isNotEmpty()) exportMergedPdfs(uris) }
        })
        bar.addView(toolButton("⋯", "More", false) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(pdfTitle)
                .setItems(arrayOf("Save copy with highlights",
                    "Clear highlights on this page")) { _, which ->
                    if (which == 0) savePdfCopy()
                    else { highlights.remove(pdfPage); saveHighlights(); hv.invalidate() }
                }.show()
        })
        root.addView(bar)
        if (!prefs.getBoolean("pdf_hint_seen", false)) {
            root.addView(hint("Pinch or double-tap to zoom · swipe for pages · edits save as a new PDF, original untouched."))
            prefs.edit().putBoolean("pdf_hint_seen", true).apply()
        }

        showOverlay(root) { closePdf(); showTab(currentTab) }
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
        val specs = currentSpecs(skipPage = pdfPage)
        startExport(pdfTitle.removeSuffix(".pdf") + "-edited.pdf") { out -> writePdf(out, specs) }
    }

    private fun addBlankPage() {
        val renderer = pdfRenderer ?: return
        val page = renderer.openPage(pdfPage)
        val spec = PageSpec(page.width, page.height) {}
        page.close()
        val specs = currentSpecs(insertAfter = pdfPage, inserted = spec)
        startExport(pdfTitle.removeSuffix(".pdf") + "-edited.pdf") { out -> writePdf(out, specs) }
    }

    private fun addImagePage(uri: Uri) {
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

        private val pad get() = dp(10).toFloat()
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
                        if (kotlin.math.abs(dx) > dp(70) &&
                            kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                            onSwipePage?.invoke(if (dx < 0) 1 else -1)
                        }
                    }
                }
            }
            return true
        }
    }

    // ---------- All apps ----------

    private fun allScreen(initialQuery: String): View {
        val col = column().apply { setPadding(dp(20), dp(24), dp(20), dp(8)) }
        col.addView(title("All apps"))
        var shown = apps
        val listView = ListView(this).apply { divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT); dividerHeight = dp(8); setBackgroundColor(bg); setPadding(dp(20), dp(4), dp(20), dp(80)); clipToPadding = false }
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
            setPadding(0, dp(14), 0, 0)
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
        val pinLabel = if (entry.pkg in pinned) "Remove from Home" else "Pin to Home"
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(entry.label)
            .setItems(arrayOf(pinLabel, "Add to group…")) { _, which ->
                if (which == 0) {
                    val list = pinnedPkgs()
                    if (entry.pkg in list) list.remove(entry.pkg) else list.add(entry.pkg)
                    savePinned(list)
                    toast(if (entry.pkg in list) "Pinned to Home" else "Removed from Home")
                } else {
                    val gs = groups()
                    val names = gs.map { it.name } + "+ New group"
                    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Add to group")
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
        setPadding(dp(20), dp(24), dp(20), dp(110))
    }

    private fun scroll(child: View) = ScrollView(this).apply {
        setBackgroundColor(bg)
        addView(child)
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 30f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        setPadding(0, 0, 0, dp(2))
    }

    private fun backTitle(text: String, back: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }
        row.addView(TextView(this).apply {
            this.text = "‹"
            textSize = 30f; setTextColor(accent)
            setPadding(0, 0, dp(14), 0)
            setOnClickListener { back() }
        })
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 24f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        return row
    }

    private fun sectionLabel(text: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(24), 0, dp(12))
        }
        row.addView(View(this).apply {
            background = rounded(accent, dp(2))
        }, LinearLayout.LayoutParams(dp(3), dp(16)).apply { marginEnd = dp(9) })
        row.addView(TextView(this).apply {
            this.text = text.uppercase()
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.14f; setTextColor(textMain)
        })
        return row
    }

    private fun hint(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(textDim)
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun chip(text: String, selected: Boolean, outline: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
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
        setPadding(dp(14), dp(6), dp(14), dp(6))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun smallBtn(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(accent)
        gravity = Gravity.CENTER
        background = rounded(card, dp(10))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            marginStart = dp(2); marginEnd = dp(2); topMargin = dp(6)
        }
        setOnClickListener { onClick() }
    }

    private fun searchBox(hintText: String, onChange: (String) -> Unit) = EditText(this).apply {
        hint = hintText
        setHintTextColor(textDim)
        setTextColor(textMain)
        textSize = 16f
        background = rounded(card, dp(16))
        setPadding(dp(16), dp(14), dp(16), dp(14))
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
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }
            setOnClickListener { onClick() }
        }
        if (icon != null) row.addView(iconChip(icon))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        if (subtitle.isNotBlank()) texts.addView(TextView(this).apply {
            text = subtitle; textSize = 13f; setTextColor(textDim); setPadding(0, dp(3), 0, 0)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (chevron) row.addView(TextView(this).apply {
            text = "›"; textSize = 20f; setTextColor(textDim)
        })
        return row
    }

    private fun textDialog(title: String, hintText: String, initial: String,
                           onDone: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = hintText
            setSingleLine(true)
            setText(initial)
            setSelection(text.length)
            setTextColor(textMain); setHintTextColor(textDim)
            background = rounded(card, dp(16))
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Save") { _, _ -> onDone(input.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), cardStroke)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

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
