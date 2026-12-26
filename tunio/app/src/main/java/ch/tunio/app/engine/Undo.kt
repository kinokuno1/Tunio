package ch.tunio.app.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * "Deleted “X” · Undo" with a timer: the thing disappears right away, but is only really deleted when the timer runs
 * out (or when another delete comes along). Undo puts it back exactly as it was.
 */
object Undo {
    const val SECONDS = 6

    class Pending(val message: String, val undo: () -> Unit, val commit: () -> Unit) {
        val started: Long = System.currentTimeMillis()
    }

    val pending = MutableStateFlow<Pending?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var timer: Job? = null

    /** Shows the bar. [undo] puts things back; [commit] does the permanent part (deleting files) when time is up. */
    fun offer(message: String, undo: () -> Unit, commit: () -> Unit = {}) {
        finish()
        val p = Pending(message, undo, commit)
        pending.value = p
        timer = scope.launch {
            delay(SECONDS * 1000L)
            if (pending.value === p) finish()
        }
    }

    fun undo() {
        val p = pending.value ?: return
        timer?.cancel()
        pending.value = null
        p.undo()
    }

    fun finish() {
        val p = pending.value ?: return
        timer?.cancel()
        pending.value = null
        p.commit()
    }
}
