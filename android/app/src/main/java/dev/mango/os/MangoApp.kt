package dev.mango.os

import android.app.Application
import dev.mango.os.core.Prefs
import dev.mango.os.core.Theme
import dev.mango.os.core.Ui
import dev.mango.os.data.AppRepository
import dev.mango.os.data.WeatherRepo
import dev.mango.os.gfx.Backdrop
import dev.mango.os.gfx.IconFactory
import dev.mango.os.lock.LockController

class MangoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        dev.mango.os.gfx.WallpaperArt.resources = resources
        dev.mango.os.gfx.Glyphs.logo = try {
            androidx.core.graphics.PathParser.createPathFromPathData(getString(R.string.logo_path))
        } catch (e: Exception) { null }
        Ui.init(this)
        Theme.update(this)
        AppRepository.init(this)
        dev.mango.os.data.Overrides.init(this) { AppRepository.overridesChanged() }
        IconFactory.init(this)
        WeatherRepo.init()
        LockController.init(this)
        Backdrop.ensure(this)
        dev.mango.os.boot.BootActivity.syncGoBack(this)
    }
}
