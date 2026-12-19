package app.fuckclip.data

import android.content.SharedPreferences
import app.fuckclip.core.PrefKeys
import app.fuckclip.core.model.WhitelistRule
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying WhitelistStore persistence, pending-queue merge, and monotonic revision bumps.
 *
 * 验证 WhitelistStore 在冷启动待同步队列合并、防旧列表覆写、以及单调修订号递增方面的单元测试。
 */
class WhitelistStorePersistenceTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun coldStartPendingRuleMergesWithExistingRemoteRulesAndClearsLocalPending() {
        val localPrefs = InMemorySharedPreferences()
        val remotePrefs = InMemorySharedPreferences().apply {
            edit().putString(
                PrefKeys.KEY_WHITELIST,
                json.encodeToString(
                    listOf(
                        WhitelistRule("com.existing.app", WhitelistRule.RULE_ALLOW, WhitelistRule.RULE_DENY, 100L)
                    )
                )
            ).commit()
        }

        var remoteReady = false
        val store = WhitelistStore({ localPrefs }, { if (remoteReady) remotePrefs else null }, json)
        store.loadInitial(localPrefs)

        // Write before XposedService binds: must queue locally and return false.
        val persistedImmediately = store.setPackageRule(
            "com.zhihu.android",
            WhitelistRule.RULE_DENY,
            WhitelistRule.RULE_REQUEST
        )
        assertFalse(persistedImmediately)
        assertTrue(store.hasPendingUpdates())

        // Service binds and syncs: must keep existing remote rule and merge the pending rule.
        remoteReady = true
        assertTrue(store.sync(remotePrefs))
        assertFalse(store.hasPendingUpdates())
        assertFalse(localPrefs.contains("pending_rule_updates"))

        val merged = json.decodeFromString<List<WhitelistRule>>(
            remotePrefs.getString(PrefKeys.KEY_WHITELIST, "[]")!!
        )
        assertEquals(2, merged.size)
        assertTrue(merged.any { it.packageName == "com.existing.app" && it.readRule == WhitelistRule.RULE_ALLOW })
        assertTrue(merged.any { it.packageName == "com.zhihu.android" && it.readRule == WhitelistRule.RULE_DENY })
        assertTrue(remotePrefs.getLong(PrefKeys.KEY_RULES_REVISION, 0L) > 0L)
    }

    @Test
    fun resetAndModifyAlwaysAdvanceRevisionEvenForAbsentPackage() {
        val localPrefs = InMemorySharedPreferences()
        val remotePrefs = InMemorySharedPreferences()
        val store = WhitelistStore({ localPrefs }, { remotePrefs }, json)
        assertTrue(store.sync(remotePrefs))

        assertTrue(store.setPackageRule("com.alpha", WhitelistRule.RULE_ALLOW, WhitelistRule.RULE_REQUEST))
        val rev1 = remotePrefs.getLong(PrefKeys.KEY_RULES_REVISION, 0L)
        assertTrue(rev1 > 0L)

        // Reset existing rule -> removes entry and bumps revision.
        store.removePackageRule("com.alpha")
        val rev2 = remotePrefs.getLong(PrefKeys.KEY_RULES_REVISION, 0L)
        assertTrue(rev2 > rev1)

        // Reset package not present in stored list -> must still bump revision to evict stale hook cache.
        store.removePackageRule("com.not.in.list")
        val rev3 = remotePrefs.getLong(PrefKeys.KEY_RULES_REVISION, 0L)
        assertTrue(rev3 > rev2)
    }

    @Test
    fun rulesSurviveStoreRecreationFromRemotePreferences() {
        val localPrefs1 = InMemorySharedPreferences()
        val remotePrefs = InMemorySharedPreferences()
        val store1 = WhitelistStore({ localPrefs1 }, { remotePrefs }, json)
        store1.sync(remotePrefs)
        store1.setPackageRule("com.example.one", WhitelistRule.RULE_ALLOW, WhitelistRule.RULE_DENY)
        store1.setPackageRule("com.example.two", WhitelistRule.RULE_DENY, WhitelistRule.RULE_ALLOW)

        // Simulate app/device restart with fresh local prefs and fresh store instance.
        val localPrefs2 = InMemorySharedPreferences()
        val store2 = WhitelistStore({ localPrefs2 }, { remotePrefs }, json)
        store2.loadInitial(localPrefs2)
        assertTrue(store2.sync(remotePrefs))

        val one = store2.getPackageRule("com.example.one")
        val two = store2.getPackageRule("com.example.two")
        assertEquals(WhitelistRule.RULE_ALLOW, one.readRule)
        assertEquals(WhitelistRule.RULE_DENY, one.writeRule)
        assertEquals(WhitelistRule.RULE_DENY, two.readRule)
        assertEquals(WhitelistRule.RULE_ALLOW, two.writeRule)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = InMemoryEditor(data)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class InMemoryEditor(private val target: LinkedHashMap<String, Any?>) : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) staged[key] = value
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) staged[key] = values?.toSet()
        }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) staged[key] = value
        }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) staged[key] = value
        }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) staged[key] = value
        }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) staged[key] = value
        }
        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) staged[key] = null
        }
        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            if (clearAll) target.clear()
            for ((k, v) in staged) {
                if (v == null) target.remove(k) else target[k] = v
            }
            staged.clear()
            clearAll = false
        }
    }
}
