package rdx.works.peerdroid.data

import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps repeated identical log lines from flooding the logs: a line is logged when it differs from the previous one
 * for the same key, or when [windowMs] passed since that key last logged. The repetitions skipped meanwhile are counted
 * into the next line that is logged.
 *
 * @param clock milliseconds, injectable for tests.
 */
internal class LogThrottle(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {

    private class Entry(val line: String, val loggedAt: Long, val skipped: Int)

    private val entries = ConcurrentHashMap<String, Entry>()

    /**
     * Calls [log] with [line] (with the count of skipped repetitions appended) unless it repeats the previous line
     * of [key] within the window.
     */
    fun log(key: String, line: String, log: (String) -> Unit) {
        val now = clock()
        var lineToLog: String? = null
        entries.compute(key) { _, previous ->
            when {
                previous == null || previous.line != line || now - previous.loggedAt >= windowMs -> {
                    val skipped = previous?.takeIf { it.line == line }?.skipped ?: 0
                    lineToLog = if (skipped > 0) "$line (repeated $skipped more times)" else line
                    Entry(line = line, loggedAt = now, skipped = 0)
                }

                else -> Entry(line = previous.line, loggedAt = previous.loggedAt, skipped = previous.skipped + 1)
            }
        }
        lineToLog?.let(log)
    }

    /**
     * Forgets [key], e.g. once its link is deleted.
     */
    fun forget(key: String) {
        entries.remove(key)
    }

    companion object {
        private const val DEFAULT_WINDOW_MS = 60_000L
    }
}
