package tv.playlist.app

import android.app.Activity
import android.content.Intent
import android.media.tv.TvContract
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import tv.playlist.app.grid.GridBudget
import tv.playlist.app.m3u.compareDisplayNumbers
import tv.playlist.app.setup.SetupBridge
import tv.playlist.app.setup.decorateChannels
import tv.playlist.app.setup.qrBitmap
import tv.playlist.app.setup.readStoredChannelPrefs
import tv.playlist.app.store.Playlist
import tv.playlist.app.store.PlaylistIntents
import tv.playlist.app.store.PlaylistStore
import tv.playlist.app.store.UpsertRejected
import tv.playlist.app.sync.ChannelSync
import tv.playlist.app.update.UpdatesUi
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var store: PlaylistStore
    private lateinit var statusView: TextView
    private lateinit var channelView: LinearLayout
    private lateinit var homeView: View
    private lateinit var setupView: View
    private lateinit var fieldsView: LinearLayout
    private lateinit var toastView: TextView
    private var editingId: String? = null
    private var toastHide: Runnable? = null
    private var stopToast: (() -> Unit)? = null
    private var stopCommand: (() -> Unit)? = null
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "playlist-sync").apply { isDaemon = true }
    }
    private var resumed = false
    private var skipNextSync = false
    private lateinit var updates: UpdatesUi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setResult(RESULT_OK)
        store = PlaylistStore(this)
        statusView = findViewById(R.id.status)
        channelView = findViewById(R.id.channels)
        homeView = findViewById(R.id.home)
        setupView = findViewById(R.id.setup)
        fieldsView = findViewById(R.id.tv_fields)
        toastView = findViewById(R.id.toast)
        findViewById<TextView>(R.id.version).text = "Playlist TV ${BuildConfig.VERSION_NAME}"
        findViewById<Button>(R.id.open_setup).setOnClickListener { showSetup() }
        findViewById<Button>(R.id.save).setOnClickListener { saveSetup() }
        findViewById<Button>(R.id.add).setOnClickListener {
            editingId = null
            showSetup()
        }
        findViewById<Button>(R.id.channels_button).setOnClickListener {
            if (store.list().isNotEmpty()) showHome()
        }
        updates = UpdatesUi(
            this,
            findViewById(R.id.update_banner),
            findViewById(R.id.check_updates),
            findViewById(R.id.update_status),
            io,
        )
        updates.bind()
        toastView.setOnClickListener { hideToast() }
        stopToast = SetupBridge.addToast { showToast(it) }
        stopCommand = SetupBridge.addCommand { action, key ->
            if (action == "play" && key.isNotBlank()) {
                startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_CHANNEL_KEY, key))
            } else if (action == "up" || action == "down") {
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .putExtra(PlayerActivity.EXTRA_CHANNEL_KEY, key.ifBlank { loadChannels().firstOrNull()?.key })
                        .putExtra(PlayerActivity.EXTRA_STEP, if (action == "up") 1 else -1),
                )
            }
        }
        if (applyIntent(intent)) store.requestManualSync()
        if (store.list().isEmpty()) showSetup() else findViewById<Button>(R.id.open_setup).requestFocus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!applyIntent(intent)) return
        if (resumed) {
            sync(includePlaceholders = true)
        } else {
            store.requestManualSync()
        }
    }

    override fun onStart() {
        super.onStart()
        resumed = true
        render()
        updates.checkOnLaunch()
        updates.resumePendingInstall()
        if (skipNextSync) {
            skipNextSync = false
            return
        }
        sync(includePlaceholders = store.consumeManualSync())
    }

    override fun onStop() {
        resumed = false
        super.onStop()
    }

    override fun onDestroy() {
        stopToast?.invoke()
        stopCommand?.invoke()
        toastView.removeCallbacks(toastHide)
        io.shutdown()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (setupView.visibility == View.VISIBLE) showHome() else showSetup()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onBackPressed() {
        if (setupView.visibility == View.VISIBLE && store.list().isNotEmpty()) {
            showHome()
            return
        }
        super.onBackPressed()
    }

    private fun applyIntent(intent: Intent): Boolean {
        GridBudget.applyIntent(this, intent)
        return try {
            store.upsert(intent)
        } catch (e: UpsertRejected) {
            skipNextSync = true
            setStatus(e.message ?: getString(R.string.bad_url), problem = true)
            false
        }
    }

    private fun sync(includePlaceholders: Boolean) {
        setStatus(getString(R.string.syncing), problem = false)
        io.execute {
            val result = runCatching { ChannelSync(applicationContext).sync(includePlaceholders) }
            ui.post {
                if (isDestroyed) return@post
                result.fold(
                    onSuccess = { report ->
                        setStatus(report.summary, report.problem)
                        render()
                        if (report.channelCount > 0) askBrowsable()
                        if (report.homeChannelId > 0) askHomeBrowsable(report.homeChannelId)
                    },
                    onFailure = {
                        setStatus(getString(R.string.sync_failed), problem = true)
                    },
                )
            }
        }
    }

    private fun render() {
        if (store.list().isEmpty() && setupView.visibility != View.VISIBLE) showSetup()
        channelView.removeAllViews()
        val channels = visibleChannels()
        if (channels.isEmpty()) {
            channelView.addView(note(getString(R.string.no_channels)))
        } else {
            for (row in channels) {
                val button = layoutInflater.inflate(R.layout.item_playlist, channelView, false) as Button
                button.isSingleLine = false
                button.maxLines = 3
                button.text = row.label()
                button.setOnClickListener {
                    startActivity(
                        Intent(this, PlayerActivity::class.java)
                            .putExtra(PlayerActivity.EXTRA_CHANNEL_KEY, row.key),
                    )
                }
                channelView.addView(button)
            }
        }
    }

    private fun loadChannels(): List<ChannelRow> {
        return try {
            val uri = TvContract.buildChannelsUriForInput(ChannelSync.tvInputId(this))
            val projection = arrayOf(
                TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID,
                TvContract.Channels.COLUMN_DISPLAY_NUMBER,
                TvContract.Channels.COLUMN_DISPLAY_NAME,
                TvContract.Channels.COLUMN_DESCRIPTION,
            )
            val rows = ArrayList<ChannelRow>()
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val key = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID)
                val number = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DISPLAY_NUMBER)
                val name = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DISPLAY_NAME)
                val group = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DESCRIPTION)
                while (cursor.moveToNext()) {
                    val channelKey = cursor.getString(key).orEmpty()
                    if (channelKey.isEmpty()) continue
                    rows += ChannelRow(
                        channelKey,
                        cursor.getString(number).orEmpty(),
                        cursor.getString(name).orEmpty(),
                        cursor.getString(group).orEmpty(),
                    )
                }
            }
            rows.sortedWith { a, b -> compareDisplayNumbers(a.number, b.number) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun visibleChannels(): List<ChannelRow> {
        val prefs = readStoredChannelPrefs(this)
        val rows = loadChannels()
        val decorated = decorateChannels(
            rows.map {
                tv.playlist.app.setup.PhoneChannel(it.key, it.name, it.number, it.group, false, false)
            },
            prefs,
        )
        val byKey = rows.associateBy { it.key }
        return decorated.filterNot { it.hidden }.mapNotNull { phone ->
            byKey[phone.key]?.copy(favorite = phone.favorite)
        }
    }

    private fun showSetup() {
        val setup = (application as PlaylistTvApp).setup
        setup.refreshAddress()
        findViewById<ImageView>(R.id.qr).setImageBitmap(qrBitmap(setup.url, 560))
        findViewById<TextView>(R.id.setup_url).text = setup.url
        renderFields()
        homeView.visibility = View.GONE
        setupView.visibility = View.VISIBLE
        setupView.alpha = 0f
        setupView.animate().alpha(1f).setDuration(150).start()
        fieldsView.findViewById<EditText>(R.id.url)?.requestFocus()
            ?: findViewById<Button>(R.id.save).requestFocus()
    }

    private fun showHome() {
        setupView.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        render()
        findViewById<Button>(R.id.open_setup).requestFocus()
    }

    private fun renderFields() {
        fieldsView.removeAllViews()
        val playlist = store.list().firstOrNull { it.id == editingId } ?: store.list().firstOrNull()
        editingId = playlist?.id
        val schema = JSONObject(assets.open("settings.json").bufferedReader().readText()).getJSONArray("playlist")
        for (i in 0 until schema.length()) {
            val field = schema.getJSONObject(i)
            if (!field.optBoolean("onTv")) continue
            val key = field.getString("key")
            if (field.getString("type") == "bool") {
                val box = CheckBox(this)
                box.tag = key
                box.text = field.getString("label")
                box.setTextColor(getColor(R.color.text))
                box.textSize = 20f
                box.minHeight = (56 * resources.displayMetrics.density).toInt()
                box.buttonTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
                box.isChecked = playlist?.cacheStreams ?: false
                fieldsView.addView(box)
            } else {
                val label = TextView(this)
                label.text = field.getString("label")
                label.setTextColor(getColor(R.color.muted))
                label.textSize = 16f
                fieldsView.addView(label)
                val input = EditText(this)
                input.id = if (key == "url") R.id.url else if (key == "name") R.id.name else View.generateViewId()
                input.tag = key
                input.setText(if (key == "url") playlist?.url.orEmpty() else playlist?.name.orEmpty())
                input.hint = field.optString("hint")
                input.setTextColor(getColor(R.color.text))
                input.setHintTextColor(getColor(R.color.muted))
                input.textSize = 22f
                input.minHeight = (64 * resources.displayMetrics.density).toInt()
                input.setBackgroundResource(R.drawable.field_bg)
                input.setPadding(28, 16, 28, 16)
                fieldsView.addView(input)
            }
        }
    }

    private fun saveSetup() {
        var url = ""
        var name = ""
        var cache = false
        for (i in 0 until fieldsView.childCount) {
            val child = fieldsView.getChildAt(i)
            val key = child.tag as? String ?: continue
            when (child) {
                is EditText -> if (key == "url") url = child.text.toString().trim() else if (key == "name") name = child.text.toString().trim()
                is CheckBox -> if (key == "cache") cache = child.isChecked
            }
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            findViewById<TextView>(R.id.form_status).setText(R.string.bad_url)
            return
        }
        val existing = store.list().firstOrNull { it.id == editingId }
        val id = existing?.id ?: UUID.randomUUID().toString()
        store.save(
            Playlist(
                id = id,
                name = name,
                url = url,
                cacheStreams = cache,
                username = existing?.username ?: "",
                password = existing?.password ?: "",
                showOnHome = existing?.showOnHome ?: true,
                headers = existing?.headers ?: emptyList(),
                useLastFrame = existing?.useLastFrame ?: true,
            ),
        )
        store.requestManualSync()
        editingId = id
        findViewById<TextView>(R.id.form_status).text = ""
        showToast(getString(R.string.save))
        sync(includePlaceholders = true)
    }

    private fun showToast(text: String) {
        toastView.text = text
        toastView.visibility = View.VISIBLE
        toastView.alpha = 1f
        toastHide?.let { toastView.removeCallbacks(it) }
        toastHide = Runnable { hideToast() }
        toastView.postDelayed(toastHide, 5000)
    }

    private fun hideToast() {
        toastView.visibility = View.GONE
    }

    private fun askBrowsable() {
        if (store.hasAskedBrowsable()) return
        val uri = TvContract.buildChannelsUriForInput(ChannelSync.tvInputId(this))
        var channelId = -1L
        try {
            contentResolver.query(
                uri,
                arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_BROWSABLE),
                null,
                null,
                null,
            )?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(TvContract.Channels._ID)
                val browsable = cursor.getColumnIndex(TvContract.Channels.COLUMN_BROWSABLE)
                while (cursor.moveToNext()) {
                    val flag = if (browsable >= 0 && !cursor.isNull(browsable)) cursor.getInt(browsable) else 0
                    if (flag == 0) {
                        channelId = cursor.getLong(id)
                        break
                    }
                }
            }
        } catch (_: Exception) {
            return
        }
        if (channelId < 0) return
        store.setAskedBrowsable()
        val intent = Intent(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE)
            .putExtra(TvContract.EXTRA_CHANNEL_ID, channelId)
        try {
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun askHomeBrowsable(channelId: Long) {
        if (store.hasAskedHome()) return
        val intent = Intent(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE)
            .putExtra(TvContract.EXTRA_CHANNEL_ID, channelId)
        try {
            // This launcher's dialog finishes immediately unless it was started for a result.
            startActivityForResult(intent, REQUEST_HOME_CHANNEL)
        } catch (_: Exception) {
            return
        }
        store.setAskedHome()
    }

    private fun note(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(getColor(R.color.muted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            val pad = (8 * resources.displayMetrics.density).toInt()
            setPadding(0, pad, 0, 0)
        }
    }

    private fun setStatus(text: String, problem: Boolean) {
        statusView.text = text
        statusView.setTextColor(getColor(if (problem) R.color.accent else R.color.muted))
    }

    private data class ChannelRow(
        val key: String,
        val number: String,
        val name: String,
        val group: String,
        val favorite: Boolean = false,
    ) {
        fun label(): String {
            val star = if (favorite) "★ " else ""
            val line = star + number.padEnd(4) + name
            return if (group.isBlank()) line else "$line\n    $group"
        }
    }

    companion object {
        private const val REQUEST_HOME_CHANNEL = 2
    }
}
