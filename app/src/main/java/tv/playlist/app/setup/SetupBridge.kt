package tv.playlist.app.setup

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

object SetupBridge {
    data class Now(val key: String, val name: String, val number: String)

    @Volatile var now: Now? = null

    private val main = Handler(Looper.getMainLooper())
    private val toasts = CopyOnWriteArrayList<(String) -> Unit>()
    private val commands = CopyOnWriteArrayList<(String, String) -> Unit>()

    fun addToast(listener: (String) -> Unit): () -> Unit {
        toasts.add(listener)
        return { toasts.remove(listener) }
    }

    fun addCommand(listener: (String, String) -> Unit): () -> Unit {
        commands.add(listener)
        return { commands.remove(listener) }
    }

    fun toast(text: String) {
        main.post { toasts.forEach { it(text) } }
    }

    fun command(action: String, key: String) {
        main.post { commands.forEach { it(action, key) } }
    }
}
