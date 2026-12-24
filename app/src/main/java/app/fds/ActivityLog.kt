package app.fds

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A plain text log kept on the phone (never sent anywhere). It records what the AI asked for and
 * what happened, so problems can be diagnosed. Keeps roughly the last 400 lines.
 */
class ActivityLog(private val file: File) {
    private val lock = Any()
    private val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

    fun add(line: String) {
        synchronized(lock) {
            try {
                BoundedLogs.append(file, format.format(Date()) + "  " + line.take(600) + "\n", BoundedLogs.ACTIVITY)
            } catch (e: Exception) {
                // Logging must never break the app.
            }
        }
    }

    fun readAll(): String = synchronized(lock) {
        try {
            if (file.exists()) BoundedLogs.tail(file, BoundedLogs.ACTIVITY).decodeToString() else ""
        } catch (e: Exception) {
            ""
        }
    }

    /** 1.9.9：删掉单个任务的日志。 */
    fun removeTask(start: String, title: String) {
        synchronized(lock) {
            try {
                if (file.exists()) file.writeText(LogTasks.without(BoundedLogs.tail(file, BoundedLogs.ACTIVITY).decodeToString(), start, title))
            } catch (e: Exception) { }
        }
    }

    fun clear() {
        synchronized(lock) {
            try {
                file.delete()
            } catch (e: Exception) {
                // ignore
            }
        }
    }
}
