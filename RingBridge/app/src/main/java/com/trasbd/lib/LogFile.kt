package com.trasbd.lib

import java.io.File

/**
 * A text log on disk, using at most about [maxBytes]. At half that, it becomes the ".old" file
 * (replacing the previous one) and a new one starts.
 */
class LogFile(val file: File, private val maxBytes: Long = 100_000_000) {

    private val oldFile = File(file.parentFile, "${file.name}.old")

    /** Returns once the line is written, and throws if it could not be. */
    @Synchronized
    fun append(line: String) {
        if (file.length() > maxBytes / 2) {
            oldFile.delete()
            file.renameTo(oldFile)
        }
        file.appendText(line + "\n")
    }
}
