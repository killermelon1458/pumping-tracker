package app.pumping.sync.transport.qual

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.io.File

/**
 * Lab-only (experiment build): when USB test control has created no_backup/qualification/show-when-locked
 * (run-as), every screen of this app may show over the lock screen, so the real interface can be driven on a lab
 * phone with a secure lock. The marker cannot be created without ADB, so owner phones never get this behaviour.
 * Registered through a non-exported provider so no shared activity changes.
 */
class LabLockScreen : ContentProvider() {
    override fun onCreate(): Boolean {
        val app = context?.applicationContext as? Application ?: return true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) = apply(activity)
            override fun onActivityResumed(activity: Activity) = apply(activity)
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        return true
    }

    private fun apply(activity: Activity) {
        if (Build.VERSION.SDK_INT < 27) return
        val on = File(activity.noBackupFilesDir, "qualification/show-when-locked").exists()
        activity.setShowWhenLocked(on)
        activity.setTurnScreenOn(on)
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
