package app.krewd

import android.app.Application
import app.krewd.push.AlertCenter
import app.krewd.push.PushProvider

/** Holds the one [KrewdViewModel] for the whole process, so its connection outlives any screen. */
class KrewdApplication : Application() {
    val krewd: KrewdViewModel by lazy { KrewdViewModel(this) }

    override fun onCreate() {
        super.onCreate()
        AlertCenter.channels(this)
        LiveService.channel(this)
        AlertCenter.restore(this)
        // Push starts with the process: a push can be what started it (the google flavor; nothing in plain).
        PushProvider.init(this)
    }

    /** Away from the screen (or memory is short): let go of what can be loaded again, so Android keeps Krewd longer. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) krewd.trimMemory(level)
    }
}
