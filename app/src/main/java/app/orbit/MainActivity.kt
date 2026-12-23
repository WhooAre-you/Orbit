package app.orbit

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar

/**
 * Orbit shell v0.1: four screens (Home, Tools, Study, All) with a bottom
 * nav, built with plain Android Views and no extra dependencies so the
 * APK stays tiny. No background work, no permissions.
 */
class MainActivity : Activity() {

    private data class AppEntry(val label: String, val pkg: String)

    private val bg = Color.BLACK
    private val card = Color.parseColor("#111111")
    private val cardStroke = Color.parseColor("#333333")
    private val accent: Int get() = getColor(R.color.accent) // one place: res/values/colors.xml
    private val textMain = Color.parseColor("#FFFFFF")
    private val textDim = Color.parseColor("#9CA3AF")

    private lateinit var prefs: SharedPreferences
    private lateinit var content: FrameLayout
    private lateinit var navButtons: List<TextView>
    private var apps: List<AppEntry> = emptyList()
    private val iconCache = HashMap<String, android.graphics.drawable.Drawable?>()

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

    // ---------- data ----------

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
        if (intent == null) {
            Toast.makeText(this, "App not found", Toast.LENGTH_SHORT).show()
        } else {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun pinnedApps(): List<AppEntry> {
        val pinned = prefs.getStringSet("pinned", emptySet()) ?: emptySet()
        val chosen = apps.filter { it.pkg in pinned }
        // First run: derive defaults from installed apps, nothing hardcoded.
        return if (chosen.isNotEmpty()) chosen else apps.take(8)
    }

    private fun togglePin(pkg: String) {
        val pinned = (prefs.getStringSet("pinned", emptySet()) ?: emptySet()).toMutableSet()
        if (pinned.isEmpty()) pinned.addAll(apps.take(8).map { it.pkg })
        val added = if (pkg in pinned) { pinned.remove(pkg); false } else { pinned.add(pkg); true }
        prefs.edit().putStringSet("pinned", pinned).apply()
        Toast.makeText(this, if (added) "Pinned to Home" else "Removed from Home", Toast.LENGTH_SHORT).show()
    }

    // ---------- chrome ----------

    private fun buildNav(): View {
        val labels = listOf("Home", "Tools", "Study", "All")
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0A0A0A"))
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
        navButtons.forEachIndexed { i, btn ->
            btn.setTextColor(if (i == index) accent else textDim)
            btn.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            btn.background = if (i == index) rounded(card, dp(14)) else null
        }
        content.removeAllViews()
        content.addView(
            when (index) {
                0 -> homeScreen()
                1 -> toolsScreen()
                2 -> studyScreen()
                else -> allScreen("")
            }
        )
    }

    // ---------- screens ----------

    private fun homeScreen(): View {
        val col = column()
        col.addView(title(greeting()))
        val search = searchBox("Search apps and tools") { q ->
            if (q.isNotBlank()) {
                content.removeAllViews(); content.addView(allScreen(q))
                navButtons.forEachIndexed { i, b -> b.setTextColor(if (i == 3) accent else textDim) }
            }
        }
        col.addView(search)

        // Nearest-thing card: first study item, or a quiet placeholder.
        val items = studyItems()
        col.addView(sectionLabel("Nearest thing"))
        col.addView(cardView(
            if (items.isEmpty()) "Nothing scheduled" else items.first(),
            if (items.isEmpty()) "Add a study item and it will show up here." else "From your study list"
        ) { showTab(2) })

        col.addView(sectionLabel("Daily apps"))
        col.addView(appGrid(pinnedApps()))
        col.addView(hint("Long-press an app in All to pin or unpin it here."))

        col.addView(sectionLabel("My tools"))
        col.addView(toolGrid())
        return scroll(col)
    }

    private fun toolsScreen(): View {
        val col = column()
        col.addView(title("Tools"))
        col.addView(hint("Built-in tools land here one by one. Placeholders for now."))
        col.addView(cardView("Check for updates", "Orbit ${BuildConfigVersion.NAME}") {
            UpdateChecker.checkNow(this)
        })
        for ((name, desc) in TOOLS) {
            col.addView(cardView(name, desc) {
                Toast.makeText(this, "$name is coming in a later version", Toast.LENGTH_SHORT).show()
            })
        }
        return scroll(col)
    }

    private fun studyScreen(): View {
        val col = column()
        col.addView(title("Study"))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun render() {
            list.removeAllViews()
            val items = studyItems()
            if (items.isEmpty()) list.addView(hint("No study items yet."))
            items.forEachIndexed { i, item ->
                list.addView(cardView(item, "Long-press to remove") {})
                list.getChildAt(list.childCount - 1).setOnLongClickListener {
                    val rest = studyItems().toMutableList().also { it.removeAt(i) }
                    prefs.edit().putString("study", rest.joinToString("\n")).apply()
                    render(); true
                }
            }
        }
        render()
        col.addView(list)
        col.addView(cardView("+ Add study item", "Stored only on this phone") {
            val input = EditText(this).apply { hint = "Title" }
            AlertDialog.Builder(this)
                .setTitle("Add study item")
                .setView(input)
                .setPositiveButton("Add") { _, _ ->
                    val t = input.text.toString().trim()
                    if (t.isNotEmpty()) {
                        prefs.edit().putString("study", (studyItems() + t).joinToString("\n")).apply()
                        render()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        })
        return scroll(col)
    }

    private fun allScreen(initialQuery: String): View {
        val col = column()
        col.addView(title("All apps"))
        val listView = ListView(this).apply { divider = null; setBackgroundColor(bg) }
        var shown = apps
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(p: Int) = shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                val row = (convert as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(40), dp(40)))
                    addView(TextView(this@MainActivity).apply {
                        textSize = 16f; setTextColor(textMain); setPadding(dp(14), 0, 0, 0)
                    })
                }
                val entry = shown[p]
                (row.getChildAt(0) as ImageView).setImageDrawable(iconFor(entry.pkg))
                (row.getChildAt(1) as TextView).text = entry.label
                return row
            }
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, p, _ -> launchApp(shown[p].pkg) }
        listView.setOnItemLongClickListener { _, _, p, _ -> togglePin(shown[p].pkg); true }
        fun filter(q: String) {
            shown = if (q.isBlank()) apps
                else apps.filter { it.label.contains(q, ignoreCase = true) }
            adapter.notifyDataSetChanged()
        }
        val search = searchBox("Search ${apps.size} apps") { filter(it) }
        if (initialQuery.isNotBlank()) search.setText(initialQuery)
        filter(initialQuery)
        col.addView(search)
        col.addView(hint("Tap to open. Long-press to pin to Home."))
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(col)
        wrap.addView(listView, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return wrap
    }

    // ---------- pieces ----------

    private fun appGrid(entries: List<AppEntry>): View {
        val grid = GridView(this).apply {
            numColumns = 4
            verticalSpacing = dp(14)
            horizontalSpacing = dp(8)
            isScrollContainer = false
        }
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = entries.size
            override fun getItem(p: Int) = entries[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                val cell = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                cell.addView(ImageView(this@MainActivity).apply {
                    setImageDrawable(iconFor(entries[p].pkg))
                }, LinearLayout.LayoutParams(dp(52), dp(52)))
                cell.addView(TextView(this@MainActivity).apply {
                    text = entries[p].label
                    textSize = 12f
                    setTextColor(textMain)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(6), 0, 0)
                })
                cell.setOnClickListener { launchApp(entries[p].pkg) }
                return cell
            }
        }
        // GridView inside ScrollView: size it to its rows.
        val rows = (entries.size + 3) / 4
        grid.layoutParams = LinearLayout.LayoutParams(MATCH, rows * dp(92))
        return grid
    }

    private fun toolGrid(): View {
        val grid = GridView(this).apply {
            numColumns = 2
            verticalSpacing = dp(12)
            horizontalSpacing = dp(12)
        }
        val shown = TOOLS.take(4)
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(p: Int) = shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View =
                cardView(shown[p].first, "Coming soon") { showTab(1) }
        }
        grid.layoutParams = LinearLayout.LayoutParams(MATCH, 2 * dp(86))
        return grid
    }

    private fun iconFor(pkg: String): android.graphics.drawable.Drawable? {
        if (!iconCache.containsKey(pkg)) {
            iconCache[pkg] = try { packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }
        }
        return iconCache[pkg]
    }

    private fun studyItems(): List<String> =
        (prefs.getString("study", "") ?: "").split("\n").filter { it.isNotBlank() }

    private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }

    // ---------- view helpers ----------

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
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(12)
            }
            setOnClickListener { onClick() }
        }
        card.addView(TextView(this).apply {
            text = title; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(textMain)
        })
        card.addView(TextView(this).apply {
            text = subtitle; textSize = 13f; setTextColor(textDim); setPadding(0, dp(4), 0, 0)
        })
        return card
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), cardStroke)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val TOOLS = listOf(
            "Scheduled tool" to "Runs once a day on its own",
            "Expenses" to "Light money and expense tracking",
            "PDF tools" to "Merge, split, compress, convert",
            "Trim & compress" to "Video and audio, to save space",
            "My files" to "Cloud drive and course materials",
            "Screen recording" to "Later phase"
        )
    }
}
