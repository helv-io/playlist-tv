package tv.playlist.app

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import tv.playlist.app.net.formatHeaderBlock
import tv.playlist.app.net.parseHeaderBlock
import tv.playlist.app.store.Playlist
import tv.playlist.app.store.PlaylistIntents
import tv.playlist.app.store.PlaylistStore
import java.util.UUID

class EditPlaylistActivity : Activity() {
    private lateinit var store: PlaylistStore
    private var playlistId: String? = null
    private var deleteArmed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        store = PlaylistStore(this)
        val existing = intent.getStringExtra(PlaylistIntents.EXTRA_ID)?.let { store.find(it) }
        playlistId = existing?.id
        findViewById<TextView>(R.id.title).setText(
            if (existing == null) R.string.add_title else R.string.edit_title,
        )
        val url = findViewById<EditText>(R.id.url)
        val name = findViewById<EditText>(R.id.name)
        val cache = findViewById<CheckBox>(R.id.cache)
        val showOnHome = findViewById<CheckBox>(R.id.show_on_home)
        val useLastFrame = findViewById<CheckBox>(R.id.use_last_frame)
        val username = findViewById<EditText>(R.id.username)
        val password = findViewById<EditText>(R.id.password)
        val headers = findViewById<EditText>(R.id.headers)
        if (existing != null) {
            url.setText(existing.url)
            name.setText(existing.name)
            cache.isChecked = existing.cacheStreams
            showOnHome.isChecked = existing.showOnHome
            useLastFrame.isChecked = existing.useLastFrame
            username.setText(existing.username)
            password.setText(existing.password)
            headers.setText(formatHeaderBlock(existing.headers))
        }
        val delete = findViewById<Button>(R.id.delete)
        if (existing != null) {
            delete.visibility = View.VISIBLE
            delete.setOnClickListener {
                if (!deleteArmed) {
                    deleteArmed = true
                    delete.setText(R.string.confirm_delete)
                } else {
                    store.delete(existing.id)
                    store.requestManualSync()
                    finish()
                }
            }
            delete.setOnFocusChangeListener { _, focused ->
                if (!focused) {
                    deleteArmed = false
                    delete.setText(R.string.delete)
                }
            }
        }
        findViewById<Button>(R.id.save).setOnClickListener {
            if (save(url, name, cache, showOnHome, useLastFrame, username, password, headers)) {
                store.requestManualSync()
                finish()
            }
        }
        url.requestFocus()
    }

    private fun save(
        urlField: EditText,
        nameField: EditText,
        cacheField: CheckBox,
        showOnHomeField: CheckBox,
        useLastFrameField: CheckBox,
        userField: EditText,
        passwordField: EditText,
        headerField: EditText,
    ): Boolean {
        val url = urlField.text.toString().trim()
        if (url.length > 4096 || nameField.text.length > 200) {
            status(R.string.too_long)
            return false
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            status(R.string.bad_url)
            return false
        }
        val username = userField.text.toString()
        val password = passwordField.text.toString()
        if (username.contains('\n') || username.contains('\r') || password.contains('\n') || password.contains('\r')) {
            status(R.string.bad_credentials)
            return false
        }
        val headers = try {
            parseHeaderBlock(headerField.text.toString())
        } catch (_: IllegalArgumentException) {
            status(R.string.bad_headers)
            return false
        }
        store.save(
            Playlist(
                id = playlistId ?: UUID.randomUUID().toString(),
                name = nameField.text.toString().trim(),
                url = url,
                cacheStreams = cacheField.isChecked,
                showOnHome = showOnHomeField.isChecked,
                username = username,
                password = password,
                headers = headers,
                useLastFrame = useLastFrameField.isChecked,
            ),
        )
        return true
    }

    private fun status(res: Int) {
        findViewById<TextView>(R.id.form_status).setText(res)
    }
}
