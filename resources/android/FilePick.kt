package com.blutrixx.plugins.nativephp_telephony_gateway

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.nativephp.mobile.bridge.BridgeFunction
import com.nativephp.mobile.bridge.BridgeResponse
import java.io.File

/**
 * A file the person picks with Android's own document picker (2.1.0), for an app whose web view cannot open one (the
 * NativePHP web view has no file chooser). PickFile opens the picker for a token and answers at once; the choice is
 * copied into the app's cache and recorded under that token; PickedFile tells how it went: pending, chosen (its name,
 * size and path), cancelled or failed. The app reads the file from the path and deletes it.
 */
object FilePick {
    private const val TAG = "TelephonyGatewayPick"
    private const val PREFS = "telephony_gateway_pick"
    const val MAX_BYTES = 10L * 1024 * 1024
    private val MIME = arrayOf(
        "text/*",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-excel",
        "application/csv",
        "application/octet-stream",
    )

    fun mimes(): Array<String> = MIME

    fun record(context: Context, token: String, state: String, name: String? = null, path: String? = null, size: Long? = null) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("token", token).putString("state", state)
            .putString("name", name).putString("path", path).putLong("size", size ?: 0L)
            .apply()
    }

    fun read(context: Context, token: String): Map<String, Any> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("token", null) != token) return mapOf("state" to "unknown")
        val out = mutableMapOf<String, Any>("state" to (p.getString("state", "pending") ?: "pending"))
        p.getString("name", null)?.let { out["name"] = it }
        p.getString("path", null)?.let { out["path"] = it }
        out["size"] = p.getLong("size", 0L)
        return out
    }

    fun pending(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("token", null)

    /** Copies the chosen document into the cache; records chosen, or failed when it cannot be read or is too big. */
    fun take(context: Context, token: String, uri: Uri?) {
        if (uri == null) {
            record(context, token, "cancelled")
            return
        }
        try {
            var name = "file"
            var size = -1L
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (n >= 0) name = c.getString(n) ?: name
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
            if (size > MAX_BYTES) {
                record(context, token, "too_big", name)
                return
            }
            val dir = File(context.cacheDir, "nj-picked").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // one picked file at a time
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
            val out = File(dir, "${System.currentTimeMillis()}-$safe")
            var copied = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        copied += n
                        if (copied > MAX_BYTES) {
                            o.close(); out.delete()
                            record(context, token, "too_big", name)
                            return
                        }
                        o.write(buf, 0, n)
                    }
                }
            } ?: throw IllegalStateException("no stream")
            record(context, token, "chosen", name, out.absolutePath, copied)
        } catch (e: Exception) {
            Log.e(TAG, "picking failed", e)
            record(context, token, "failed")
        }
    }
}

/** Opens the picker once; kept by the activity across a rotation or a process restore, so the result still lands. */
class FilePickFragment : Fragment() {
    private val launcher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ctx = context?.applicationContext
        val token = ctx?.let { FilePick.pending(it) }
        if (ctx != null && token != null) FilePick.take(ctx, token, uri)
        parentFragmentManager.beginTransaction().remove(this).commitAllowingStateLoss()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) launcher.launch(FilePick.mimes())
    }

    companion object {
        const val TAG = "nj-file-pick"
    }
}
