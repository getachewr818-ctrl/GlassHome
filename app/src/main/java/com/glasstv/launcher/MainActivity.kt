package com.glasstv.launcher

import android.app.Activity
import android.app.AlertDialog
import android.app.SearchManager
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.animation.DecelerateInterpolator
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import kotlin.concurrent.thread

data class AppEntry(val pkg: String, val label: String, val icon: Drawable, val intent: Intent)

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private val ui = Handler(Looper.getMainLooper())
    private var apps = listOf<AppEntry>()
    private var featuredApp: AppEntry? = null

    private lateinit var scroll: ScrollView
    private lateinit var bg: ImageView
    private lateinit var content: LinearLayout
    private lateinit var clock: TextClock
    private lateinit var weather: TextView
    private lateinit var featured: LinearLayout
    private lateinit var favRow: LinearLayout
    private lateinit var recentRow: LinearLayout
    private lateinit var allRow: LinearLayout

    private val presets = listOf(
        "Redeit Sunset" to listOf("#08070D", "#35102F", "#8E174C", "#C51B48"),
        "Midnight Aurora" to listOf("#070B1E", "#2A1B5E", "#0B5D70"),
        "Deep Ocean" to listOf("#02070F", "#0A2A4A", "#136F8F"),
        "Crimson Dusk" to listOf("#0E0509", "#4A1230", "#A33A3A"),
        "Emerald Night" to listOf("#030B0A", "#0C3B32", "#1F7A5C"),
        "Carbon" to listOf("#050505", "#1A1A22", "#34343F")
    )
    private val cities = listOf(
        Triple("Addis Ababa", 9.03, 38.74),
        Triple("Nairobi", -1.29, 36.82),
        Triple("Dubai", 25.20, 55.27),
        Triple("London", 51.51, -0.13),
        Triple("New York", 40.71, -74.01),
        Triple("Mumbai", 19.08, 72.88)
    )

    private val weatherTask = object : Runnable {
        override fun run() { fetchWeather(); ui.postDelayed(this, 30 * 60 * 1000L) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("glass", MODE_PRIVATE)
        buildUi()
        applyWallpaper()
        showRedeitStartup()
    }

    private fun showRedeitStartup() {
        val host = findViewById<FrameLayout>(android.R.id.content)
        val splash = RedeitStartupView(this).apply {
            alpha = 0f
            isClickable = true
        }
        host.addView(splash, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        splash.bringToFront()
        splash.animate().alpha(1f).setDuration(350L).start()
        host.invalidate()

        ui.postDelayed({
            splash.animate().alpha(0f).setDuration(450L).withEndAction {
                host.removeView(splash)
                requestDefaultHomeIfNeeded()
            }.start()
        }, 3600L)
    }

    private fun requestDefaultHomeIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (roleManager.isRoleHeld(RoleManager.ROLE_HOME)) return
                try {
                    startActivityForResult(roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME), 77)
                    return
                } catch (_: Exception) {
                    // Some Android TV builds expose the role but do not implement its request UI.
                }
            }
        }
        openHomeSelection()
    }

    private fun openHomeSelection() {
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) {
            try {
                val chooseHome = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                startActivity(chooseHome)
            } catch (_: Exception) {
                Toast.makeText(this, "This TV does not expose a Home-app chooser. Open Android Settings and look for Home app / Launcher.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openRedeitHomeNow() {
        try {
            val homeIntent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(homeIntent)
        } catch (_: Exception) {
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        ui.removeCallbacks(weatherTask); ui.post(weatherTask)
    }

    override fun onPause() { super.onPause(); ui.removeCallbacks(weatherTask) }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        scroll.smoothScrollTo(0, 0); featured.requestFocus()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() { /* a launcher never exits */ }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) { openSettings(); return true }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 77) {
            val roleManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) getSystemService(RoleManager::class.java) else null
            if (resultCode == RESULT_OK && roleManager?.isRoleHeld(RoleManager.ROLE_HOME) == true) {
                ui.postDelayed({ openRedeitHomeNow() }, 180L)
            } else {
                Toast.makeText(this, "Home selection was not saved. Choose Redeit OS and select Always if your TV offers that option.", Toast.LENGTH_LONG).show()
                ui.postDelayed({ openHomeSelection() }, 350L)
            }
            return
        }
        val uri = data?.data
        if (requestCode == 42 && resultCode == RESULT_OK && uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            prefs.edit().putString("wp", "uri:$uri").apply()
            applyWallpaper()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun lp(w: Int, h: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    private fun tv(t: String, sp: Float, alpha: Int, bold: Boolean) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(Color.argb(alpha, 255, 255, 255))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun glass(radiusDp: Int, focused: Boolean) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        if (focused) intArrayOf(Color.argb(120, 255, 255, 255), Color.argb(50, 255, 255, 255))
        else intArrayOf(Color.argb(48, 255, 255, 255), Color.argb(18, 255, 255, 255))
    ).apply {
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(if (focused) 3 else 1), if (focused) Color.argb(235, 255, 255, 255) else Color.argb(64, 255, 255, 255))
    }

    private fun glassify(v: View, radius: Int, onClick: () -> Unit, onLong: (() -> Unit)? = null, scale: Float = 1.08f) {
        v.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), glass(radius, true))
            addState(intArrayOf(), glass(radius, false))
        }
        v.isFocusable = true
        v.isClickable = true
        v.setOnClickListener { onClick() }
        if (onLong != null) v.setOnLongClickListener { onLong(); true }
        v.setOnFocusChangeListener { view, has ->
            val s = if (has) scale else 1f
            view.animate().scaleX(s).scaleY(s).setDuration(160).start()
        }
    }

    private fun addRow(): LinearLayout {
        val h = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false
            setPadding(0, dp(14), 0, dp(14))
        }
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        h.addView(r)
        content.addView(h, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return r
    }

    private fun title(t: String) = content.addView(tv(t, 20f, 210, true).apply { setPadding(dp(8), dp(24), 0, 0) })

    private fun navItem(label: String, selected: Boolean = false, action: () -> Unit = {}): TextView =
        tv((if (selected) "⌂  " else "   ") + label, 14f, if (selected) 255 else 185, selected).apply {
            setPadding(dp(14), dp(12), dp(10), dp(12))
            background = if (selected) GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.rgb(66, 53, 112))
            } else null
            isFocusable = true
            isClickable = true
            setOnClickListener { action() }
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            setPadding(dp(34), dp(16), dp(34), dp(14))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            setPadding(0, 0, 0, dp(12))
        }
        val clockBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        clock = TextClock(this).apply {
            textSize = 38f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        applyClock()
        clockBlock.addView(clock)
        clockBlock.addView(TextClock(this).apply {
            format12Hour = "EEEE, d MMMM"
            format24Hour = "EEEE, d MMMM"
            textSize = 13f
            setTextColor(Color.argb(225, 255, 255, 255))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(2), dp(1), 0, 0)
        })
        header.addView(clockBlock, LinearLayout.LayoutParams(dp(205), WRAP_CONTENT))
        weather = tv("22°C Clear · Addis Ababa", 13f, 255, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(100, 150, 125, 210), Color.argb(65, 180, 70, 145))).apply {
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.argb(150, 225, 205, 255))
            }
        }
        header.addView(weather, lp(WRAP_CONTENT, WRAP_CONTENT, l = 8, r = 18))
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val searchBar = tv("⌕  Search apps or the web", 14f, 255, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(75, 135, 65, 150), Color.argb(90, 190, 35, 115))).apply {
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.argb(175, 240, 210, 255))
            }
        }
        glassify(searchBar, 28, { openSearch() }, scale = 1.025f)
        header.addView(searchBar, lp(dp(300), WRAP_CONTENT, r = 12))
        val settingsBtn = tv("Settings", 14f, 255, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(22), dp(12), dp(22), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.argb(185, 220, 205, 245))
                setStroke(dp(1), Color.WHITE)
            }
            setTextColor(Color.rgb(36, 23, 53))
        }
        glassify(settingsBtn, 28, { openSettings() }, scale = 1.035f)
        header.addView(settingsBtn, lp(WRAP_CONTENT, WRAP_CONTENT, r = 2))
        root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(8), 0, dp(24))
        }
        scroll.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val screen = FrameLayout(this)
        bg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        screen.addView(bg, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        screen.addView(root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(screen)
        featured = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(30), dp(22), dp(30), dp(22))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(170, 80, 70, 145), Color.argb(155, 145, 55, 145), Color.argb(170, 190, 30, 100))).apply {
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.argb(190, 225, 205, 255))
            }
        }
        glassify(featured, 28, { featuredApp?.let { launch(it) } }, null, 1.012f)
        content.addView(featured, lp(MATCH_PARENT, dp(188), t = 6))
        title("All Apps")
        allRow = addRow()
        title("Favorites")
        favRow = addRow()
        title("Recently used")
        recentRow = addRow()
    }

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when { h < 12 -> "Good morning"; h < 18 -> "Good afternoon"; else -> "Good evening" }
    }

    private fun fillFeatured() {
        featured.removeAllViews()
        val app = featuredApp
        if (app != null) {
            featured.addView(ImageView(this).apply {
                setImageDrawable(app.icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(92), dp(92)).apply { rightMargin = dp(26) })
        } else {
            featured.addView(tv("◈", 48f, 255, true).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(120, 220, 240))
            }, LinearLayout.LayoutParams(dp(92), dp(92)).apply { rightMargin = dp(26) })
        }
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        details.addView(tv("${greeting().uppercase()}  ·  CONTINUE", 11f, 245, true).apply { letterSpacing = 0.12f })
        details.addView(tv(app?.label ?: "Welcome to Redeit OS", 27f, 255, true).apply { setPadding(0, dp(5), 0, dp(4)) })
        details.addView(tv(
            if (app != null) "Press OK to open  ·  Menu button for settings"
            else "Open an app to see it here  ·  Hold OK to pin favorites",
            13f, 235, true
        ))
        featured.addView(details, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    }

    private fun appAccent(a: AppEntry): Int {
        val id = (a.pkg + " " + a.label).lowercase()
        return when {
            "youtube" in id -> Color.rgb(255, 48, 48)
            "spotify" in id -> Color.rgb(29, 185, 84)
            "netflix" in id -> Color.rgb(229, 9, 20)
            "prime video" in id || "amazon" in id -> Color.rgb(0, 168, 225)
            "disney" in id -> Color.rgb(35, 120, 255)
            "twitch" in id -> Color.rgb(145, 70, 255)
            "plex" in id -> Color.rgb(229, 160, 13)
            else -> Color.rgb(169, 139, 255)
        }
    }

    private fun appCard(a: AppEntry): View {
        val accent = appAccent(a)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(8))
            layoutParams = lp(dp(112), dp(82), 5, 3, 5, 3)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        Color.argb(105, Color.red(accent), Color.green(accent), Color.blue(accent)),
                        Color.rgb(35, 33, 55)
                    )
                ).apply {
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(2), Color.argb(235, Color.red(accent), Color.green(accent), Color.blue(accent)))
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.rgb(35, 33, 55))
                    setStroke(dp(1), Color.argb(45, 255, 255, 255))
                })
            }
            isFocusable = true
            isClickable = true
            foreground = RippleDrawable(
                ColorStateList.valueOf(Color.argb(115, Color.red(accent), Color.green(accent), Color.blue(accent))),
                null,
                GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.WHITE)
                }
            )
            setOnClickListener { launch(a) }
            setOnLongClickListener { appMenu(a); true }
            setOnFocusChangeListener { view, focused ->
                view.animate()
                    .scaleX(if (focused) 1.07f else 1f)
                    .scaleY(if (focused) 1.07f else 1f)
                    .translationZ(if (focused) dp(8).toFloat() else 0f)
                    .setDuration(220)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
        card.addView(ImageView(this).apply {
            setImageDrawable(a.icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        })
        card.addView(tv(a.label, 11f, 235, false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        })
        return card
    }

    private fun fill(row: LinearLayout, list: List<AppEntry>, empty: String) {
        row.removeAllViews()
        if (list.isEmpty()) row.addView(tv(empty, 16f, 140, false).apply { setPadding(dp(8), dp(40), 0, dp(40)) })
        else list.forEach { row.addView(appCard(it)) }
    }

    private fun getList(key: String) = (prefs.getString(key, "") ?: "").split(",").filter { it.isNotEmpty() }
    private fun putList(key: String, l: List<String>) = prefs.edit().putString(key, l.joinToString(",")).apply()

    @Suppress("DEPRECATION")
    private fun loadApps() {
        val pm = packageManager
        val map = LinkedHashMap<String, AppEntry>()
        val categories = listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
        for (cat in categories) {
            val query = Intent(Intent.ACTION_MAIN).addCategory(cat)
            val matches = try {
                pm.queryIntentActivities(query, PackageManager.MATCH_ALL)
            } catch (_: Exception) {
                pm.queryIntentActivities(query, 0)
            }
            for (ri in matches) {
                val info = ri.activityInfo ?: continue
                val pkg = info.packageName
                val activityName = info.name ?: continue
                val key = "$pkg/$activityName"
                if (pkg == packageName || map.containsKey(pkg) || !info.exported) continue
                val launchIntent = Intent(Intent.ACTION_MAIN)
                    .addCategory(cat)
                    .setClassName(pkg, activityName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    map[pkg] = AppEntry(pkg, ri.loadLabel(pm).toString(), ri.loadIcon(pm), launchIntent)
                } catch (_: Exception) {
                    // Ignore stale or non-launchable package entries.
                }
            }
        }
        apps = map.values.sortedBy { it.label.lowercase() }
    }

    private fun refresh() {
        loadApps()
        val byPkg = apps.associateBy { it.pkg }
        val recents = getList("recent").mapNotNull { byPkg[it] }
        val favs = getList("fav").mapNotNull { byPkg[it] }
        featuredApp = recents.firstOrNull() ?: apps.firstOrNull()
        fillFeatured()
        fill(allRow, apps, "No launchable apps found on this TV")
        fill(favRow, favs, "Hold OK on any app to pin it here")
        fill(recentRow, recents.take(10), "Apps you open will appear here")
        if (currentFocus == null) featured.requestFocus()
    }

    private fun launch(a: AppEntry) {
        val r = getList("recent").toMutableList()
        r.remove(a.pkg); r.add(0, a.pkg)
        putList("recent", r.take(12))
        safeStart(Intent(a.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun safeStart(i: Intent) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { Toast.makeText(this, "Can't open that on this device", Toast.LENGTH_SHORT).show() }
    }

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun appMenu(a: AppEntry) {
        val fav = getList("fav").contains(a.pkg)
        dialog().setTitle(a.label)
            .setItems(arrayOf(if (fav) "Remove from favorites" else "Add to favorites", "App info / uninstall")) { _, i ->
                if (i == 0) {
                    val f = getList("fav").toMutableList()
                    if (!f.remove(a.pkg)) f.add(a.pkg)
                    putList("fav", f); refresh()
                } else safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}")))
            }.show()
    }

    private fun openSearch() {
        val et = EditText(this).apply {
            hint = "App name or web search"; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        dialog().setTitle("Search").setView(et)
            .setPositiveButton("Go") { _, _ -> runSearch(et.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runSearch(q: String) {
        if (q.isBlank()) return
        val m = apps.firstOrNull { it.label.contains(q.trim(), true) }
        if (m != null) launch(m)
        else safeStart(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q))
    }

    private fun openSettings() {
        val city = prefs.getInt("city", 0).coerceIn(cities.indices)
        val h24 = prefs.getBoolean("h24", true)
        val items = arrayOf(
            "Wallpaper…", "Weather location: ${cities[city].first}",
            "Clock format: ${if (h24) "24-hour" else "12-hour"}",
            "Android system settings", "Wi-Fi / network settings"
        )
        dialog().setTitle("Glass Home settings").setItems(items) { _, i ->
            when (i) {
                0 -> wallpaperMenu()
                1 -> dialog().setTitle("Weather location")
                    .setItems(cities.map { it.first }.toTypedArray()) { _, c ->
                        prefs.edit().putInt("city", c).apply(); fetchWeather()
                    }.show()
                2 -> { prefs.edit().putBoolean("h24", !h24).apply(); applyClock() }
                3 -> safeStart(Intent(Settings.ACTION_SETTINGS))
                4 -> safeStart(Intent(Settings.ACTION_WIFI_SETTINGS))
            }
        }.show()
    }

    private fun wallpaperMenu() {
        val items = (presets.map { it.first } + "Choose an image from storage…").toTypedArray()
        dialog().setTitle("Wallpaper").setItems(items) { _, i ->
            if (i < presets.size) { prefs.edit().putString("wp", "preset:$i").apply(); applyWallpaper() }
            else try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 42)
            } catch (e: Exception) {
                Toast.makeText(this, "No file manager installed on this box", Toast.LENGTH_LONG).show()
            }
        }.show()
    }

    private fun applyClock() {
        val f = if (prefs.getBoolean("h24", true)) "HH:mm" else "h:mm a"
        clock.format12Hour = f; clock.format24Hour = f
    }

    private fun applyWallpaper() {
        val mode = prefs.getString("wp", "preset:0") ?: "preset:0"
        if (mode.startsWith("uri:")) {
            thread {
                try {
                    val uri = Uri.parse(mode.removePrefix("uri:"))
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
                    var s = 1
                    while (o.outWidth / (s * 2) >= 1920) s *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = s }
                    val bmp = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opts) }
                    ui.post { bg.setImageBitmap(bmp) }
                } catch (e: Exception) {
                    ui.post { prefs.edit().putString("wp", "preset:0").apply(); applyWallpaper() }
                }
            }
        } else {
            val i = (mode.removePrefix("preset:").toIntOrNull() ?: 0).coerceIn(presets.indices)
            val cols = presets[i].second.map { Color.parseColor(it) }.toIntArray()
            bg.setImageDrawable(GradientDrawable(GradientDrawable.Orientation.TL_BR, cols))
        }
    }

    private fun weatherText(c: Int) = when (c) {
        0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Overcast"; 45, 48 -> "Fog"
        in 51..57 -> "Drizzle"; in 61..67 -> "Rain"; in 71..77 -> "Snow"
        in 80..82 -> "Showers"; in 95..99 -> "Thunderstorm"; else -> "—"
    }

    private fun fetchWeather() {
        val c = cities[prefs.getInt("city", 0).coerceIn(cities.indices)]
        thread {
            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=${c.second}&longitude=${c.third}&current=temperature_2m,weather_code")
                val con = url.openConnection() as HttpURLConnection
                con.connectTimeout = 8000; con.readTimeout = 8000
                val cur = JSONObject(con.inputStream.bufferedReader().readText()).getJSONObject("current")
                val t = Math.round(cur.getDouble("temperature_2m"))
                val txt = "${t}°C  ${weatherText(cur.getInt("weather_code"))}  ·  ${c.first}"
                ui.post { weather.text = txt }
            } catch (e: Exception) {
                ui.post { weather.text = "Weather unavailable" }
            }
        }
    }
}

/**
 * Lightweight, canvas-rendered Redeit OS startup animation.
 * It is shown by the launcher after Android has completed its own boot.
 */
private class RedeitStartupView(context: android.content.Context) : View(context) {
    private val startedAt = SystemClock.uptimeMillis()
    private val density = resources.displayMetrics.density
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        textSize = 46f * density
        setShadowLayer(18f * density, 0f, 0f, Color.rgb(30, 135, 255))
    }
    private val extrusionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        textSize = 46f * density
        color = Color.rgb(12, 48, 93)
    }
    private val versionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 14f * density
        color = Color.rgb(190, 216, 245)
    }
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = 10f * density
        color = Color.argb(150, 190, 211, 239)
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(118, 194, 255)
        setShadowLayer(7f * density, 0f, 0f, Color.rgb(40, 135, 255))
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val elapsed = (SystemClock.uptimeMillis() - startedAt).coerceAtLeast(0L)
        val t = (elapsed / 3500f).coerceIn(0f, 1f)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f

        canvas.drawColor(Color.rgb(3, 7, 18))
        glowPaint.shader = RadialGradient(
            cx, cy, w * 0.62f,
            intArrayOf(Color.rgb(13, 54, 105), Color.rgb(7, 21, 46), Color.rgb(3, 7, 18)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, glowPaint)
        glowPaint.shader = null

        // A slow camera push gives the logo a cinematic reveal.
        val cameraScale = 0.94f + 0.06f * (1f - Math.pow((1f - t).toDouble(), 2.0).toFloat())
        canvas.save()
        canvas.scale(cameraScale, cameraScale, cx, cy)

        // Soft orbiting particles.
        for (i in 0 until 34) {
            val phase = i * 0.73f
            val px = cx + (Math.sin((elapsed * 0.00042 + phase).toDouble()).toFloat() * w * (0.18f + (i % 5) * 0.035f))
            val py = cy + (Math.cos((elapsed * 0.00031 + phase * 1.7).toDouble()).toFloat() * h * (0.12f + (i % 4) * 0.035f))
            particlePaint.alpha = 65 + ((i * 17 + elapsed / 13).toInt() % 150)
            val radius = (1.0f + (i % 3) * 0.55f) * density
            canvas.drawCircle(px, py, radius, particlePaint)
        }

        // Expanding water-like rings behind the wordmark.
        for (i in 0 until 3) {
            val phase = ((elapsed / 1050f + i / 3f) % 1f)
            val radius = (34f + phase * 145f) * density
            ringPaint.alpha = (95f * (1f - phase)).toInt()
            ringPaint.color = Color.rgb(76, 169, 255)
            canvas.drawCircle(cx, cy - 5f * density, radius, ringPaint)
        }

        val baseline = cy + 9f * density
        val word = "Redeit OS"

        // Extruded layers create a compact 3D depth effect.
        for (layer in 9 downTo 1) {
            extrusionPaint.alpha = 230 - layer * 10
            canvas.drawText(word, cx + layer * 0.72f * density, baseline + layer * 0.9f * density, extrusionPaint)
        }

        val sweep = -w * 0.35f + (w * 1.7f * (elapsed / 2850f).coerceIn(0f, 1f))
        titlePaint.shader = LinearGradient(
            sweep - 115f * density, 0f, sweep + 115f * density, 0f,
            intArrayOf(Color.rgb(115, 190, 255), Color.WHITE, Color.rgb(92, 166, 255)),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawText(word, cx, baseline, titlePaint)
        titlePaint.shader = null

        versionPaint.alpha = (255f * (t.coerceAtMost(1f))).toInt()
        canvas.drawText("VERSION 1.1", cx, baseline + 39f * density, versionPaint)
        smallPaint.alpha = (150f * (t.coerceAtMost(1f))).toInt()
        canvas.drawText("STARTING YOUR EXPERIENCE", cx, baseline + 68f * density, smallPaint)

        canvas.restore()
        if (elapsed < 3500L) postInvalidateDelayed(16L)
    }
}
