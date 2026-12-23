<div align="center">

# FuckClip 个人修复版

**拦截应用偷读、乱写剪贴板的 Android Xposed 模块（规则持久化修复分支）**  
*A maintained fork of FuckClip that fixes lost remembered rules and makes rule changes apply right away*

[![Fork Base](https://img.shields.io/badge/基于上游-Cail--Gainey%2FFuckClip-181717?logo=github)](https://github.com/Cail-Gainey/FuckClip)
[![Version](https://img.shields.io/badge/版本-1.0.1--fork1-0A7EA4)](app/build.gradle.kts)
[![Android](https://img.shields.io/badge/Android-10%20--%2016-3DDC84)](https://developer.android.com)
[![LibXposed](https://img.shields.io/badge/LibXposed-API%20102-purple)](https://github.com/libxposed)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[这个分支改了什么](#这个分支改了什么) · [和原版的区别](#和原版的区别) · [安装与覆盖升级](#安装与激活) · [自行编译](#自行编译) · [English](#english)

</div>

---

<span id="简体中文"></span>

**FuckClip** 是一个基于 LibXposed（API 102）的 Android 剪贴板权限管理模块。哪个应用想读或写剪贴板，系统都会先弹窗问你同意不同意，支持原生 Android、小米澎湃 OS / MIUI、OPPO ColorOS、Vivo OriginOS 和三星系统。

这个分支基于上游 [Cail-Gainey/FuckClip](https://github.com/Cail-Gainey/FuckClip) 维护，专门解决原版日常用起来最让人头疼的几个毛病：**在澎湃 OS 这类爱冻结后台的系统上，弹窗点了「记住此选择」过会儿或重启手机就失效；进软件里改规则、点「恢复默认」不马上起作用；以及手滑点错之后要在应用列表里找半天。**

本分支在整合社区 [PR #1](https://github.com/Cail-Gainey/FuckClip/pull/1)（感谢 [@finall1008](https://github.com/finall1008)）的基础上，补修了真机冷启动测试中复现的几个并发和缓存问题，核心修复也已回馈给上游 [PR #2](https://github.com/Cail-Gainey/FuckClip/pull/2)。

---

## 这个分支改了什么

### 1. 点了「记住此选择」，重启或冻后台也不会忘
原版主要靠广播通知管理端保存规则。在小米澎湃 OS、墓碑后台等管得严的系统上，FuckClip 退到后台一被冻结或强杀，广播就可能收不到，刚记住的规则重启就没了。  
这个分支改为由系统直接把模块拉起来同步保存，第一次没写进去会自动重试，再不行才走前台广播兜底；就算刚开机还没完全启动好，也会先记在本地队列里，连上框架后自动补写进去。

### 2. 修好冷启动撞车，不会报错，也不会把旧规则弄丢
实测发现，模块被杀掉后台后头一次触发「记住此选择」，可能会同时撞上两件事：一是程序刚启动还没初始化完就收到写入请求，直接报错失败；二是刚连上框架还没把旧列表读回来，就把新规则写上去，反而把之前配好的白名单盖没了。  
这个分支把启动顺序和合并时机都理顺了，强杀后台后再点「记住」，既不会报错，也不会覆盖你原本设好的规则。

### 3. 在软件里改规则或点「恢复默认」，当场生效
原版里如果某条规则没成功存盘、只留在系统内存里，你打开 FuckClip 把它改成别的权限或者点「恢复默认」，弹窗那边有时还认着旧的，得等甚至得重启。  
这个分支每次保存、导入或重置都会刷新版本号，系统侧会立刻丢弃旧缓存，改完马上见效，不用重启手机。

### 4. 手滑点错「记住」，打开软件第一条就能改回来
弹窗跳出来时很容易手快点错，以前得进规则页慢慢翻或者输名字搜。  
现在应用规则页会自动把**最近刚改过、刚记住的应用排在最顶部**，手滑点错后切回软件，第一行就能直接改回来或恢复默认。

### 5. 适配 Android 16，可直接覆盖原版升级
* 编译环境已升级到 Android 16（`compileSdk 36`），在小米 17 Pro（HyperOS 3 / Android 16 / Vector API 102）上反复强杀后台连续测试通过。
* 包名和签名与上游原版完全一致，版本号高于原版 `1.0.1`，**直接覆盖安装即可，不用卸载，以前的规则和记录全都在**。以后上游合并了修复并发布新版本，也可以直接原地升回官方版。

<details>
<summary>给开发者看的：具体技术改动与验证记录</summary>

1. **融合 PR #1 并加固落盘链路**：通过 `RuleSyncProvider`（仅校验放行 `SYSTEM_UID` 与自身 UID，未授权调用直接抛 `SecurityException`）唤醒被冻结的管理端同步写入远程配置；`RuleSyncDispatcher` 首次失败延迟 250 ms 重试一次，再失败回退显式前台广播（Android 14+ 附带 `BroadcastOptions.DEFERRAL_POLICY_NONE`），`HookLogReceiver` 经 `goAsync()` 等待最多 6 秒完成落盘；冷启动未就绪时由 `WhitelistStore` 暂存至 `pending_rule_updates` 合并提交。
2. **修复冷启动 Koin 半初始化竞态**：`FuckClipApp.ensureKoinStarted()` 不再以 `GlobalContext.getOrNull() != null` 作为快路径判断，改为独立 `@Volatile koinReady` 标志，确保 `startKoin { ... modules(appModule) }` 完整执行完后才放行 Binder 线程调用，消除实机冷启动偶发的 `No definition found` 异常。
3. **修复 `onServiceBind` 覆写旧规则竞态**：`SettingsRepository.onServiceBind()` 先完成 `syncPreferences(service)` 远程白名单合并，再在 `remoteSyncLock` 内原子设置 `xposedService` 与 `remoteSynced`，`getRemotePreferencesOrNull()` 强校验 `remoteSynced`。
4. **单调递增 `rules_revision` 强失效缓存**：新增 `PrefKeys.KEY_RULES_REVISION`，每次保存、导入、重置（含重置未入表包名）同步 `commit()` 推进修订号；`ClipboardHook` 与 `ClipboardPromptManager` 同时校验 `rawWhitelist` 与 `rules_revision`。
5. **最近修改置顶**：`WhitelistViewModel` 按 `isConfigured -> addedAt desc -> searchIndex` 排序。
6. **测试与真机验收**：新增 [`WhitelistStorePersistenceTest`](app/src/test/kotlin/app/fuckclip/data/WhitelistStorePersistenceTest.kt)；Xiaomi 17 Pro（HyperOS 3 / Android 16 / Vector LibXposed API 102）上验证 shell UID 2000 访问 Provider 稳定触发 `SecurityException`，连续 3 轮 `am force-stop` + `UID 1000` 写入/重置全部返回 `persisted=true`，`JavaBinder` 零报错，既有规则零丢失、本地无待同步残留；`tools/check_translations.py`、单元测试与 `assembleRelease` 全部通过。

</details>

---

## 和原版的区别

| 场景 | 原版 `v1.0.1` | 本修复版 `1.0.1-fork1` |
| --- | --- | --- |
| 后台被冻结时点「记住此选择」 | 容易丢规则，重启后重新弹窗 | 直接唤醒写入并带重试兜底，重启仍在 |
| 强杀后台后首次点「记住」 | 偶发冷启动报错，或覆盖旧白名单 | 启动与合并顺序加锁保护，不报错、不丢旧规则 |
| 在软件里改权限 / 点「恢复默认」 | 有时不马上生效 | 当场生效，不用重启框架 |
| 弹窗手滑点错想反悔 | 要在列表里翻或搜索 | 刚点过的应用自动排在第一行 |
| 从原版升级 | — | 同包名同签名，直接覆盖安装，保留全部数据 |

> **说明**：软件内的「检查更新」仍指向原版 [Cail-Gainey/FuckClip](https://github.com/Cail-Gainey/FuckClip) 的 Releases，等上游合并 [PR #2](https://github.com/Cail-Gainey/FuckClip/pull/2) 发新版后可直接升回官方版。  
> 仓库分支：`fix/persistent-rules` 是完整个人维护分支；`fix/cold-start-rule-persistence` 是提给上游 PR #2 的精简代码分支。

---

## 原版已有功能（全部保留）

* **读写分开管**：读取和写入剪贴板互不干扰，每个应用都可以单独设为「每次询问」「允许」或「拒绝」。被拒绝的应用只能读到空内容。
* **防毒瘤应用疯狂弹窗**：内置拒绝冷却（默认 5 秒）、允许后的短时放行窗口（默认 2 秒）以及高频读取限流，遇到拒一次就死循环猛读的流氓应用也不会卡死屏幕。
* **隐私记录与静默预览**：记录哪个应用在什么时间读/写了什么内容，支持点开看全文和重新复制，预览时不会触发系统自带的“已粘贴”提示气泡。
* **动态取色与多语言**：支持 Android 12+ 壁纸取色、浅色 / 深色 / AMOLED 纯黑模式和 5 套预设配色；支持简体中文、繁体中文和英文，系统弹出的授权框也会跟着软件主题和语言走。

---

## 安装与激活

1. 设备已 Root，并安装了支持 **LibXposed API 102** 的框架（如新版 LSPosed / JingMatrix Vector）。
2. 安装本分支构建的 `FuckClip-1.0.1-fork1-*.apk`（一般手机选 `arm64-v8a` 即可）。
   * **原版用户直接覆盖安装就行**，不需要卸载，旧规则和记录都会保留。
   * 如果用电脑 ADB 安装，建议加上参数：`adb install -r --no-incremental <apk>`，避免部分 Android 14–16 环境下增量安装导致模块不加载。
3. 在 LSPosed / Vector 管理器中启用 **FuckClip**，作用域勾选 **系统框架（System Framework / `android`）**。
4. 重启手机（或软重启系统框架）即可生效。

---

## 自行编译

需要 JDK 17 和 Android SDK（API 36），在项目根目录运行：

```bash
# 检查多语言词条是否齐全
python3 tools/check_translations.py

# 运行单元测试
./gradlew testDebugUnitTest

# 打包正式版 APK（会自动用仓库自带的 release.jks 签名）
./gradlew assembleRelease
```

打包好的 APK 在 `app/build/outputs/apk/release/` 目录下。

---

## 相关文档与致谢

更多原版使用说明与排查见 `docs/` 目录：[更新日志](docs/CHANGELOG.md) · [常见问题](docs/FAQ.md) · [架构设计](docs/ARCHITECTURE.md) · [贡献指南](docs/CONTRIBUTING.md) · [安全策略](docs/SECURITY.md)。

本项目遵循 [MIT License](LICENSE) 开源，感谢：
* 原版作者：[ablist97 (nlifew)](https://github.com/nlifew)
* 重构维护者：[Cail-Gainey](https://github.com/Cail-Gainey)（[Cail-Gainey/FuckClip](https://github.com/Cail-Gainey/FuckClip)）
* PR #1 贡献者：[finall1008](https://github.com/finall1008)（[PR #1](https://github.com/Cail-Gainey/FuckClip/pull/1)）
* 依赖项目：[LibXposed](https://github.com/libxposed)、[MaterialKolor](https://github.com/jordond/MaterialKolor)、[Koin](https://insert-koin.io/)

---

<span id="english"></span>

## FuckClip (Rule-Persistence Fork)

**FuckClip** is a modern Android Xposed module (LibXposed API 102) that asks for your permission before apps read or write your clipboard. It works across AOSP, Xiaomi HyperOS / MIUI, OPPO ColorOS, Vivo OriginOS, and Samsung devices.

This personal fork of [Cail-Gainey/FuckClip](https://github.com/Cail-Gainey/FuckClip) focuses on fixing the most annoying day-to-day bugs on ROMs with aggressive background freezing (such as HyperOS): **remembered choices disappearing after freezes or reboots, in-app edits not taking effect right away, and hunting through the app list after a misclick.**

It builds on community [PR #1](https://github.com/Cail-Gainey/FuckClip/pull/1) (by [@finall1008](https://github.com/finall1008)) and fixes additional cold-start race and cache issues found during on-device stress testing. The core patches have also been submitted upstream in [PR #2](https://github.com/Cail-Gainey/FuckClip/pull/2).

### What's Improved in This Fork

1. **Remembered rules actually stick**: Instead of relying only on plain broadcasts that get dropped when the app is frozen in the background, the system wakes the manager app directly to save your rule right away, retries automatically if the first attempt fails, and falls back to a foreground broadcast if needed.
2. **No cold-start crashes or wiped lists**: Fixes two timing bugs right after a force-stop or boot so saving a new rule won't fail mid-startup or overwrite your existing saved rules.
3. **In-app edits and resets work immediately**: Changing an app's permission or hitting "Reset to default" inside FuckClip clears the old in-memory rule right away—no reboot required.
4. **Undo misclicks in one tap**: The rule list now pins the most recently updated apps to the very top, so if you tap "Remember this choice" by mistake, that app is waiting on row #1.
5. **Drop-in upgrade & Android 16 ready**: Uses the same package ID (`io.github.cail_gainey.fuckclip`) and signing key as upstream with a higher version (`1.0.1-fork1`, `versionCode 10002`), so you can install right over upstream `v1.0.1` without losing data—and move back to official releases once PR #2 is merged. Built against `compileSdk 36` and verified on Xiaomi 17 Pro (HyperOS 3 / Android 16 / Vector API 102).

<details>
<summary>Technical details & verification</summary>

- **Persistence path**: Integrates `RuleSyncProvider` (restricted to `SYSTEM_UID` and self UID; rejects unauthorized callers with `SecurityException`), adds a 250 ms retry in `RuleSyncDispatcher` before falling back to an explicit foreground broadcast (`DEFERRAL_POLICY_NONE` on Android 14+), extends remote-bind wait to 6 s via `goAsync()`, and queues offline writes in `pending_rule_updates` until `XposedService` binds.
- **Cold-start race fixes**: Guards `FuckClipApp.ensureKoinStarted()` with `@Volatile koinReady` so Binder calls never see half-initialized Koin; delays publishing `xposedService` in `SettingsRepository.onServiceBind()` until `syncPreferences()` finishes merging remote rules.
- **Immediate cache invalidation**: Adds monotonic `PrefKeys.KEY_RULES_REVISION` committed synchronously on every save, import, or reset (including packages not yet in the list), checked alongside `rawWhitelist` in `ClipboardHook` and `ClipboardPromptManager`.
- **Recent-first sorting**: Sorts `WhitelistViewModel` by `isConfigured -> addedAt desc -> searchIndex`.
- **Verification**: Added `WhitelistStorePersistenceTest`; verified on Xiaomi 17 Pro (HyperOS 3 / Android 16 / Vector API 102) across 3 consecutive `am force-stop` + `UID 1000` write/reset cycles (`persisted=true`, zero `JavaBinder` errors, existing rules intact) plus `SecurityException` enforcement against shell UID 2000.

</details>

### Upstream Features Included
- Separate **Read / Write** policies per app (*Ask*, *Allow*, *Deny*).
- **Rogue App Limiter** (deny cooldown, grant burst window, and rapid-read throttling) to stop aggressive apps from spamming prompts.
- **Audit Log** with silent clipboard previews (no Android "pasted" toast) and one-click copy.
- **Material You Theme** with Monet wallpaper colors, AMOLED black, and themed system prompt dialogs in English, Simplified Chinese, and Traditional Chinese.

### Quick Install
1. Install the built `FuckClip-1.0.1-fork1-*.apk` (install directly over upstream `v1.0.1` to keep all rules and logs).
2. Enable **FuckClip** in LSPosed / Vector and select **System Framework (`android`)** in scope.
3. Reboot (or soft-reboot the framework).

### License & Credits
[MIT License](LICENSE). Original work by [ablist97 (nlifew)](https://github.com/nlifew), modern rewrite by [Cail-Gainey](https://github.com/Cail-Gainey), and PR #1 groundwork by [finall1008](https://github.com/finall1008).
