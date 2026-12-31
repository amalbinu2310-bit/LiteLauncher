package com.example.litelauncher

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppEntry(
    val label: String,
    val packageName: String,
    val activityName: String
)

class MainActivity : AppCompatActivity() {

    private lateinit var homeContainer: View
    private lateinit var drawerContainer: View
    private lateinit var searchBar: EditText
    private lateinit var adapter: AppAdapter

    private var allApps: List<AppEntry> = emptyList()

    private val iconCache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int = bitmap.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        homeContainer = findViewById(R.id.homeContainer)
        drawerContainer = findViewById(R.id.drawerContainer)
        searchBar = findViewById(R.id.searchBar)

        val appGrid = findViewById<RecyclerView>(R.id.appGrid)
        appGrid.layoutManager = GridLayoutManager(this, 4)
        appGrid.setHasFixedSize(true)
        appGrid.setItemViewCacheSize(20)

        adapter = AppAdapter(
            packageManager = packageManager,
            iconCache = iconCache,
            onAppClick = { launchApp(it) }
        )
        appGrid.adapter = adapter

        findViewById<View>(R.id.btnOpenDrawer).setOnClickListener { openDrawer() }

        searchBar.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim()?.lowercase().orEmpty()
                adapter.submitList(
                    if (query.isEmpty()) allApps
                    else allApps.filter { it.label.lowercase().contains(query) }
                )
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerContainer.visibility == View.VISIBLE) closeDrawer()
            }
        })

        loadApps()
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

    private fun openDrawer() {
        drawerContainer.visibility = View.VISIBLE
        homeContainer.visibility = View.GONE
    }

    private fun closeDrawer() {
        if (drawerContainer.visibility == View.VISIBLE) {
            searchBar.setText("")
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(searchBar.windowToken, 0)
            drawerContainer.visibility = View.GONE
            homeContainer.visibility = View.VISIBLE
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
                adapter.submitList(entries)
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
    private val onAppClick: (AppEntry) -> Unit
) : RecyclerView.Adapter<AppAdapter.ViewHolder>() {

    private var items: List<AppEntry> = emptyList()

    fun submitList(newList: List<AppEntry>) {
        items = newList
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
    }

    private fun drawableToSmallBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp
    }
}
