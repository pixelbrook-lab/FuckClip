package app.fuckclip

import android.app.Application
import android.content.Context
import app.fuckclip.di.appModule
import app.fuckclip.i18n.AppLanguage
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

/**
 * Main application class initializing dependency injection and localization configuration.
 *
 * 初始化依赖注入与本地化配置的主 Application 类。
 */
class FuckClipApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.localizedContext(base))
    }

    override fun onCreate() {
        super.onCreate()
        ensureKoinStarted(this)
    }

    companion object {
        private val koinInitLock = Any()

        @Volatile
        private var koinReady = false

        /**
         * Ensures Koin is fully initialized with all modules before returning, preventing races
         * when a ContentProvider call on a Binder thread overlaps with Application.onCreate.
         *
         * 确保 Koin 及其全部模块注册完毕后才返回，避免冷启动时 Binder 线程上的
         * ContentProvider 调用与主线程 Application.onCreate 竞态读到半初始化容器。
         */
        fun ensureKoinStarted(context: Context) {
            if (koinReady) return
            synchronized(koinInitLock) {
                if (koinReady) return
                if (GlobalContext.getOrNull() == null) {
                    startKoin {
                        androidLogger()
                        androidContext(context.applicationContext ?: context)
                        modules(appModule)
                    }
                }
                koinReady = true
            }
        }
    }
}
