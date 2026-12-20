// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioManager
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.Programs
import android.media.tv.TvInputManager
import android.media.tv.TvTrackInfo
import android.media.tv.TvView
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

// Hidden in the SDK, but a regular runtime permission on the device.
private const val READ_TV_LISTINGS = "android.permission.READ_TV_LISTINGS"
private const val TUNE_IN_FLIGHT_MS = 260L
private const val ZAP_SETTLE_MS = 150L
private const val DIGIT_WAIT_MS = 850L
private const val AUTO_DIGIT_ENTER_GUARD_MS = 1200L
// A healthy TCL tune lists its tracks within ~0.5 s; 700 ms already retuned slow channels in a
// burst of zaps (bench.sh BURST_3CH_UP: 4 tunes). 1000 ms: picture over TCL Live 5.1 s -> 3.9 s.
private const val SOURCE_CHECK_MS = 1000L
private const val SOURCE_RECHECK_MS = 2500L
private const val TCL_SOURCE_DTV = 2 // EnTCLInputSource.EN_TCL_DTV.ordinal (com.tcl.tvmanager)
private const val INFO_MS = 10_000L
private const val GUIDE_DELAY_MS = 10_000L
private const val TUNER_OSD_MS = 6000L // how long a Sony tuner screen may stay up after its last key
private const val GREY = 0xFFB4B5BC.toInt()

// TCL's own key codes, as TCL's TV app compares them (TVActivity.onKeyDown on the C06, Android 11).
private const val TCL_LAST_CHANNEL_OLD = 2005
private const val TCL_GUIDE_OLD = 2016
private const val TCL_EPG = TvKeyService.TCL_TV_KEY // the remote's guide button; TvKeyService opens Méliès with it elsewhere
private const val TCL_OPTIONS = 4026
private const val TCL_ZOOM = 4034
private const val TCL_SOUND = 4036
private const val TCL_LAST_CHANNEL = 4081
private const val TCL_LANG = 4084
private const val TCL_SUBTITLE = 4085
private const val TCL_LIST = 4090
private const val TCL_EXIT = 4095
private const val LOGO_PLATE = 0xFF7A7B82.toInt() // a mid grey: logos come both dark and white

/**
 * Live TV on top of the TV's own tuner service (on TCL: com.tcl.tvinput), through Android's
 * standard TV input framework. No vendor libraries, so the process stays small.
 */
class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var tv: TvView
    private lateinit var banner: TextView
    private var list: ListView? = null
    private var info: InfoPanel? = null
    private val ui = Handler(Looper.getMainLooper())
    private val io: ExecutorService by lazy(LazyThreadSafetyMode.NONE) { (application as MeliesApp).io }
    private var channels = emptyList<Channel>()
    private var tuneUris = emptyArray<Uri?>()
    private var tuneBundles = emptyArray<Bundle?>()
    private var index = -1
    private var prevIndex = -1
    private var lastSavedId = -1L
    private var pendingIntentId = -1L
    private var tunedId = -1L
    private var tuningUntil = 0L
    private var sourceCheckUntil = 0L // 0: no tune yet since the last stop
    private var lastAutoDigitAt = 0L
    private var tunePending = false
    private var signalLost = false
    private var started = false
    private var observerRegistered = false
    private var badgeLoaded = false
    private var snapshotDirty = false
    private var channelsDirty = true
    private var loading = false
    private var digits = ""

    private val tvObserver = object : ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) {
            channelsDirty = true
            if (started) revalidateChannels()
        }
    }

    private val tuneNow = Runnable {
        tunePending = false
        if (started) tune()
    }
    private val deferredBanner = Runnable {
        if (started && digits.isEmpty() && !signalLost && banner.visibility != View.VISIBLE) show()
    }
    // TCL: when TCL's own TV app was on screen, its tuner session is released just after ours tunes,
    // and that release sets the tuner source to "storage": black picture, and TCL's settings hide
    // the Channels menu. A TCL tune still without tracks by now gets one retune, which restores it.
    private val sourceCheck = Runnable {
        val i = index
        val c = channels.getOrNull(i) ?: return@Runnable
        if (!started || c.id != tunedId || signalLost || !c.inputId.startsWith(TCL_INPUT_PREFIX)) return@Runnable
        if (tv.getTracks(TvTrackInfo.TYPE_AUDIO).isNullOrEmpty() && tv.getTracks(TvTrackInfo.TYPE_VIDEO).isNullOrEmpty()) {
            tv.tune(c.inputId, uriAt(i), tuneBundles[i])
        } else {
            // Back from TCL's guide, TCL's player had the channel on already: tracks came at once, then its
            // release set "storage" anyway. Setting the source again restores it; a no-op when it is right.
            tv.sendAppPrivateCommand("set_input_source", Bundle().apply { putInt("target_source", TCL_SOURCE_DTV) })
        }
    }
    // Auto-hide fades out in 150 ms (the entrance stays instant); key presses still hide at once. The
    // system animator scale applies, so "Remove animations" turns the fade into a cut.
    private fun fadeOut(v: View) = v.animate().alpha(0f).setDuration(150).withLayer().withEndAction {
        v.visibility = View.GONE
        v.alpha = 1f
    }
    private fun unfade(v: View) {
        v.animate().cancel() // a cancelled fade skips its end action
        v.alpha = 1f
    }
    private val hideBanner = Runnable { fadeOut(banner) }
    private val hideInfo = Runnable { info?.visibility = View.GONE }
    private val fadeInfo = Runnable { info?.let { fadeOut(it) } }
    private val persistSnapshot = Runnable { flushSnapshot() }
    private val commitDigits = Runnable {
        val typed = digits
        digits = ""
        val i = indexOfNumber(channels, typed)
        if (i >= 0) selectChannel(i) else if (channels.isNotEmpty()) show() else banner.visibility = View.GONE
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val dp = resources.displayMetrics.density
        tv = TvView(this).apply {
            // Keys the tuner does not want end here; TvView would hand them back to this activity,
            // which would send them to the tuner again.
            setOnUnhandledInputEventListener { true }
            setCallback(object : TvView.TvInputCallback() {
                override fun onVideoUnavailable(inputId: String, reason: Int) {
                    // The tuner reports "tuning" (1) on every zap; only real failures are worth a message.
                    if (reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING) return
                    val audioOnly = reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY
                    if (!audioOnly) signalLost = true
                    if (digits.isNotEmpty()) return
                    val c = current()
                    val why = c?.let { notice(it, audioOnly) } ?: "Sin señal"
                    say(c?.let { bannerText(it, why) } ?: why, keep = true)
                }
                override fun onVideoAvailable(inputId: String) {
                    tuningUntil = 0L
                    val recovered = signalLost
                    signalLost = false
                    ui.removeCallbacks(deferredBanner)
                    if (digits.isEmpty() && (recovered || banner.visibility != View.VISIBLE)) show()
                }
                override fun onChannelRetuned(inputId: String, uri: Uri) {
                    if (!started || tunePending) return
                    val id = runCatching { ContentUris.parseId(uri) }.getOrDefault(-1L)
                    if (tunedId >= 0 && id != tunedId) return
                    val i = channels.indexOfFirst { it.id == id }
                    if (i < 0) return
                    if (i != index) prevIndex = index
                    index = i
                    tunedId = id
                    saveLastId(id)
                    if (digits.isEmpty()) show()
                }
            })
        }
        banner = TextView(this).apply {
            textSize = 28f
            setTextColor(Color.WHITE)
            // Concentric with the logo plate inside: its 8 dp corners + this 16 dp padding.
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = 24 * dp }
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = (12 * dp).toInt()
            val p = (16 * dp).toInt()
            setPadding(p, p, p, p)
            visibility = View.GONE
        }
        root = FrameLayout(this).apply {
            addView(tv, LayoutParams(-1, -1))
            addView(banner, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                setMargins((48 * dp).toInt(), 0, 0, (48 * dp).toInt())
            })
        }
        setContentView(root)
        // TvView punches a hole to the hardware video plane; drop DecorView's redundant black fill.
        window.setBackgroundDrawable(null)

        // Consume snapshot preloaded in parallel since MeliesApp.attachBaseContext, fire Binder
        // tune() immediately, and defer Banner text layout so MainLooper stays clear for
        // TvInputManager.SessionCallback.onSessionCreated -> ITvInputSession.tune.
        pendingIntentId = intentChannelId(intent)
        restoreSnapshot(pendingIntentId)
        if (index >= 0) {
            tune()
            ui.postDelayed(deferredBanner, 48)
        }

        if (checkSelfPermission(READ_TV_LISTINGS) == PERMISSION_GRANTED) {
            ensureTvObserver()
            revalidateChannels()
        } else {
            requestPermissions(arrayOf(READ_TV_LISTINGS), 0)
        }
        // The TV button's service, if a force-stop took it away; well after the first tune.
        // runCatching: a settings write refused on this bare thread would take the whole app down.
        ui.postDelayed({ if (!isDestroyed) Thread { runCatching { TvKeyService.restore(applicationContext) } }.start() }, 3000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val targetId = intentChannelId(intent)
        if (targetId < 0) return
        val i = channels.indexOfFirst { it.id == targetId }
        if (i >= 0) {
            pendingIntentId = -1L
            selectChannel(i)
        } else {
            pendingIntentId = targetId
            channelsDirty = true
            if (checkSelfPermission(READ_TV_LISTINGS) == PERMISSION_GRANTED) revalidateChannels()
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<String>, results: IntArray) {
        if (results.firstOrNull() == PERMISSION_GRANTED) {
            ensureTvObserver()
            revalidateChannels()
        } else {
            say("Sin permiso para leer la lista de canales", keep = true)
        }
    }

    private fun ensureTvObserver() {
        if (observerRegistered) return
        observerRegistered = runCatching {
            contentResolver.registerContentObserver(Channels.CONTENT_URI, true, tvObserver)
            true
        }.getOrDefault(false)
    }

    private fun intentChannelId(intent: Intent?): Long {
        if (intent?.action != Intent.ACTION_VIEW) return -1L
        val uri = intent.data ?: return -1L
        return runCatching { ContentUris.parseId(uri) }.getOrDefault(-1L)
    }

    private fun snapshotFile() = File(noBackupFilesDir, "channels.tsv")

    private fun restoreSnapshot(requestedId: Long) {
        val preloaded = (application as? MeliesApp)?.consumePreloadedSnapshot()
        if (preloaded != null) {
            channels = preloaded.channels
            tuneUris = preloaded.uris
            tuneBundles = preloaded.bundles
            lastSavedId = preloaded.savedId
            selectInitialIndex(requestedId, preloaded.savedId, preloaded.channels)
            return
        }
        val file = snapshotFile()
        if (!file.exists()) return
        val (savedId, cached) = runCatching { decodeSnapshot(file.readText()) }.getOrNull() ?: return
        if (cached.isEmpty()) return
        applyChannelList(cached)
        lastSavedId = savedId
        selectInitialIndex(requestedId, savedId, cached)
    }

    private fun selectInitialIndex(requestedId: Long, savedId: Long, list: List<Channel>) {
        if (requestedId >= 0) {
            val reqIdx = list.indexOfFirst { it.id == requestedId }
            if (reqIdx >= 0) {
                index = reqIdx
                pendingIntentId = -1L
                return
            }
        }
        index = list.indexOfFirst { it.id == savedId }.coerceAtLeast(0)
    }

    private fun applyChannelList(newList: List<Channel>) {
        channels = newList
        tuneUris = arrayOfNulls(newList.size)
        tuneBundles = Array(newList.size) { i -> buildTuneBundle(newList[i]) }
        (this.list?.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    private fun uriAt(i: Int): Uri =
        tuneUris[i] ?: TvContract.buildChannelUri(channels[i].id).also { tuneUris[i] = it }

    private fun revalidateChannels() {
        if (loading || !channelsDirty || io.isShutdown) return
        loading = true
        channelsDirty = false
        io.execute {
            val queried = runCatching { queryTunerChannels() }.getOrNull() // the TV's input service can throw: retry later, don't crash
            val sorted = queried?.let(::sortChannels)
            val preparedUris = sorted?.let { list -> Array<Uri?>(list.size) { i -> TvContract.buildChannelUri(list[i].id) } }
            val preparedBundles = sorted?.let { list -> Array(list.size) { i -> buildTuneBundle(list[i]) } }
            ui.post {
                loading = false
                if (isDestroyed) return@post
                if (sorted == null || preparedUris == null || preparedBundles == null) {
                    channelsDirty = true
                    return@post
                }
                if (sorted.isEmpty()) {
                    applyChannelList(emptyList())
                    index = -1
                    prevIndex = -1
                    tunedId = -1L
                    closeList()
                    tv.reset()
                    say("No hay canales. Busca canales primero en la app TV de la tele.", keep = true)
                    return@post
                }
                val wantedId = pendingIntentId.takeIf { it >= 0 }
                val changed = sorted != channels
                if (changed || wantedId != null) {
                    val prevId = channels.getOrNull(prevIndex)?.id ?: -1L
                    val fallbackId = current()?.id
                        ?: lastSavedId.takeIf { it >= 0 }
                        ?: getPreferences(MODE_PRIVATE).getLong("last", -1L)
                    if (changed) {
                        channels = sorted
                        tuneUris = preparedUris
                        tuneBundles = preparedBundles
                        (this.list?.adapter as? BaseAdapter)?.notifyDataSetChanged()
                    }
                    val wantedIdx = wantedId?.let { id -> sorted.indexOfFirst { it.id == id } } ?: -1
                    index = if (wantedIdx >= 0) wantedIdx else sorted.indexOfFirst { it.id == fallbackId }.coerceAtLeast(0)
                    prevIndex = if (prevId >= 0) sorted.indexOfFirst { it.id == prevId } else -1
                    pendingIntentId = -1L
                    if (changed) writeSnapshotAsync(sorted[index].id, sorted)
                }
                if (started && !tunePending && (tunedId < 0 || current()?.id != tunedId)) {
                    tune()
                    if (digits.isEmpty()) show()
                }
                if (channelsDirty && started) revalidateChannels()
            }
        }
    }

    private fun querySingleUri(uri: Uri, projection: Array<String>): List<Channel>? =
        runCatching {
            contentResolver.query(uri, projection, null, null, null)?.use { c ->
                val out = ArrayList<Channel>(c.count.coerceAtLeast(0))
                while (c.moveToNext()) {
                    if (c.getString(4) == Channels.TYPE_PREVIEW || c.getInt(5) == 0) continue
                    val inputId = c.getString(1) ?: continue
                    out += Channel(
                        id = c.getLong(0),
                        inputId = inputId,
                        number = c.getString(2) ?: "",
                        name = c.getString(3) ?: "",
                        key = c.getInt(6),
                        radio = isRadio(c.getString(7)),
                    )
                }
                out
            }
        }.getOrNull()

    private fun queryTunerChannels(): List<Channel>? {
        val projection = arrayOf(
            Channels._ID,
            Channels.COLUMN_INPUT_ID,
            Channels.COLUMN_DISPLAY_NUMBER,
            Channels.COLUMN_DISPLAY_NAME,
            Channels.COLUMN_TYPE,
            Channels.COLUMN_BROWSABLE,
            Channels.COLUMN_INTERNAL_PROVIDER_FLAG3,
            Channels.COLUMN_SERVICE_TYPE,
        )
        val manager = getSystemService(TvInputManager::class.java)
        val tunerUris = manager?.tvInputList
            ?.filter { !it.isPassthroughInput }
            ?.map { TvContract.buildChannelsUriForInput(it.id) }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(Channels.CONTENT_URI)

        if (tunerUris.size == 1) {
            return querySingleUri(tunerUris[0], projection)
        }

        val merged = ArrayList<Channel>()
        var anySucceeded = false
        for (uri in tunerUris) {
            val part = querySingleUri(uri, projection)
            if (part != null) {
                anySucceeded = true
                merged.addAll(part)
            }
        }
        return if (anySucceeded) merged else null
    }

    private fun saveLastId(id: Long) {
        if (id == lastSavedId) return
        lastSavedId = id
        snapshotDirty = true
        ui.removeCallbacks(persistSnapshot)
        ui.postDelayed(persistSnapshot, 2000)
    }

    private fun flushSnapshot() {
        if (!snapshotDirty || channels.isEmpty()) return
        val id = current()?.id ?: lastSavedId
        getPreferences(MODE_PRIVATE).edit().putLong("last", id).apply()
        writeSnapshotAsync(id, channels)
    }

    private fun writeSnapshotAsync(lastId: Long, list: List<Channel>) {
        if (io.isShutdown) return
        lastSavedId = lastId
        snapshotDirty = false
        val encoded = encodeSnapshot(lastId, list)
        io.execute {
            runCatching {
                val tmp = File(noBackupFilesDir, "channels.tsv.tmp")
                tmp.writeText(encoded)
                tmp.renameTo(snapshotFile())
            }
        }
    }

    private fun current() = channels.getOrNull(index)

    private fun cancelPendingTune() {
        tunePending = false
        ui.removeCallbacks(tuneNow)
    }

    private fun clearDigits() {
        if (digits.isNotEmpty()) {
            digits = ""
            ui.removeCallbacks(commitDigits)
        }
    }

    private fun tune() {
        val i = index
        val c = channels.getOrNull(i) ?: return
        if (c.id == tunedId) return
        signalLost = false
        tunedId = c.id
        tuningUntil = SystemClock.uptimeMillis() + TUNE_IN_FLIGHT_MS
        tv.tune(c.inputId, uriAt(i), tuneBundles[i])
        // Only around a start: TCL's app releases its session once, just after our first tune. On later
        // zaps the check had nothing to fix and retuned slow channels (no tracks yet at 1 s): ~1 burst in 6.
        val now = SystemClock.uptimeMillis()
        if (sourceCheckUntil == 0L) sourceCheckUntil = now + SOURCE_RECHECK_MS
        ui.removeCallbacks(sourceCheck)
        if (TCL && now < sourceCheckUntil) {
            ui.postDelayed(sourceCheck, SOURCE_CHECK_MS)
            ui.postDelayed(sourceCheck, SOURCE_RECHECK_MS) // TCL's release came as late as 1.7 s
        }
        saveLastId(c.id)
    }

    private fun selectChannel(newIndex: Int) {
        if (newIndex !in channels.indices) return
        pendingIntentId = -1L
        clearDigits()
        ui.removeCallbacks(deferredBanner)
        if (newIndex != index) prevIndex = index
        index = newIndex
        cancelPendingTune()
        if (started) tune()
        show()
    }

    private fun say(text: CharSequence, keep: Boolean = false) {
        ui.removeCallbacks(deferredBanner)
        hideInfo.run()
        if (!badgeLoaded) setBadge(null)
        if (banner.text != text) banner.text = text
        unfade(banner)
        if (banner.visibility != View.VISIBLE) banner.visibility = View.VISIBLE
        ui.removeCallbacks(hideBanner)
        if (!keep) ui.postDelayed(hideBanner, 3000)
    }

    private fun show() = current()?.let { c ->
        val notice = notice(c)
        say(bannerText(c, notice), keep = notice != null)
        showLogo(c)
    }

    /** [text] ends in "  " + the name: the number before it goes grey, so the eye lands on the name. */
    private fun greyNumber(c: Channel, text: String): CharSequence {
        val end = text.length - c.name.length - 2
        if (c.number.isEmpty() || end <= 0) return text
        return SpannableString(text).apply { setSpan(ForegroundColorSpan(GREY), 0, end, 0) }
    }

    /** The banner: the channel, and under it a smaller [notice] line when there is no picture. */
    private fun bannerText(c: Channel, notice: String?): CharSequence {
        if (notice == null) return greyNumber(c, c.label)
        return SpannableStringBuilder(greyNumber(c, c.label)).apply {
            val start = length
            append('\n').append(notice)
            setSpan(RelativeSizeSpan(0.75f), start, length, 0)
        }
    }

    /** Kept on the banner under the channel's name, where there is no picture to see; null: none. */
    private fun notice(c: Channel, audioOnly: Boolean = c.radio): String? = when {
        TCL && isUhd(c.name) -> "Canal no compatible con esta tele" // the C06 decodes HEVC up to 1920×1088 only
        audioOnly -> "Escuchando la radio"
        else -> null
    }

    // Channel logos: res/values/channel_logos.xml, looked up by name. Loaded off the main thread, which tune() needs free.
    private val logos = HashMap<Long, Drawable?>() // main thread only; null: the channel has no logo
    private val meliesBadge by lazy(LazyThreadSafetyMode.NONE) {
        getDrawable(R.drawable.ic_melies_tv)!!.apply { setBounds(0, 0, intrinsicWidth, intrinsicHeight) }
    }

    /** The channel's own logo on the banner instead of Méliès's badge, once loaded. */
    private fun showLogo(c: Channel) {
        if (logos.containsKey(c.id)) return setBadge(logos[c.id])
        setBadge(null) // not the previous channel's logo meanwhile
        if (io.isShutdown) return
        io.execute {
            val logo = runCatching { loadLogo(c.name) }.getOrNull()
            ui.post {
                logos[c.id] = logo
                if (current()?.id == c.id) setBadge(logo)
            }
        }
    }

    /** On a grey plate: logos come both dark (La 1) and white (DMAX), and the banner is black. */
    private fun loadLogo(name: String): Drawable? {
        val id = resources.getIdentifier("logo_" + logoKey(name), "drawable", packageName)
        if (id == 0) return null
        val logo = getDrawable(id)!!
        val dp = resources.displayMetrics.density
        val w = (100 * dp).toInt()
        val h = (56 * dp).toInt()
        val inner = 2 * 6 * dp
        val scale = minOf((w - inner) / logo.intrinsicWidth, (h - inner) / logo.intrinsicHeight)
        val plate = GradientDrawable().apply {
            setColor(LOGO_PLATE)
            cornerRadius = 8 * dp
        }
        return LayerDrawable(arrayOf(plate, logo)).apply {
            setLayerSize(1, (logo.intrinsicWidth * scale).toInt(), (logo.intrinsicHeight * scale).toInt())
            setLayerGravity(1, Gravity.CENTER)
            setBounds(0, 0, w, h)
        }
    }

    private fun setBadge(logo: Drawable?) {
        badgeLoaded = true
        val badge = logo ?: meliesBadge
        if (banner.compoundDrawablesRelative[0] !== badge) banner.setCompoundDrawablesRelative(badge, null, null, null)
    }

    private fun previousChannel() {
        if (digits.isEmpty() && prevIndex in channels.indices && prevIndex != index) selectChannel(prevIndex)
    }

    private fun zap(delta: Int, held: Boolean) {
        if (channels.isEmpty()) return
        pendingIntentId = -1L
        clearDigits()
        ui.removeCallbacks(deferredBanner)
        val next = (index + delta).mod(channels.size)
        if (next != index) prevIndex = index
        index = next
        cancelPendingTune()
        val inFlight = SystemClock.uptimeMillis() < tuningUntil
        if (held || inFlight) {
            show()
            tunePending = true
            ui.postDelayed(tuneNow, ZAP_SETTLE_MS)
        } else {
            if (started) tune()
            show()
        }
    }

    private fun openList() {
        val lv = list ?: ListView(this).apply {
            val dp = resources.displayMetrics.density
            val padH = (20 * dp).toInt()
            val padV = (12 * dp).toInt()
            setBackgroundColor(0xE6000000.toInt())
            // TV overscan-safe area (27 dp top/bottom); rows still scroll through it.
            setPadding(0, (27 * dp).toInt(), 0, (27 * dp).toInt())
            clipToPadding = false
            divider = null
            // Its scrollbar faded out after every key press: ~19 redraws of the whole list a time,
            // which the TVs' GPUs drop. A remote has no use for it.
            isVerticalScrollBarEnabled = false
            // Focus: a soft white plate with the logo plates' 8 dp corners, not the old theme's orange bar.
            selector = InsetDrawable(
                GradientDrawable().apply { setColor(0x40FFFFFF); cornerRadius = 8 * dp },
                (32 * dp).toInt(), (2 * dp).toInt(), (12 * dp).toInt(), (2 * dp).toInt(),
            )
            adapter = object : BaseAdapter() {
                override fun getCount() = channels.size
                override fun getItem(position: Int) = channels[position]
                override fun getItemId(position: Int) = channels[position].id
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = (convertView as? TextView) ?: TextView(context).apply {
                        textSize = 20f
                        setTextColor(Color.WHITE)
                        // 48 dp from the screen edge, like the banner and INFO (TV overscan).
                        setPaddingRelative((48 * dp).toInt(), padV, padH, padV)
                        isSingleLine = true
                    }
                    val c = channels[position]
                    row.text = greyNumber(c, listLabel(c, channels.maxOf { it.number.length }))
                    // The channel on air stays marked while focus moves through the list.
                    row.typeface = if (position == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    return row
                }
            }
            setOnItemClickListener { _, _, pos, _ ->
                closeList()
                selectChannel(pos)
            }
            root.addView(this, 1, LayoutParams((420 * dp).toInt(), -1))
            list = this
        }
        hideInfo.run()
        (lv.adapter as BaseAdapter).notifyDataSetChanged() // rebind: the bold row follows zaps made while closed
        lv.visibility = View.VISIBLE
        val offset =(lv.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) / 3
        lv.setSelectionFromTop(index.coerceAtLeast(0), offset)
        lv.requestFocus()
    }

    private fun closeList() {
        list?.visibility = View.GONE
    }

    private val clock by lazy(LazyThreadSafetyMode.NONE) { DateFormat.getTimeFormat(this) }

    /** INFO: what TCL's info bar shows. The guide is read off the main thread, then the panel fills. */
    private fun showInfo() {
        val c = current() ?: return
        if (io.isShutdown) return
        val now = System.currentTimeMillis()
        io.execute {
            val program = queryProgram(c.id, now) ?: guideNow(c.name, now)
            ui.post { if (started && current()?.id == c.id) fillInfo(c, program, now) }
        }
    }

    private fun fillInfo(c: Channel, program: Program?, now: Long) {
        val p = info ?: InfoPanel().also {
            val m = (48 * resources.displayMetrics.density).toInt()
            root.addView(it, LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(m, 0, m, m) })
            info = it
        }
        ui.removeCallbacks(deferredBanner)
        ui.removeCallbacks(hideBanner)
        banner.visibility = View.GONE
        p.channel.text = greyNumber(c, c.label)
        p.channel.setCompoundDrawablesRelative(logos[c.id] ?: meliesBadge, null, null, null)
        p.hour.text = clock.format(Date(now))
        p.title.text = program?.title?.ifEmpty { null } ?: "Sin información del programa"
        val timed = program != null && program.end > program.start
        p.timeRow.visibility = if (timed) View.VISIBLE else View.GONE
        if (program != null && timed) {
            p.times.text = "${clock.format(Date(program.start))} – ${clock.format(Date(program.end))}"
            p.progress.progress = progressPermille(program.start, program.end, now)
        }
        p.details.text = (listOf(program?.genre, program?.rating) + trackDetails())
            .filterNot { it.isNullOrEmpty() }.joinToString("  ·  ")
        p.description.text = program?.description
        p.description.visibility = if (program?.description.isNullOrEmpty()) View.GONE else View.VISIBLE
        unfade(p)
        p.visibility = View.VISIBLE
        ui.removeCallbacks(fadeInfo)
        ui.postDelayed(fadeInfo, INFO_MS)
    }

    private val guideFile by lazy(LazyThreadSafetyMode.NONE) { File(noBackupFilesDir, "guide.tsv") }
    private var guide = emptyMap<String, List<Program>>() // io thread only
    private var guideRead = -1L // the guide file's time when last read into [guide]
    private val guideFetching = AtomicBoolean(false)

    // Started a while after onStart: the download and its parsing would slow the first tune.
    private val refreshGuide = Runnable {
        if (!TCL) return@Runnable // Sony's own tuner banner has the guide
        val names = channels.map { it.name }
        if (names.isEmpty() || System.currentTimeMillis() - guideFile.lastModified() < GUIDE_MAX_AGE_MS) return@Runnable
        if (!guideFetching.compareAndSet(false, true)) return@Runnable
        val file = guideFile
        Thread({
            try {
                downloadGuide(names, file, System.currentTimeMillis())
            } finally {
                guideFetching.set(false)
            }
        }, "melies-guide").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
        }.start()
    }

    /** The internet guide's programme for [name]; io thread. */
    private fun guideNow(name: String, now: Long): Program? {
        val stamp = guideFile.lastModified()
        if (stamp != guideRead) {
            guide = runCatching { guideFile.useLines { decodeGuide(it) } }.getOrDefault(emptyMap())
            guideRead = stamp
        }
        return guideProgram(guide, name, now)
    }

    // No selection: TvProvider refuses one to apps without full EPG access; the URI filters instead.
    private fun queryProgram(channelId: Long, now: Long): Program? = runCatching {
        val columns = arrayOf(
            Programs.COLUMN_TITLE,
            Programs.COLUMN_START_TIME_UTC_MILLIS,
            Programs.COLUMN_END_TIME_UTC_MILLIS,
            Programs.COLUMN_SHORT_DESCRIPTION,
            Programs.COLUMN_LONG_DESCRIPTION,
            Programs.COLUMN_BROADCAST_GENRE,
            Programs.COLUMN_CANONICAL_GENRE,
            Programs.COLUMN_CONTENT_RATING,
        )
        contentResolver.query(TvContract.buildProgramsUriForChannel(channelId, now, now), columns, null, null, null)
            ?.use { c ->
                if (!c.moveToFirst()) return@use null
                val genre = (c.getString(5)?.takeIf { it.isNotBlank() } ?: c.getString(6))
                    ?.let { Programs.Genres.decode(it).joinToString(", ") } ?: ""
                Program(
                    title = c.getString(0) ?: "",
                    start = c.getLong(1),
                    end = c.getLong(2),
                    description = c.getString(4)?.takeIf { it.isNotBlank() } ?: c.getString(3) ?: "",
                    genre = genre,
                    rating = ratingLabel(c.getString(7)),
                )
            }
    }.getOrNull()

    /** Audio language "(n/total)", sound, resolution and subtitles of what is on, from the tuner's tracks. */
    private fun trackDetails(): List<String> {
        val out = ArrayList<String>(4)
        val audio = tv.getTracks(TvTrackInfo.TYPE_AUDIO).orEmpty()
        val selectedAudio = tv.getSelectedTrack(TvTrackInfo.TYPE_AUDIO)
        val a = audio.indexOfFirst { it.id == selectedAudio }
        if (a >= 0) {
            out += "${trackName(audio[a])} (${a + 1}/${audio.size})"
            out += soundLabel(audio[a].audioChannelCount)
        }
        val video = tv.getTracks(TvTrackInfo.TYPE_VIDEO).orEmpty()
        val v = video.firstOrNull { it.id == tv.getSelectedTrack(TvTrackInfo.TYPE_VIDEO) } ?: video.firstOrNull()
        if (v != null) out += resolutionLabel(v.videoWidth, v.videoHeight)
        if (!tv.getTracks(TvTrackInfo.TYPE_SUBTITLE).isNullOrEmpty()) out += "Subtítulos"
        return out
    }

    private fun trackName(t: TvTrackInfo): String =
        t.language?.takeIf { it.isNotBlank() }?.let { languageName(it, Locale.getDefault()) }
            ?: t.description?.toString()?.takeIf { it.isNotBlank() } ?: "Pista"

    /** The next track of [type]; subtitles also go off after the last one. Says which on the banner. */
    private fun cycleTrack(type: Int, what: String): Boolean {
        val tracks = tv.getTracks(type).orEmpty()
        if (tracks.isEmpty()) {
            say("Sin ${what.lowercase()}")
            return true
        }
        val subtitles = type == TvTrackInfo.TYPE_SUBTITLE
        val i = tracks.indexOfFirst { it.id == tv.getSelectedTrack(type) }
        val next = if (subtitles && i == tracks.lastIndex) -1 else (i + 1) % tracks.size
        if (subtitles) tv.setCaptionEnabled(next >= 0)
        tv.selectTrack(type, tracks.getOrNull(next)?.id)
        say(if (next < 0) "$what: no" else "$what: ${trackName(tracks[next])} (${next + 1}/${tracks.size})")
        return true
    }

    /**
     * Keys TCL's own TV app (com.tcl.tv TVActivity.onKeyDown) handles itself, done the same way: most
     * open one of TCL's settings panels. False: not one of them, Méliès's own handling runs.
     */
    private fun onTclKey(key: Int): Boolean = when (key) {
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
            getSystemService(AudioManager::class.java)?.adjustSuggestedStreamVolume(
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                AudioManager.STREAM_MUSIC,
                AudioManager.FLAG_SHOW_UI,
            )
            true
        }
        // TCL's guide has the real EPG; it lives in TCL's TV app, so closing it lands there and
        // TvKeyService brings Méliès back.
        KeyEvent.KEYCODE_GUIDE, TCL_GUIDE_OLD, TCL_EPG -> runCatching { startActivity(Intent("com.tcl.tv.action.EPG_EU")) }.isSuccess
        KeyEvent.KEYCODE_MENU, TCL_OPTIONS -> tclPanel("Option", flag = true)
        KeyEvent.KEYCODE_ZOOM_IN, KeyEvent.KEYCODE_ZOOM_OUT, TCL_ZOOM -> tclPanel("Zoom")
        // TCL's Subtitle/AudioLanguage panels only reach their page under TCL's own player, so pick
        // the tracks here, as TCL's subtitle dialog does (TvView.selectTrack).
        KeyEvent.KEYCODE_CAPTIONS, TCL_SUBTITLE -> cycleTrack(TvTrackInfo.TYPE_SUBTITLE, "Subtítulos")
        TCL_LANG -> cycleTrack(TvTrackInfo.TYPE_AUDIO, "Audio")
        TCL_SOUND -> tclPanel("Settings", category = "sound")
        KeyEvent.KEYCODE_BOOKMARK, TCL_LIST -> {
            if (channels.isNotEmpty()) openList()
            true
        }
        else -> false
    }

    /** One of TCL's panels (picture, sound, subtitles...), opened as TCL's TV app opens them. */
    private fun tclPanel(type: String, flag: Boolean = false, category: String? = null): Boolean = runCatching {
        val panel = Intent("com.tcl.settings.SHOW_WINDOW")
            .setClassName("com.tcl.settings", "com.tcl.settings.ShowWindowService")
            .putExtra("Type", type)
        if (flag) panel.putExtra("flag", 1)
        if (category != null) panel.putExtra("Catagory", category) // sic: TCL's spelling
        startService(panel)
    }.getOrNull() != null

    private inner class InfoPanel : LinearLayout(this@MainActivity) {
        private val dp = resources.displayMetrics.density
        private fun text(size: Float, color: Int = Color.WHITE) = TextView(context).apply {
            textSize = size
            setTextColor(color)
        }
        val channel = text(24f).apply {
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = (12 * dp).toInt()
        }
        val hour = text(24f, GREY) // grey as the other secondary facts: the programme leads
        val title = text(28f).apply {
            setTypeface(typeface, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val times = text(18f, GREY)
        val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(GREY)
        }
        val timeRow = row(times, progress)
        val details = text(18f, GREY)
        val description = text(18f).apply {
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
        }

        private fun row(start: View, fill: View) = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(start)
            addView(fill, LinearLayout.LayoutParams(0, (6 * dp).toInt(), 1f).apply { marginStart = (16 * dp).toInt() })
        }

        init {
            orientation = VERTICAL
            // Concentric with the logo plate in the top row: its 8 dp corners + this 24 dp padding.
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = 32 * dp }
            val pad = (24 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            val gap = (8 * dp).toInt()
            fun below(v: View) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(channel, LinearLayout.LayoutParams(0, -2, 1f))
                addView(hour)
            })
            below(title)
            below(timeRow)
            below(details)
            below(description)
            visibility = View.GONE
        }
    }

    private val toTuner = HashSet<Int>() // keys whose down went to Sony's tuner: their up goes too
    private var tunerOsdUntil = 0L
    private var teletext = false

    /**
     * Sony: its tuner session draws its own screens (banner with the guide, audio, subtitles, teletext,
     * colour buttons, timeshift) for the keys Sony's TV app passes it, whatever app is the client.
     * While one of them is up, its navigation keys go there too.
     */
    private fun forSonyTuner(key: Int): Boolean = when (key) {
        KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,
        KeyEvent.KEYCODE_TV_TELETEXT, KeyEvent.KEYCODE_TV_DATA_SERVICE, KeyEvent.KEYCODE_TV_AUDIO_DESCRIPTION,
        KeyEvent.KEYCODE_TV_MEDIA_CONTEXT_MENU, KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN,
        KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        KeyEvent.KEYCODE_MEDIA_REWIND -> true
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_BACK, in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
            teletext || SystemClock.uptimeMillis() < tunerOsdUntil
        else -> false
    }

    /** Sends [e] to Sony's tuner session instead of handling it here; its screens need down and up. */
    private fun sendToSonyTuner(e: KeyEvent): Boolean {
        val key = e.keyCode
        when (e.action) {
            KeyEvent.ACTION_DOWN -> {
                if (key !in toTuner && (list?.visibility == View.VISIBLE || !forSonyTuner(key))) return false
                toTuner += key
                if (e.repeatCount == 0) {
                    if (key == KeyEvent.KEYCODE_TV_TELETEXT) teletext = !teletext
                    if (key == KeyEvent.KEYCODE_BACK) teletext = false
                    banner.visibility = View.GONE
                    hideInfo.run()
                }
                tunerOsdUntil = if (key == KeyEvent.KEYCODE_BACK) 0L else SystemClock.uptimeMillis() + TUNER_OSD_MS
            }
            KeyEvent.ACTION_UP -> if (!toTuner.remove(key)) return false
            else -> return false
        }
        tv.dispatchKeyEvent(e)
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (SONY && sendToSonyTuner(event)) return true
        if (list?.visibility == View.VISIBLE && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_LAST_CHANNEL,
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> closeList()
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(key: Int, event: KeyEvent): Boolean {
        if (TCL && list?.visibility != View.VISIBLE && onTclKey(key)) return true
        when (key) {
            // Always our own tune(): Sony's native CH+/CH- locks ~0.9 s later (BENCHMARKS.md, v0.4.0).
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_DPAD_UP -> zap(1, event.repeatCount > 0)
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> zap(-1, event.repeatCount > 0)
            KeyEvent.KEYCODE_LAST_CHANNEL, KeyEvent.KEYCODE_DPAD_LEFT, TCL_LAST_CHANNEL, TCL_LAST_CHANNEL_OLD ->
                if (list?.visibility == View.VISIBLE) closeList() else previousChannel()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (digits.isNotEmpty()) {
                ui.removeCallbacks(commitDigits)
                commitDigits.run()
            } else if (SystemClock.uptimeMillis() - lastAutoDigitAt < AUTO_DIGIT_ENTER_GUARD_MS) {
                // Swallow muscle-memory OK/ENTER pressed right after unambiguous digit auto-commit.
            } else if (channels.isNotEmpty()) {
                openList()
            }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                digits = (digits + (key - KeyEvent.KEYCODE_0)).takeLast(4)
                ui.removeCallbacks(commitDigits)
                val match = indexOfNumber(channels, digits)
                if (match >= 0 && !canExtendNumber(channels, digits)) {
                    lastAutoDigitAt = SystemClock.uptimeMillis()
                    selectChannel(match)
                } else {
                    val preview = channels.getOrNull(match)?.let { "$digits  →  ${it.name}" } ?: digits
                    say(preview, keep = true)
                    ui.postDelayed(commitDigits, DIGIT_WAIT_MS)
                }
            }
            KeyEvent.KEYCODE_INFO -> if (!TCL) return super.onKeyDown(key, event)
            else if (info?.visibility == View.VISIBLE) hideInfo.run() else showInfo()
            // Sony's 123 button: its TV app opens a number pad; here digits already pick the channel.
            KeyEvent.KEYCODE_TV_NUMBER_ENTRY -> if (SONY) say("Escribe el número de canal")
            KeyEvent.KEYCODE_BACK, TCL_EXIT -> if (list?.visibility == View.VISIBLE) {
                closeList()
            } else if (info?.visibility == View.VISIBLE) {
                hideInfo.run()
            } else if (digits.isNotEmpty()) {
                clearDigits()
                if (channels.isNotEmpty()) show() else banner.visibility = View.GONE
            } else if (TCL) {
                previousChannel() // as TCL's TV app: Back never leaves, Home does
            } else {
                return super.onKeyDown(key, event)
            }
            else -> return super.onKeyDown(key, event)
        }
        return true
    }

    override fun onRestart() {
        super.onRestart()
        // Overlap TvInputManager.createSession IPC on another core before onStart/onResume UI work.
        started = true
        tune()
    }

    override fun onStart() {
        super.onStart()
        started = true
        tune()
        if (TCL) ui.postDelayed(refreshGuide, GUIDE_DELAY_MS)
        if (checkSelfPermission(READ_TV_LISTINGS) == PERMISSION_GRANTED) {
            ensureTvObserver()
            if (channelsDirty) revalidateChannels()
        }
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(persistSnapshot)
        flushSnapshot()
    }

    override fun onStop() {
        super.onStop()
        started = false
        sourceCheckUntil = 0L
        cancelPendingTune()
        clearDigits()
        ui.removeCallbacks(deferredBanner)
        ui.removeCallbacks(hideBanner)
        ui.removeCallbacks(sourceCheck)
        ui.removeCallbacks(fadeInfo)
        ui.removeCallbacks(refreshGuide)
        hideInfo.run()
        toTuner.clear()
        teletext = false
        tunerOsdUntil = 0L
        banner.visibility = View.GONE
        tunedId = -1L
        tuningUntil = 0L
        signalLost = false
        tv.reset()
        flushSnapshot()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        if (observerRegistered) {
            runCatching { contentResolver.unregisterContentObserver(tvObserver) }
            observerRegistered = false
        }
        super.onDestroy()
    }
}
