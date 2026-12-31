package com.example.litelauncher

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class AppEntry(
    val label: String,
    val packageName: String,
    val activityName: String
)

class MainActivity : AppCompatActivity() {

    private lateinit var homeContainer: View
    private lateinit var drawerContainer: View
    private lateinit var dockContainer: LinearLayout
    private lateinit var batteryText: TextView
    private lateinit var searchBar: EditText
    private lateinit var appGrid: RecyclerView
    private lateinit var adapter: AppAdapter
    private lateinit var gestureDetector: GestureDetector
    private lateinit var prefs: SharedPreferences

    private var allApps: List<AppEntry> = emptyList()
    private var hiddenPackages: MutableSet<String> = mutableSetOf()
    private var showLabels = true
    private var gridColumns = 4

    private val iconCache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int = bitmap.byteCount
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
            if (level >= 0 && scale > 0) {
                val pct = (level * 100) / scale
                batteryText.text = if (charging) "⚡ $pct%" else "$pct%"
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("lite_launcher_prefs", MODE_PRIVATE)
        showLabels = prefs.getBoolean("show_labels", true)
        gridColumns = prefs.getInt("grid_columns", 4)
        hiddenPackages = prefs.getStringSet("hidden_apps", emptySet())?.toMutableSet() ?: mutableSetOf()

        homeContainer = findViewById(R.id.homeContainer)
        drawerContainer = findViewById(R.id.drawerContainer)
        dockContainer = findViewById(R.id.dockContainer)
        batteryText = findViewById(R.id.batteryText)
        searchBar = findViewById(R.id.searchBar)
        appGrid = findViewById(R.id.appGrid)

        appGrid.layoutManager = GridLayoutManager(this, gridColumns)
        appGrid.setHasFixedSize(true)
        appGrid.setItemViewCacheSize(24)

        adapter = AppAdapter(
            packageManager = packageManager,
            iconCache = iconCache,
            showLabels = showLabels,
            onAppClick = { launchApp(it) },
            onAppLongClick = { view, app -> showAppMenu(view, app) }
        )
        appGrid.adapter = adapter

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val diffY = e2.y - e1.y
                if (abs(diffY) > 90 && abs(velocityY) > 250) {
                    if (diffY < 0 && drawerContainer.visibility != View.VISIBLE) {
                        openDrawer(focusSearch = false)
                        return true
                    } else if (diffY > 0 && drawerContainer.visibility == View.VISIBLE && !appGrid.canScrollVertically(-1)) {
                        closeDrawer()
                        return true
                    }
                }
                return false
            }
        })

        homeContainer.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }

        findViewById<View>(R.id.homeSearchPill).setOnClickListener {
            openDrawer(focusSearch = true)
        }

        findViewById<View>(R.id.btnDrawerMenu).setOnClickListener { view ->
            showDrawerSettingsMenu(view)
        }

        searchBar.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterApps(s?.toString()?.trim()?.lowercase().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerContainer.visibility == View.VISIBLE) closeDrawer()
            }
        })

        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        loadApps()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {}
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        closeDrawer()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            iconCache.evictAll()
        }
    }

    private fun visibleApps(): List<AppEntry> =
        allApps.filter { it.packageName !in hiddenPackages }

    private fun filterApps(query: String) {
        val visible = visibleApps()
        adapter.submitList(
            if (query.isEmpty()) visible
            else visible.filter { it.label.lowercase().contains(query) }
        )
    }

    private fun saveHiddenApps() {
        prefs.edit().putStringSet("hidden_apps", hiddenPackages.toSet()).apply()
        filterApps(searchBar.text?.toString()?.trim()?.lowercase().orEmpty())
        populateDock(visibleApps())
    }

    private fun openDrawer(focusSearch: Boolean) {
        drawerContainer.visibility = View.VISIBLE
        drawerContainer.translationY = 120f
        drawerContainer.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(190)
            .start()
        homeContainer.animate()
            .alpha(0f)
            .setDuration(120)
            .withEndAction { homeContainer.visibility = View.GONE }
            .start()

        if (focusSearch) {
            searchBar.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(searchBar, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeDrawer() {
        if (drawerContainer.visibility == View.VISIBLE) {
            searchBar.setText("")
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(searchBar.windowToken, 0)
            homeContainer.visibility = View.VISIBLE
            homeContainer.animate().alpha(1f).setDuration(170).start()
            drawerContainer.animate()
                .alpha(0f)
                .translationY(100f)
                .setDuration(150)
                .withEndAction { drawerContainer.visibility = View.GONE }
                .start()
        }
    }

    private fun showDrawerSettingsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Hidden Apps (${hiddenPackages.size})")
        popup.menu.add(0, 2, 1, if (showLabels) "Hide App Names" else "Show App Names")
        popup.menu.add(0, 3, 2, if (gridColumns == 4) "Switch to 5 Columns" else "Switch to 4 Columns")
        popup.menu.add(0, 4, 3, "Refresh App List")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showHiddenAppsDialog()
                2 -> {
                    showLabels = !showLabels
                    prefs.edit().putBoolean("show_labels", showLabels).apply()
                    adapter.setShowLabels(showLabels)
                }
                3 -> {
                    gridColumns = if (gridColumns == 4) 5 else 4
                    prefs.edit().putInt("grid_columns", gridColumns).apply()
                    appGrid.layoutManager = GridLayoutManager(this, gridColumns)
                }
                4 -> {
                    iconCache.evictAll()
                    loadApps()
                }
            }
            true
        }
        popup.show()
    }

    private fun showHiddenAppsDialog() {
        val hiddenEntries = allApps.filter { it.packageName in hiddenPackages }
        if (hiddenEntries.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Hidden Apps")
                .setMessage("No hidden apps yet. Long-press any app and tap \"Hide App\" to hide it.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val labels = hiddenEntries.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Hidden Apps (Tap to Unhide)")
            .setItems(labels) { _, which ->
                hiddenPackages.remove(hiddenEntries[which].packageName)
                saveHiddenApps()
            }
            .setNeutralButton("Unhide All") { _, _ ->
                hiddenPackages.clear()
                saveHiddenApps()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAppMenu(anchor: View, app: AppEntry) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Open")
        popup.menu.add(0, 2, 1, "Hide App")
        popup.menu.add(0, 3, 2, "App Info")
        popup.menu.add(0, 4, 3, "Uninstall")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> launchApp(app)
                2 -> {
                    hiddenPackages.add(app.packageName)
                    saveHiddenApps()
                }
                3 -> {
                    val infoIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${app.packageName}")
                    }
                    startActivity(infoIntent)
                }
                4 -> {
                    val delIntent = Intent(Intent.ACTION_DELETE).apply {
                        data = Uri.parse("package:${app.packageName}")
                    }
                    startActivity(delIntent)
                }
            }
            true
        }
        popup.show()
    }

    private fun populateDock(apps: List<AppEntry>) {
        dockContainer.removeAllViews()
        val keywords = listOf("phone", "dialer", "message", "chrome", "browser", "camera", "whatsapp")
        val chosen = mutableListOf<AppEntry>()
        for (kw in keywords) {
            val match = apps.firstOrNull { it.label.lowercase().contains(kw) && it !in chosen }
            if (match != null) chosen.add(match)
            if (chosen.size == 4) break
        }
        if (chosen.size < 4) {
            for (app in apps) {
                if (app !in chosen) chosen.add(app)
                if (chosen.size == 4) break
            }
        }

        val sizePx = (50 * resources.displayMetrics.density).toInt()
        for (app in chosen) {
            val iconView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, sizePx, 1f)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = app.label
                val drawable = try {
                    packageManager.getApplicationIcon(app.packageName)
                } catch (_: Exception) {
                    packageManager.defaultActivityIcon
                }
                setImageDrawable(drawable)
                setOnClickListener { launchApp(app) }
                setOnLongClickListener { view ->
                    showAppMenu(view, app)
                    true
                }
            }
            dockContainer.addView(iconView)
        }
    }

    private fun loadApps() {
        lifecycleScope.launch(Dispatchers.IO) {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = packageManager.queryIntentActivities(intent, 0)
            val entries = resolved.mapNotNull { info ->
                val pkg = info.activityInfo.packageName
                if (pkg == packageName) return@mapNotNull null
                AppEntry(
                    label = info.loadLabel(packageManager).toString(),
                    packageName = pkg,
                    activityName = info.activityInfo.name
                )
            }.sortedBy { it.label.lowercase() }

            withContext(Dispatchers.Main) {
                allApps = entries
                val visible = visibleApps()
                adapter.submitList(visible)
                populateDock(visible)
            }
        }
    }

    private fun launchApp(app: AppEntry) {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(app.packageName, app.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        startActivity(intent)
    }
}

class AppAdapter(
    private val packageManager: PackageManager,
    private val iconCache: LruCache<String, Bitmap>,
    private var showLabels: Boolean,
    private val onAppClick: (AppEntry) -> Unit,
    private val onAppLongClick: (View, AppEntry) -> Unit
) : RecyclerView.Adapter<AppAdapter.ViewHolder>() {

    private var items: List<AppEntry> = emptyList()

    fun submitList(newList: List<AppEntry>) {
        items = newList
        notifyDataSetChanged()
    }

    fun setShowLabels(show: Boolean) {
        showLabels = show
        notifyDataSetChanged()
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.appIcon)
        val label: TextView = view.findViewById(R.id.appLabel)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return ViewHolder(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val app = items[position]
        holder.label.text = app.label
        holder.label.visibility = if (showLabels) View.VISIBLE else View.GONE

        val cached = iconCache.get(app.packageName)
        if (cached != null) {
            holder.icon.setImageBitmap(cached)
        } else {
            val drawable: Drawable = try {
                packageManager.getApplicationIcon(app.packageName)
            } catch (_: Exception) {
                packageManager.defaultActivityIcon
            }
            val bmp = drawableToSmallBitmap(drawable, 96)
            iconCache.put(app.packageName, bmp)
            holder.icon.setImageBitmap(bmp)
        }

        holder.itemView.setOnClickListener { onAppClick(app) }
        holder.itemView.setOnLongClickListener { view ->
            onAppLongClick(view, app)
            true
        }
    }

    private fun drawableToSmallBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp
    }
}
