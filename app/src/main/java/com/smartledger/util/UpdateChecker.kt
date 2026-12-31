package com.smartledger.util

import android.content.Context

/** 本地加固版只读取已安装的版本，保留旧调用方的离线接口。 */
@Suppress("UNUSED_PARAMETER")
object UpdateChecker {
    data class UpdateInfo(
        val versionName: String,      // e.g. "v1.0.3"
        val releaseNotes: String,     // 发布说明
        val apkUrl: String?,          // APK 下载链接（如果有）
        val htmlUrl: String           // Release 页面链接
    )

    sealed class CheckResult {
        data class HasUpdate(val info: UpdateInfo) : CheckResult()
        data class UpToDate(val currentVersion: String, val latestTag: String) : CheckResult()
        data class Failed(val message: String) : CheckResult()
    }

    sealed class DownloadResult {
        data class Failed(val message: String) : DownloadResult()
    }

    /** 当前安装版本展示文案，如 "v1.0.10" */
    fun currentVersionLabel(context: Context): String {
        val name = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: Exception) {
            null
        } ?: "0.0.0"
        return if (name.startsWith("v")) name else "v$name"
    }

    suspend fun checkForUpdate(context: Context): UpdateInfo? = null

    suspend fun checkUpdate(context: Context): CheckResult {
        val current = currentVersionLabel(context)
        return CheckResult.UpToDate(current, current)
    }

    suspend fun downloadApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (Int) -> Unit = {}
    ): DownloadResult = DownloadResult.Failed("本地定制版已禁用联网更新")

    internal const val FAR_BEHIND_PATCHES = 5

    /**
     * 当前版本是否明显落后。大版本或次版本更低时算落后很多；
     * 只差一两个修订号（例如 1.0.37 对 1.0.38）不算。
     */
    internal fun isFarBehind(currentLabel: String, latestLabel: String): Boolean {
        val current = versionParts(currentLabel)
        val latest = versionParts(latestLabel)
        if (latest[0] != current[0] || latest[1] != current[1]) {
            return latest[0] > current[0] || (latest[0] == current[0] && latest[1] > current[1])
        }
        return latest[2] - current[2] >= FAR_BEHIND_PATCHES
    }

    private fun versionParts(label: String): List<Int> {
        val core = label.removePrefix("v").substringBefore("-")
        val parts = core.split(".").map { it.toIntOrNull() ?: 0 }
        return List(3) { parts.getOrElse(it) { 0 } }
    }
}
