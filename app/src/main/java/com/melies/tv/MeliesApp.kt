// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import android.app.Application
import android.content.Context
import android.media.tv.TvContract
import android.net.Uri
import android.os.Bundle
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal const val TCL_INPUT_PREFIX = "com.tcl.tvinput/"

internal class PreloadedChannels(
    val savedId: Long,
    val channels: List<Channel>,
    val uris: Array<Uri?>,
    val bundles: Array<Bundle?>,
)

internal fun buildTuneBundle(channel: Channel): Bundle? =
    if (channel.key > 0 && channel.inputId.startsWith(TCL_INPUT_PREFIX)) {
        Bundle(1).apply { putInt("dbprimarykey", channel.key) }
    } else null

class MeliesApp : Application() {
    // Single background IO worker: runs in parallel with MainLooper while strictly serializing
    // snapshot preload, TvProvider queries, and atomic channels.tsv.tmp writes without races.
    val io: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "melies-io").apply { isDaemon = true }
    }

    @Volatile
    private var snapshotFuture: Future<PreloadedChannels?>? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Overlap flash read + TSV decode + Uri/Bundle allocation on a second CPU core while
        // ActivityThread initializes Instrumentation, PhoneWindow, DecorView, and MainActivity.
        val file = File(base.noBackupFilesDir, "channels.tsv")
        snapshotFuture = io.submit(Callable {
            if (!file.exists()) return@Callable null
            val (savedId, list) = runCatching { decodeSnapshot(file.readText()) }.getOrNull()
                ?: return@Callable null
            if (list.isEmpty()) return@Callable null
            val uris = arrayOfNulls<Uri>(list.size)
            val bundles = arrayOfNulls<Bundle>(list.size)
            for (i in list.indices) {
                uris[i] = TvContract.buildChannelUri(list[i].id)
                bundles[i] = buildTuneBundle(list[i])
            }
            PreloadedChannels(savedId, list, uris, bundles)
        })
    }

    internal fun consumePreloadedSnapshot(): PreloadedChannels? {
        val f = snapshotFuture ?: return null
        snapshotFuture = null
        return runCatching { f.get() }.getOrNull()
    }
}
