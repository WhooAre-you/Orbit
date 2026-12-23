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
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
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
    private data class ScheduleItem(val id: String, var title: String, var at: Long, var categoryId: String = "")
    private data class SchedCategory(val id: String, var name: String)
    private data class Group(val id: String, var name: String, val apps: MutableList<String>)
    private data class Subject(val id: String, var name: String, val treeUri: String)
    private data class DocFile(val name: String, val mime: String, val docId: String, val isDir: Boolean)

    // Appearance: user-chosen background/accent, persisted locally.
    // Defaults stay white/silver on true black.
    private val bg: Int get() = prefs.getInt("bg_color", Color.BLACK)
    private val accent: Int get() = prefs.getInt("accent_color", getColor(R.color.accent))
    private val isLightBg: Boolean get() {
        val c = bg
        return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) > 150
    }
    private val card: Int get() = blend(bg, if (isLightBg) Color.BLACK else Color.WHITE, 0.08f)
    private val cardStroke: Int get() = blend(bg, if (isLightBg) Color.BLACK else Color.WHITE, 0.22f)
    private val textMain: Int get() = if (isLightBg) Color.BLACK else Color.WHITE
    private val textDim: Int get() = if (isLightBg) Color.parseColor("#555555")
                                     else Color.parseColor("#9CA3AF")

    private fun blend(a: Int, b: Int, f: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())

    private lateinit var prefs: SharedPreferences
    private lateinit var content: FrameLayout
    private lateinit var navButtons: List<TextView>
    private var apps: List<AppEntry> = emptyList()
    private val iconCache = HashMap<String, android.graphics.drawable.Drawable?>()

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
    private var highlightMode = false
    private var highlights = HashMap<Int, MutableList<MutableList<Float>>>()
    private var highlightView: HighlightView? = null
    private var pdfPageLabel: TextView? = null
    private var pdfTitle = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("orbit", MODE_PRIVATE)
        apps = loadLaunchableApps()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(buildNav())
        setContentView(root)
        showTab(0)
        UpdateChecker.maybeCheck(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val back = overlayBack
        if (back != null) back() else super.onBackPressed()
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
        val labels = listOf("Home", "Tools", "Study", "All")
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(card)
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        navButtons = labels.mapIndexed { index, label ->
            TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 14f
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { showTab(index) }
                nav.addView(this, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
        }
        return nav
    }

    private fun showTab(index: Int) {
        currentTab = index
        overlayBack = null
        if (index != 0) editMode = false
        closePdf()
        navButtons.forEachIndexed { i, btn ->
            btn.setTextColor(if (i == index) accent else textDim)
            btn.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            btn.background = if (i == index) rounded(card, dp(14)) else null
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
        val col = column()
        col.addView(title(greeting()))
        col.addView(searchBox("Search apps and tools") { q ->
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
        val priorityId = prefs.getString("priority_cat", null)
        val priorityNext = if (priorityId == null) null
            else upcoming.filter { it.categoryId == priorityId }.minByOrNull { it.at }
        if (priorityNext != null) {
            // Priority category stays on top, never displaced by other items.
            val catName = schedCategories().firstOrNull { it.id == priorityId }?.name ?: "Priority"
            col.addView(cardView(
                "★ ${priorityNext.title}",
                "$catName · ${formatWhen(priorityNext.at)}  ·  ${remaining(priorityNext.at)}"
            ) { showSchedule() })
            val other = upcoming.filter { it.categoryId != priorityId }.minByOrNull { it.at }
            if (other != null) {
                col.addView(cardView(other.title,
                    "${formatWhen(other.at)}  ·  ${remaining(other.at)}") { showSchedule() })
            }
        } else {
            val next = upcoming.minByOrNull { it.at }
            col.addView(cardView(
                next?.title ?: "Nothing scheduled",
                if (next == null) "Tap to add your schedule"
                else "${formatWhen(next.at)}  ·  ${remaining(next.at)}"
            ) { showSchedule() })
        }
    }

    private fun addAppsSection(col: LinearLayout) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(18), 0, dp(10))
        }
        val groupName = selectedGroupId?.let { id -> groups().firstOrNull { it.id == id }?.name }
        header.addView(TextView(this).apply {
            text = groupName ?: "Daily apps"
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(accent)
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
            col.addView(cardView("+ Add app", "Pick from installed apps") {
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
        AlertDialog.Builder(this)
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
        cell.addView(ImageView(this).apply { setImageDrawable(iconFor(pkg)) },
            LinearLayout.LayoutParams(dp(52), dp(52)))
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
        val listView = ListView(this).apply { divider = null }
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
        val dialog = AlertDialog.Builder(this).setTitle("Add app").setView(box)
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
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                    addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(40), dp(40)))
                    addView(TextView(this@MainActivity).apply {
                        textSize = 16f; setTextColor(textMain); setPadding(dp(14), 0, 0, 0)
                    })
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
            out.add(ScheduleItem(o.getString("id"), o.getString("title"), o.getLong("at"), o.optString("cat", "")))
        }
        return out
    }

    private fun saveSchedule(list: List<ScheduleItem>) {
        val arr = JSONArray()
        for (s in list) arr.put(JSONObject().put("id", s.id).put("title", s.title).put("at", s.at).put("cat", s.categoryId))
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
        schedCategories().firstOrNull { it.id == id }?.name ?: "Other"

    private fun showSchedule() {
        val col = column()
        col.addView(backTitle("Schedule") { showTab(0) })
        col.addView(schedFilterChips())
        col.addView(hint("Long-press a category to rename, delete, or make it the ★ priority shown first on Home."))
        val now = System.currentTimeMillis()
        val items = scheduleItems()
            .filter { schedFilterCatId == null || it.categoryId == schedFilterCatId }
            .sortedBy { it.at }
        val upcoming = items.filter { it.at > now }
        val past = items.filter { it.at <= now }
        if (items.isEmpty()) col.addView(hint("Nothing scheduled yet. Add your first item below."))
        if (upcoming.isNotEmpty()) col.addView(sectionLabel("Upcoming"))
        for (item in upcoming) col.addView(scheduleCard(item, false))
        if (past.isNotEmpty()) col.addView(sectionLabel("Past"))
        for (item in past) col.addView(scheduleCard(item, true))
        col.addView(cardView("+ Add item", "Title, date and time — stored on this phone") {
            editScheduleItem(null)
        })
        showOverlay(scroll(col)) { showTab(0) }
    }

    private fun schedFilterChips(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("All", schedFilterCatId == null) {
            schedFilterCatId = null; showSchedule()
        })
        val priorityId = prefs.getString("priority_cat", null)
        for (c in schedCategories()) {
            val label = if (c.id == priorityId) "★ ${c.name}" else c.name
            val chipView = chip(label, schedFilterCatId == c.id) {
                schedFilterCatId = c.id; showSchedule()
            }
            chipView.setOnLongClickListener { schedCategoryMenu(c); true }
            row.addView(chipView)
        }
        row.addView(chip("+ Category", false) {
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
        AlertDialog.Builder(this).setTitle(c.name)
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
        val sub = categoryName(item.categoryId) + " · " +
            if (isPast) formatWhen(item.at)
            else "${formatWhen(item.at)}  ·  ${remaining(item.at)}"
        val v = cardView(item.title, sub) { editScheduleItem(item) }
        v.setOnLongClickListener {
            AlertDialog.Builder(this)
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
        return v
    }

    private fun editScheduleItem(existing: ScheduleItem?) {
        val cal = Calendar.getInstance().apply {
            if (existing != null) timeInMillis = existing.at
            else { add(Calendar.DAY_OF_YEAR, 1); set(Calendar.MINUTE, 0) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        val titleInput = EditText(this).apply {
            hint = "Title"
            setText(existing?.title ?: "")
            setTextColor(textMain); setHintTextColor(textDim)
        }
        box.addView(titleInput)
        val whenBtn = TextView(this).apply {
            textSize = 16f; setTextColor(accent)
            setPadding(0, dp(16), 0, dp(8))
        }
        fun refreshWhen() { whenBtn.text = "🗓  " + formatWhen(cal.timeInMillis) }
        refreshWhen()
        whenBtn.setOnClickListener {
            DatePickerDialog(this, { _, y, m, d ->
                cal.set(y, m, d)
                TimePickerDialog(this, { _, h, min ->
                    cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, min)
                    cal.set(Calendar.SECOND, 0)
                    refreshWhen()
                }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), false).show()
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        box.addView(whenBtn)
        var chosenCatId = existing?.categoryId?.ifBlank { null }
            ?: schedFilterCatId
            ?: prefs.getString("priority_cat", null)
            ?: schedCategories().firstOrNull()?.id ?: ""
        val catBtn = TextView(this).apply {
            textSize = 16f; setTextColor(accent)
            setPadding(0, dp(12), 0, dp(8))
        }
        fun refreshCat() { catBtn.text = "🏷  " + categoryName(chosenCatId) }
        refreshCat()
        catBtn.setOnClickListener {
            val cats = schedCategories()
            AlertDialog.Builder(this).setTitle("Category")
                .setItems(cats.map { it.name }.toTypedArray()) { _, i ->
                    chosenCatId = cats[i].id; refreshCat()
                }.show()
        }
        box.addView(catBtn)
        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add item" else "Edit item")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val t = titleInput.text.toString().trim()
                if (t.isEmpty()) { toast("Title is empty"); return@setPositiveButton }
                val list = scheduleItems()
                if (existing == null) {
                    list.add(ScheduleItem(UUID.randomUUID().toString(), t, cal.timeInMillis, chosenCatId))
                } else {
                    list.firstOrNull { it.id == existing.id }?.let {
                        it.title = t; it.at = cal.timeInMillis; it.categoryId = chosenCatId
                    }
                }
                saveSchedule(list); showSchedule()
            }
            .setNegativeButton("Cancel", null)
        if (existing != null) builder.setNeutralButton("Delete") { _, _ ->
            saveSchedule(scheduleItems().filter { it.id != existing.id }); showSchedule()
        }
        builder.show()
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
        col.addView(cardView("Appearance", "Background and accent colors") { showAppearance() })
        col.addView(cardView("Home layout", "Reorder or hide home sections") { showHomeLayout() })
        col.addView(sectionLabel("PDF tools"))
        col.addView(cardView("Open PDF", "View, highlight, add or delete pages") {
            pickPdfs(multiple = false) { uris -> uris.firstOrNull()?.let { openPdf(it) } }
        })
        col.addView(cardView("Images to PDF", "Pick images, get one PDF") {
            pickImages { uris -> if (uris.isNotEmpty()) exportImagesToPdf(uris) }
        })
        col.addView(cardView("Merge PDFs", "Pick PDFs in order, get one PDF") {
            pickPdfs(multiple = true) { uris -> if (uris.isNotEmpty()) exportMergedPdfs(uris) }
        })
        col.addView(sectionLabel("Coming later"))
        for ((name, desc) in TOOLS) {
            col.addView(cardView(name, desc) {
                toast("$name is coming in a later version")
            })
        }
        col.addView(cardView("Check for updates", "Orbit ${BuildConfigVersion.NAME}") {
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
                val c = cardView(name, desc) {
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
            val v = cardView(s.name, "Tap to open its folder · long-press to rename or remove") {
                openSubject(s, DocumentsContract.getTreeDocumentId(Uri.parse(s.treeUri)), s.name)
            }
            v.setOnLongClickListener { subjectMenu(s); true }
            col.addView(v)
        }
        col.addView(cardView("+ Add subject", "Name it, then pick its folder") {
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
        AlertDialog.Builder(this).setTitle(s.name)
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
        col.addView(cardView("↻ Refresh", "Re-read the folder") { openSubject(s, docId, heading) })
        val files = listFolder(treeUri, docId)
        if (files.isEmpty()) col.addView(hint("No supported files here (PDF, Word, PowerPoint, images, video)."))
        for (f in files) {
            val kind = when {
                f.isDir -> "Folder"
                isPdf(f) -> "PDF · opens in Orbit"
                isImage(f) -> "Image · opens in Orbit"
                isVideo(f) -> "Video · plays in Orbit"
                else -> "Opens in your file viewer"
            }
            col.addView(cardView((if (f.isDir) "📁 " else "") + f.name, kind) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, f.docId)
                when {
                    f.isDir -> openSubject(s, f.docId, f.name)
                    isPdf(f) -> openPdf(uri)
                    isImage(f) -> openImage(uri, f.name)
                    isVideo(f) -> openVideo(uri, f.name)
                    else -> openExternal(uri, f.mime)
                }
            })
        }
        showOverlay(scroll(col)) { showTab(2) }
    }

    private fun listFolder(treeUri: Uri, docId: String): List<DocFile> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val out = mutableListOf<DocFile>()
        try {
            contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    val f = DocFile(name, mime, id, isDir)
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
        try { pdfRenderer?.close() } catch (e: Exception) {}
        try { pdfFd?.close() } catch (e: Exception) {}
        pdfRenderer = null; pdfFd = null; pdfUri = null
        pdfBitmap?.recycle(); pdfBitmap = null
        highlightView = null; pdfPageLabel = null
    }

    private fun showPdfViewer() {
        val renderer = pdfRenderer ?: return
        val col = column()
        col.addView(backTitle(pdfTitle) { closePdf(); showTab(currentTab) })

        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        navRow.addView(chip("◀ Prev", false) { gotoPage(pdfPage - 1) })
        pdfPageLabel = TextView(this).apply {
            textSize = 14f; setTextColor(textDim); gravity = Gravity.CENTER
        }
        navRow.addView(pdfPageLabel, LinearLayout.LayoutParams(0, WRAP, 1f))
        navRow.addView(chip("Next ▶", false) { gotoPage(pdfPage + 1) })
        col.addView(navRow)

        val hv = HighlightView(this)
        highlightView = hv
        col.addView(hv, LinearLayout.LayoutParams(MATCH, dp(520)))
        col.addView(hint("Pinch to zoom, drag to pan. Turn on Highlight and draw over the page."))

        val tools1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tools1.addView(chip(if (highlightMode) "Highlight: ON" else "Highlight: off", highlightMode) {
            highlightMode = !highlightMode; showPdfViewer()
        })
        tools1.addView(chip("Undo", false) {
            val strokes = highlights[pdfPage]
            if (!strokes.isNullOrEmpty()) {
                strokes.removeAt(strokes.size - 1)
                saveHighlights(); hv.invalidate()
            }
        })
        tools1.addView(chip("Clear page", false) {
            highlights.remove(pdfPage); saveHighlights(); hv.invalidate()
        })
        col.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(tools1)
        })

        val tools2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tools2.addView(chip("Delete page", false) { deleteCurrentPage() })
        tools2.addView(chip("Add blank page", false) { addBlankPage() })
        tools2.addView(chip("Add image page", false) {
            pickImages { uris -> uris.firstOrNull()?.let { addImagePage(it) } }
        })
        tools2.addView(chip("Save copy", false) { savePdfCopy() })
        col.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(tools2)
        })
        col.addView(hint("Edits are saved as a new PDF you choose — the original is never overwritten. Highlights are kept in Orbit and drawn into saved copies."))

        showOverlay(scroll(col)) { closePdf(); showTab(currentTab) }
        gotoPage(pdfPage)
        val _unused = renderer.pageCount
    }

    private fun gotoPage(index: Int) {
        val renderer = pdfRenderer ?: return
        if (renderer.pageCount == 0) return
        pdfPage = index.coerceIn(0, renderer.pageCount - 1)
        val page = renderer.openPage(pdfPage)
        val scale = 2
        val bmp = Bitmap.createBitmap(page.width * scale, page.height * scale,
            Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        val pw = page.width; val ph = page.height
        page.close()
        pdfBitmap?.recycle()
        pdfBitmap = bmp
        highlightView?.setPage(bmp, pw, ph)
        pdfPageLabel?.text = "Page ${pdfPage + 1} / ${renderer.pageCount}"
    }

    /** One output page: size in points plus how to draw it. */
    private class PageSpec(val w: Int, val h: Int, val draw: (Canvas) -> Unit)

    private fun rendererPageSpec(renderer: PdfRenderer, index: Int,
                                 strokes: List<List<Float>>?): PageSpec {
        val page = renderer.openPage(index)
        val w = page.width; val h = page.height
        page.close()
        return PageSpec(w, h) { canvas ->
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
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_IMAGES)
    }

    private fun pickPdfs(multiple: Boolean, onPick: (List<Uri>) -> Unit) {
        pendingPdfPick = onPick
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
    private fun highlightKey(uri: Uri) = "hl_" + uri.toString().hashCode()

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

    /** Page view with pinch zoom, pan, and highlight drawing. */
    private inner class HighlightView(context: android.content.Context) : View(context) {
        private var bitmap: Bitmap? = null
        private var pageW = 1f
        private var pageH = 1f
        private var zoom = 1f
        private var panX = 0f
        private var panY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var currentStroke: MutableList<Float>? = null
        private val scaler = ScaleGestureDetector(context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    zoom = (zoom * d.scaleFactor).coerceIn(1f, 5f)
                    if (zoom == 1f) { panX = 0f; panY = 0f }
                    invalidate(); return true
                }
            })

        init { setBackgroundColor(card) }

        fun setPage(bmp: Bitmap, w: Int, h: Int) {
            bitmap = bmp; pageW = w.toFloat(); pageH = h.toFloat()
            zoom = 1f; panX = 0f; panY = 0f
            invalidate()
        }

        private fun baseW(): Float {
            val byWidth = width.toFloat()
            val byHeight = height.toFloat() * pageW / pageH
            return min(byWidth, byHeight)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = bitmap ?: return
            val bw = baseW(); val bh = bw * pageH / pageW
            val ox = (width - bw) / 2 + panX
            val oy = (height - bh) / 2 + panY
            canvas.save()
            canvas.translate(ox, oy)
            canvas.scale(zoom, zoom)
            canvas.drawBitmap(bmp, null, RectF(0f, 0f, bw, bh), null)
            val strokes = highlights[pdfPage]?.toMutableList() ?: mutableListOf()
            currentStroke?.let { strokes.add(it) }
            drawStrokes(canvas, strokes, bw, bh)
            canvas.restore()
        }

        private fun toNormalized(x: Float, y: Float): Pair<Float, Float> {
            val bw = baseW(); val bh = bw * pageH / pageW
            val ox = (width - bw) / 2 + panX
            val oy = (height - bh) / 2 + panY
            return ((x - ox) / zoom / bw) to ((y - oy) / zoom / bh)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            if (!highlightMode) scaler.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.x; lastY = event.y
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
                    } else if (event.pointerCount == 1) {
                        panX += event.x - lastX; panY += event.y - lastY
                        lastX = event.x; lastY = event.y
                        invalidate()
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
                    }
                }
            }
            return true
        }
    }

    // ---------- All apps ----------

    private fun allScreen(initialQuery: String): View {
        val col = column()
        col.addView(title("All apps"))
        var shown = apps
        val listView = ListView(this).apply { divider = null; setBackgroundColor(bg) }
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
        val search = searchBox("Search ${apps.size} apps") { filter(it) }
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
        AlertDialog.Builder(this).setTitle(entry.label)
            .setItems(arrayOf(pinLabel, "Add to group…")) { _, which ->
                if (which == 0) {
                    val list = pinnedPkgs()
                    if (entry.pkg in list) list.remove(entry.pkg) else list.add(entry.pkg)
                    savePinned(list)
                    toast(if (entry.pkg in list) "Pinned to Home" else "Removed from Home")
                } else {
                    val gs = groups()
                    val names = gs.map { it.name } + "+ New group"
                    AlertDialog.Builder(this).setTitle("Add to group")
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
                val cb = pendingImagePick; pendingImagePick = null
                cb?.invoke(uris)
            }
            REQ_PDFS -> {
                val uris = pickedUris(data)
                val cb = pendingPdfPick; pendingPdfPick = null
                cb?.invoke(uris)
            }
        }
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
        setPadding(dp(20), dp(24), dp(20), dp(24))
    }

    private fun scroll(child: View) = ScrollView(this).apply {
        setBackgroundColor(bg)
        addView(child)
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 28f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        setPadding(0, 0, 0, dp(16))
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

    private fun sectionLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(accent)
        setPadding(0, dp(22), 0, dp(10))
    }

    private fun hint(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(textDim)
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun chip(text: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(if (selected) Color.BLACK else textMain)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        background = rounded(if (selected) accent else card, dp(20))
        setPadding(dp(16), dp(9), dp(16), dp(9))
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

    private fun cardView(title: String, subtitle: String, onClick: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(this@MainActivity.card, dp(18))
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }
            setOnClickListener { onClick() }
        }
        card.addView(TextView(this).apply {
            text = title; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        card.addView(TextView(this).apply {
            text = subtitle; textSize = 13f; setTextColor(textDim); setPadding(0, dp(4), 0, 0)
        })
        return card
    }

    private fun textDialog(title: String, hintText: String, initial: String,
                           onDone: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = hintText
            setText(initial)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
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
