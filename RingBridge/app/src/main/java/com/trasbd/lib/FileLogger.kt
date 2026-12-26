package com.trasbd.lib

import android.util.Log
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** Writes everything, including raw frames, to a [LogFile] off the calling thread. */
class FileLogger(private val logFile: LogFile) : ILogger {

    private val executor = Executors.newSingleThreadExecutor()
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    private fun write(level: String, tag: String, msg: String, t: Throwable? = null) {
        val time = LocalDateTime.now().format(timeFormat)
        val error = t?.let { "\n" + it.stackTraceToString() } ?: ""
        executor.execute {
            try {
                logFile.append("$time $level [$tag] $msg$error")
            } catch (e: Exception) {
                Log.e("FileLogger", "Could not write log line", e)
            }
        }
    }

    override fun d(tag: String, msg: String) = write("D", tag, msg)
    override fun i(tag: String, msg: String) = write("I", tag, msg)
    override fun w(tag: String, msg: String, t: Throwable?) = write("W", tag, msg, t)
    override fun e(tag: String, msg: String, t: Throwable?) = write("E", tag, msg, t)
}
