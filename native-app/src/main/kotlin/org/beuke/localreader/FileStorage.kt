package org.beuke.localreader

import android.util.AtomicFile
import java.io.FileOutputStream

internal const val FILE_BUFFER_BYTES = 64 * 1024

/** Roll back incomplete writes without intercepting the original error or cancellation. */
internal inline fun AtomicFile.writeAtomically(write: (FileOutputStream) -> Unit) {
    val output = startWrite()
    var committed = false
    try {
        write(output)
        finishWrite(output)
        committed = true
    } finally {
        if (!committed) failWrite(output)
    }
}
