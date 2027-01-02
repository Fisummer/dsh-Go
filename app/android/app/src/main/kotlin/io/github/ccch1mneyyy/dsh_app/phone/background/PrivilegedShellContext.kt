package io.github.ccch1mneyyy.dsh_app.phone.background

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Process

/**
 * Matches Mika's ShellContext: system services must see the package associated with the
 * process UID. ActivityThread.systemMain() otherwise returns a context whose package is
 * "android", even when app_process itself is running as shell (UID 2000).
 *
 * Do not impersonate shell from an ordinary app or root process.
 */
internal class PrivilegedShellContext private constructor(base: Context) : ContextWrapper(base) {
    override fun getPackageName(): String = SHELL_PACKAGE
    override fun getOpPackageName(): String = SHELL_PACKAGE
    override fun getApplicationContext(): Context = this

    @SuppressLint("NewApi")
    override fun getAttributionSource(): AttributionSource {
        check(Build.VERSION.SDK_INT >= 31)
        return AttributionSource.Builder(Process.myUid())
            .setPackageName(SHELL_PACKAGE)
            .build()
    }

    companion object {
        const val SHELL_UID = 2000
        const val SHELL_PACKAGE = "com.android.shell"

        fun wrapIfShell(context: Context): Context =
            if (Process.myUid() == SHELL_UID) PrivilegedShellContext(context) else context
    }
}
