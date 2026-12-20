// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import android.accessibilityservice.AccessibilityService
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * The remote's TV button opens Méliès instead of the brand's live TV app, and on TCL, closing the
 * guide Méliès opened (it lives in TCL's TV app) brings Méliès back. Reads key codes and the package
 * and class of window changes only, never screen content. Enabled in Accessibility settings.
 */
class TvKeyService : AccessibilityService() {
    private var foreground: String? = null
    private var guide = GUIDE_NONE

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        foreground = pkg
        if (!TCL || guide == GUIDE_NONE) return
        guide = guideStep(guide, pkg, e.className)
        if (guide == GUIDE_CLOSED) {
            guide = GUIDE_NONE
            openMelies()
        }
    }

    override fun onKeyEvent(e: KeyEvent): Boolean {
        // In Méliès, TCL's TV button is the guide button it is in TCL's TV app: Méliès opens the guide.
        if (TCL && isTclGuideKey(e.keyCode) && foreground == packageName) {
            if (e.action == KeyEvent.ACTION_UP) guide = GUIDE_ASKED
            return false
        }
        if (!opensMelies(e.keyCode)) return false
        if (e.action == KeyEvent.ACTION_UP) openMelies()
        return true
    }

    override fun onInterrupt() {}

    // Turning the service off in Settings unbinds it first; a force-stop kills the process with no
    // callback. So "wanted" stays true only when the user did not switch it off themselves.
    override fun onServiceConnected() {
        connected = true
        remember(this, wanted = true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        connected = false
        remember(this, wanted = false)
        return super.onUnbind(intent)
    }

    private fun openMelies() = startActivity(
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    companion object {
        @Volatile var connected = false // the system has this service bound

        private fun prefs(c: Context) = c.getSharedPreferences("key_service", Context.MODE_PRIVATE)

        // commit, not apply: after an unbind the process may be killed straight away.
        private fun remember(c: Context, wanted: Boolean) { prefs(c).edit().putBoolean("wanted", wanted).commit() }

        /**
         * A force-stop of Méliès takes this service off the enabled list, or leaves it listed and never
         * bound again: the TV button stops opening Méliès. Called a few seconds after Méliès opens, this
         * puts it back if the user had it on. Off the list first: a listed, unbound service stays unbound.
         * Blocks for a second: call it on a thread of its own.
         * Needs WRITE_SECURE_SETTINGS, which only adb can grant (scripts/install.sh); without it, nothing.
         */
        fun restore(c: Context) {
            if (connected || !prefs(c).getBoolean("wanted", false)) return
            if (c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return
            val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            val others = withoutPackage(Settings.Secure.getString(c.contentResolver, key), c.packageName)
            val ours = "${c.packageName}/${TvKeyService::class.java.name}"
            Settings.Secure.putString(c.contentResolver, key, others)
            Thread.sleep(1000) // written back at once, the system saw no change and left it unbound
            // Read again: a service switched on or off during that second must not be undone.
            val now = withoutPackage(Settings.Secure.getString(c.contentResolver, key), c.packageName)
            Settings.Secure.putString(c.contentResolver, key, if (now.isEmpty()) ours else "$now:$ours")
            Settings.Secure.putInt(c.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }

        /** The enabled list ("pkg/cls:pkg/.cls:...") without [pkg]'s services. */
        fun withoutPackage(enabled: String?, pkg: String) =
            enabled.orEmpty().split(':').filter { it.isNotEmpty() && !it.startsWith("$pkg/") }.joinToString(":")

        // TCL remotes send their own code for the TV button (scan code 365); Sony sends KEYCODE_TV.
        const val TCL_TV_KEY = 4001
        fun opensMelies(keyCode: Int) = keyCode == KeyEvent.KEYCODE_TV || TCL && keyCode == TCL_TV_KEY

        // TCL's TV app opens its guide with these; so does Méliès on TCL.
        fun isTclGuideKey(keyCode: Int) = keyCode == TCL_TV_KEY || keyCode == KeyEvent.KEYCODE_GUIDE
        const val TCL_LIVE_TV = "com.tcl.tv"
        const val MELIES_TV = "com.melies.tv"
        const val GUIDE_NONE = 0
        const val GUIDE_ASKED = 1 // Méliès asked for TCL's guide
        const val GUIDE_SHOWN = 2
        const val GUIDE_CLOSED = 3 // TCL's own player is back: time to bring Méliès back

        /**
         * Next guide state after a window of [pkg]/[cls] appeared. Seen on the C06: opening sends
         * TVActivity (its task comes forward), then the guide; closing sends no TVActivity (it stayed
         * behind the guide), only TCL's info bar.
         */
        fun guideStep(state: Int, pkg: String, cls: CharSequence?): Int {
            if (pkg != TCL_LIVE_TV) return if (pkg == MELIES_TV && state == GUIDE_ASKED) state else GUIDE_NONE
            val name = cls?.toString().orEmpty()
            return when {
                name.startsWith("com.tcl.dtv.manage.") -> GUIDE_SHOWN // the guide, its details and schedules
                state == GUIDE_SHOWN && (name == "com.tcl.tv.TVActivity" || name.startsWith("com.tcl.infoBar.")) -> GUIDE_CLOSED
                else -> state
            }
        }
    }
}
