package app.cccompare.android

import android.app.Application
import android.content.Context

class CcCompareApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** The process's dependency container, from any Context. */
val Context.appContainer: AppContainer
    get() = (applicationContext as CcCompareApplication).container
