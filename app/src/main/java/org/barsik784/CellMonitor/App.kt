package org.barsik784.CellMonitor

import android.app.Application
import org.mapsforge.map.android.graphics.AndroidGraphicFactory

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Strings.ctx = this
        AndroidGraphicFactory.createInstance(this)
        Prefs.init(this)
        Edits.init(this)
        Anchors.init(this)
        SeenStore.init(this)
        UnknownStore.init(this)
        BleStore.init(this)
        WifiStore.init(this)
        BleLog.init(this)
        WifiLog.init(this)
        Stats.init(this)
    }
}
