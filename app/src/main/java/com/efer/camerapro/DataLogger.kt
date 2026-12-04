package com.efer.camerapro

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedWriter

/** CSV por video en Descargas/Camera_Pro: exposición pedida/real + mediciones + histograma 32 bins. */
class DataLogger(private val ctx: Context, baseName: String, headerInfo: String) {
    private var uri: Uri? = null
    private var w: BufferedWriter? = null

    init {
        try {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$baseName.csv")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Camera_Pro")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            uri?.let { w = ctx.contentResolver.openOutputStream(it)?.bufferedWriter() }
            w?.write(headerInfo)
            val sb = StringBuilder("t_ms,modo,ev_user,reduccion,red_obj,iso_req,exp_req_ns,iso_real,exp_real_ns,luces_H,clip_pct,media,p50,tope,velocidad,boost,brusco")
            for (i in 0 until 32) sb.append(",h").append(i)
            w?.write(sb.toString()); w?.newLine()
        } catch (_: Exception) { w = null }
    }

    fun log(line: String) {
        try { w?.write(line); w?.newLine() } catch (_: Exception) {}
    }

    fun close() {
        try { w?.close() } catch (_: Exception) {}
        w = null
        uri?.let {
            try {
                val cv = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                ctx.contentResolver.update(it, cv, null, null)
            } catch (_: Exception) {}
        }
        uri = null
    }
}
