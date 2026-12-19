package app.fuckclip.data

import android.content.SharedPreferences
import app.fuckclip.core.PrefKeys
import app.fuckclip.core.model.WhitelistBackup
import app.fuckclip.core.model.WhitelistRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Manages whitelist rules persistence, queries, toggling, and backup import/export.
 *
 * 负责白名单放行规则的持久化、检索、状态切换以及备份导入导出的数据存储管理类。
 */
internal class WhitelistStore(
    private val getLocalPreferences: () -> SharedPreferences,
    private val getRemotePreferences: () -> SharedPreferences?,
    private val json: Json
) {
    private val lock = Any()
    private val pendingRuleUpdates = LinkedHashMap<String, WhitelistRule>()
    private val _whitelist = MutableStateFlow<List<WhitelistRule>>(emptyList())

    /**
     * Observable stream of configured whitelist rules.
     *
     * 已配置的白名单规则列表可观察流。
     */
    val whitelist: StateFlow<List<WhitelistRule>> = _whitelist.asStateFlow()

    /**
     * Loads initial whitelist and any unflushed pending rule updates from local preferences.
     *
     * 从本地偏好配置中加载初始白名单规则以及尚未冲刷到远程配置的待同步更新。
     */
    fun loadInitial(prefs: SharedPreferences) {
        synchronized(lock) {
            loadPendingFromLocalLocked(prefs)

            val rawWhitelist = prefs.getString(PrefKeys.KEY_WHITELIST, null)
            val baseRules = decodeRules(rawWhitelist).filterNot { isDefaultRule(it.readRule, it.writeRule) }
            val merged = applyPendingUpdates(baseRules, pendingRuleUpdates)
            _whitelist.value = merged
        }
    }

    /**
     * Synchronizes whitelist state with remote preferences, merging any pending updates received before service bind.
     *
     * 与远程偏好配置同步白名单状态，合并在服务绑定前收到的待同步规则更新。
     */
    fun sync(remotePrefs: SharedPreferences): Boolean {
        synchronized(lock) {
            val localPrefs = getLocalPreferences()
            loadPendingFromLocalLocked(localPrefs)

            val remoteWhitelist = remotePrefs.getString(PrefKeys.KEY_WHITELIST, null)
            val decodedRemote = decodeRules(remoteWhitelist)
            val normalizedRemote = decodedRemote.filterNot { isDefaultRule(it.readRule, it.writeRule) }

            val hasPending = pendingRuleUpdates.isNotEmpty()
            val merged = if (hasPending) {
                applyPendingUpdates(normalizedRemote, pendingRuleUpdates)
            } else if (remoteWhitelist.isNullOrBlank() && _whitelist.value.isNotEmpty()) {
                _whitelist.value.filterNot { isDefaultRule(it.readRule, it.writeRule) }
            } else {
                normalizedRemote
            }

            _whitelist.value = merged

            val needsRemoteWrite = hasPending ||
                (normalizedRemote.size != decodedRemote.size) ||
                (remoteWhitelist.isNullOrBlank() && merged.isNotEmpty())

            if (needsRemoteWrite) {
                val committed = writeWhitelistToPrefs(remotePrefs, merged, syncCommit = true)
                if (!committed) {
                    return false
                }
            }

            if (hasPending) {
                pendingRuleUpdates.clear()
                clearLocalPendingLocked(localPrefs)
            }
            if (localPrefs !== remotePrefs && localPrefs.contains(PrefKeys.KEY_WHITELIST)) {
                localPrefs.edit().remove(PrefKeys.KEY_WHITELIST).apply()
            }
            return true
        }
    }

    /**
     * Returns whether there are rule updates queued locally awaiting remote synchronization.
     *
     * 返回当前是否仍有缓存在本地、等待写入远程配置的规则更新。
     */
    fun hasPendingUpdates(): Boolean = synchronized(lock) {
        pendingRuleUpdates.isNotEmpty()
    }

    /**
     * Updates or creates permission rules for [packageName], returning true if persisted directly to remote preferences.
     *
     * 更新或创建指定 [packageName] 的权限规则；若已直接写入远程配置返回 true，若暂存待同步返回 false。
     */
    fun setPackageRule(
        packageName: String,
        readRule: Int,
        writeRule: Int,
        syncCommit: Boolean = true
    ): Boolean {
        synchronized(lock) {
            val updatedList = updateListWithRule(_whitelist.value, packageName, readRule, writeRule)
            _whitelist.value = updatedList

            val remotePrefs = getRemotePreferences()
            if (remotePrefs != null) {
                val written = writeWhitelistToPrefs(remotePrefs, updatedList, syncCommit)
                if (written) {
                    if (pendingRuleUpdates.remove(packageName) != null) {
                        savePendingToLocalLocked(getLocalPreferences())
                    }
                    return true
                }
            }

            val pendingRule = WhitelistRule(
                packageName = packageName,
                readRule = readRule,
                writeRule = writeRule
            )
            pendingRuleUpdates[packageName] = pendingRule
            savePendingToLocalLocked(getLocalPreferences())
            return false
        }
    }

    /**
     * Retrieves the permission rule configured for the specified [packageName].
     *
     * 获取指定 [packageName] 的配置权限规则，若未配置则返回默认询问规则。
     */
    fun getPackageRule(packageName: String): WhitelistRule {
        return _whitelist.value.firstOrNull { it.packageName == packageName }
            ?: WhitelistRule(
                packageName = packageName,
                readRule = WhitelistRule.RULE_REQUEST,
                writeRule = WhitelistRule.RULE_REQUEST
            )
    }

    /**
     * Removes any configured rule for [packageName], resetting it to default request state.
     *
     * 移除 [packageName] 的已配置规则，将其重置为默认询问状态。
     */
    fun removePackageRule(packageName: String) {
        setPackageRule(packageName, WhitelistRule.RULE_REQUEST, WhitelistRule.RULE_REQUEST)
    }

    /**
     * Toggles whether the specified [packageName] is allowed to read clipboard.
     *
     * 切换指定 [packageName] 的读取放行权限。
     */
    fun togglePackage(packageName: String) {
        val existing = getPackageRule(packageName)
        if (existing.readRule == WhitelistRule.RULE_ALLOW) {
            setPackageRule(packageName, WhitelistRule.RULE_REQUEST, WhitelistRule.RULE_REQUEST)
        } else {
            setPackageRule(packageName, WhitelistRule.RULE_ALLOW, existing.writeRule)
        }
    }

    /**
     * Checks whether the specified [packageName] is currently allowed to read clipboard.
     *
     * 检查指定的 [packageName] 当前是否被允许读取剪贴板。
     */
    fun isPackageWhitelisted(packageName: String): Boolean {
        return _whitelist.value.any { it.packageName == packageName && it.readRule == WhitelistRule.RULE_ALLOW }
    }

    /**
     * Exports all configured whitelist rules into a formatted JSON string.
     *
     * 将所有已配置的白名单规则导出为格式化 JSON 字符串。
     */
    fun exportWhitelist(): String {
        val backup = WhitelistBackup(
            version = WhitelistBackup.CURRENT_VERSION,
            rules = _whitelist.value
        )
        return backup.toJson()
    }

    /**
     * Imports whitelist rules from the given [jsonString], returning the number of imported rules.
     *
     * 从指定的 [jsonString] 导入白名单规则，并返回成功导入的规则数量。
     */
    fun importWhitelist(jsonString: String): Result<Int> {
        return runCatching {
            require(jsonString.length <= MAX_BACKUP_CHARS) {
                "Backup exceeds the supported size of $MAX_BACKUP_CHARS characters"
            }
            val backup = WhitelistBackup.fromJson(jsonString)
            val imported = backup.rules.filterNot { isDefaultRule(it.readRule, it.writeRule) }
            synchronized(lock) {
                val merged = (_whitelist.value + imported).distinctBy { it.packageName }
                _whitelist.value = merged
                val remotePrefs = getRemotePreferences()
                if (remotePrefs != null) {
                    writeWhitelistToPrefs(remotePrefs, merged, syncCommit = true)
                } else {
                    for (rule in imported) {
                        pendingRuleUpdates.putIfAbsent(rule.packageName, rule)
                    }
                    savePendingToLocalLocked(getLocalPreferences())
                }
            }
            imported.size
        }
    }

    /**
     * Whether a rule pair carries no explicit user decision and therefore means the default state.
     *
     * 判断一组读写规则是否未包含任何用户决策，即等同于默认状态。
     */
    private fun isDefaultRule(readRule: Int, writeRule: Int): Boolean =
        readRule == WhitelistRule.RULE_REQUEST && writeRule == WhitelistRule.RULE_REQUEST

    private fun decodeRules(raw: String?): List<WhitelistRule> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString<List<WhitelistRule>>(raw)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun updateListWithRule(
        source: List<WhitelistRule>,
        packageName: String,
        readRule: Int,
        writeRule: Int
    ): List<WhitelistRule> {
        val current = source.toMutableList()
        val index = current.indexOfFirst { it.packageName == packageName }
        if (isDefaultRule(readRule, writeRule)) {
            if (index >= 0) {
                current.removeAt(index)
            }
            return current
        }
        val newRule = WhitelistRule(packageName = packageName, readRule = readRule, writeRule = writeRule)
        if (index >= 0) {
            current[index] = newRule
        } else {
            current.add(newRule)
        }
        return current
    }

    private fun applyPendingUpdates(
        base: List<WhitelistRule>,
        pending: Map<String, WhitelistRule>
    ): List<WhitelistRule> {
        if (pending.isEmpty()) return base
        var result = base
        for ((pkg, rule) in pending) {
            result = updateListWithRule(result, pkg, rule.readRule, rule.writeRule)
        }
        return result
    }

    private fun writeWhitelistToPrefs(
        prefs: SharedPreferences,
        rules: List<WhitelistRule>,
        syncCommit: Boolean
    ): Boolean {
        val prevRevision = prefs.getLong(PrefKeys.KEY_RULES_REVISION, 0L)
        val nextRevision = maxOf(prevRevision + 1L, System.currentTimeMillis())
        val editor = prefs.edit()
            .putString(PrefKeys.KEY_WHITELIST, json.encodeToString(rules))
            .putLong(PrefKeys.KEY_RULES_REVISION, nextRevision)
        return if (syncCommit) {
            editor.commit()
        } else {
            editor.apply()
            true
        }
    }

    private fun loadPendingFromLocalLocked(localPrefs: SharedPreferences) {
        val rawPending = localPrefs.getString(KEY_PENDING_RULE_UPDATES, null) ?: return
        val decoded = decodeRules(rawPending)
        for (rule in decoded) {
            pendingRuleUpdates.putIfAbsent(rule.packageName, rule)
        }
    }

    private fun savePendingToLocalLocked(localPrefs: SharedPreferences) {
        if (pendingRuleUpdates.isEmpty()) {
            clearLocalPendingLocked(localPrefs)
            return
        }
        localPrefs.edit()
            .putString(KEY_PENDING_RULE_UPDATES, json.encodeToString(pendingRuleUpdates.values.toList()))
            .commit()
    }

    private fun clearLocalPendingLocked(localPrefs: SharedPreferences) {
        if (localPrefs.contains(KEY_PENDING_RULE_UPDATES)) {
            localPrefs.edit().remove(KEY_PENDING_RULE_UPDATES).commit()
        }
    }

    private companion object {
        const val KEY_PENDING_RULE_UPDATES = "pending_rule_updates"
    }
}
