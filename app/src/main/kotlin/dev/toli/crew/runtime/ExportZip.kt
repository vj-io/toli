package dev.toli.crew.runtime

import dev.toli.core.job.AppBundle
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Every file of [bundle] at the root of a zip, plus `checks.json` ([checksJson]) so that the checks travel with the code. */
fun exportZip(bundle: AppBundle, checksJson: String): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        (bundle.files - "checks.json" + ("checks.json" to checksJson)).forEach { (name, text) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.encodeToByteArray())
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}
