package app.fuckclip.hook

import android.app.BroadcastOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.util.Log
import app.fuckclip.core.ModuleConstants
import io.github.libxposed.api.XposedModule
import java.util.concurrent.Executors

/**
 * Short-lived in-memory snapshot of a remembered rule until remote preferences reflect the update.
 *
 * 远程配置完成落盘前用于即时生效的短暂内存规则快照。
 *
 * @property readRule Remembered read permission rule.
 * @property writeRule Remembered write permission rule.
 * @property baseRemoteWhitelist Serialized remote whitelist observed when this rule was remembered.
 */
internal data class RememberedRule(
    val readRule: Int,
    val writeRule: Int,
    val baseRemoteWhitelist: String?,
    val baseRulesRevision: Long
)

/**
 * Dispatches remembered rule updates from system_server to the manager app via ContentProvider with broadcast fallback.
 *
 * 负责将“记住此选择”产生的规则更新从 system_server 优先经 ContentProvider 同步至管理器应用，失败时回退为显式前台广播。
 */
internal class RuleSyncDispatcher(
    private val module: XposedModule,
    private val getSystemContext: () -> Context?
) {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "FuckClipHookRuleSync").apply { isDaemon = true }
    }

    /**
     * Asynchronously persists [readRule] and [writeRule] for [packageName] without blocking the system main thread.
     *
     * 在后台单线程中异步持久化指定 [packageName] 的读写规则，避免阻塞 system_server 主线程。
     *
     * @param packageName Target application package name.
     * @param readRule Updated clipboard read permission rule.
     * @param writeRule Updated clipboard write permission rule.
     */
    fun dispatchRuleUpdate(packageName: String, readRule: Int, writeRule: Int) {
        executor.execute {
            val context = getSystemContext() ?: return@execute
            val token = Binder.clearCallingIdentity()
            try {
                if (syncViaProvider(context, packageName, readRule, writeRule)) {
                    module.log(Log.INFO, TAG, "Persisted rule via provider: $packageName ($readRule/$writeRule)")
                    return@execute
                }
                try {
                    Thread.sleep(PROVIDER_RETRY_DELAY_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                if (syncViaProvider(context, packageName, readRule, writeRule)) {
                    module.log(Log.INFO, TAG, "Persisted rule via provider on retry: $packageName ($readRule/$writeRule)")
                    return@execute
                }
                sendFallbackBroadcast(context, packageName, readRule, writeRule)
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "Failed syncing rule update for $packageName", t)
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
    }

    private fun syncViaProvider(
        context: Context,
        packageName: String,
        readRule: Int,
        writeRule: Int
    ): Boolean {
        return try {
            val uri = Uri.parse("content://${ModuleConstants.RULE_SYNC_AUTHORITY}")
            val extras = Bundle().apply {
                putString("pkg", packageName)
                putInt("readRule", readRule)
                putInt("writeRule", writeRule)
            }
            val result = context.contentResolver.call(
                uri,
                ModuleConstants.METHOD_UPDATE_RULE,
                null,
                extras
            )
            result?.getBoolean(ModuleConstants.EXTRA_PERSISTED, false) == true
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "Rule sync provider call failed for $packageName, falling back to broadcast", t)
            false
        }
    }

    private fun sendFallbackBroadcast(
        context: Context,
        packageName: String,
        readRule: Int,
        writeRule: Int
    ) {
        val intent = Intent(ModuleConstants.ACTION_UPDATE_RULE).apply {
            component = ComponentName(
                ModuleConstants.APPLICATION_ID,
                "app.fuckclip.receiver.HookLogReceiver"
            )
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra("pkg", packageName)
            putExtra("readRule", readRule)
            putExtra("writeRule", writeRule)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val options = BroadcastOptions.makeBasic()
                options.setDeferralPolicy(BroadcastOptions.DEFERRAL_POLICY_NONE)
                val sendWithOptions = Context::class.java.getMethod(
                    "sendBroadcast",
                    Intent::class.java,
                    String::class.java,
                    Bundle::class.java
                )
                sendWithOptions.invoke(context, intent, null, options.toBundle())
                return
            } catch (_: Throwable) {
                // Fall back to standard sendBroadcast below
            }
        }
        context.sendBroadcast(intent)
    }

    private companion object {
        const val TAG = "RuleSyncDispatcher"
        const val PROVIDER_RETRY_DELAY_MS = 250L
    }
}
