// Integration reference only. Production URLs replaced with reserved example domains.
package io.nekohasekai.sfa.qingning

import android.content.pm.PackageManager
import android.os.Build
import io.nekohasekai.sfa.Application
import io.nekohasekai.sfa.BuildConfig
import io.nekohasekai.sfa.update.UpdateInfo
import io.nekohasekai.sfa.update.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

object LinkUpdates {
    private const val DIRECT = "https://updates.example.org/downloads/"
    private const val TUNNEL = "https://fallback.example.org/downloads/"
    private val lock = Mutex()
    private val cache get() = File(Application.application.cacheDir, "link-updates").apply { mkdirs() }
    private fun routes(name: String): Array<String> {
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,180}")))
        return arrayOf(DIRECT + name, TUNNEL + name)
    }
    private fun hash(value: String): String = value.also { require(it.matches(Regex("[a-f0-9]{64}"))) }
    private fun size(value: Long): Long = value.also { require(it in 1..536870912L) }
    private fun manifest(): JSONObject {
        val file = File.createTempFile("manifest-", ".json", cache)
        try {
            UpdateTransport.fetch(routes("latest.json"), file, 262144, null, { false }, { _, _ -> })
            return JSONObject(file.readText()).also {
                require(it.getInt("schema") == 1)
                require(it.getString("packageName") == BuildConfig.APPLICATION_ID)
            }
        } finally { file.delete() }
    }
    fun check(): UpdateInfo? {
        val data = manifest()
        if (data.getInt("versionCode") <= BuildConfig.VERSION_CODE) return null
        val arch = if (Build.SUPPORTED_ABIS.contains("arm64-v8a")) "arm64-v8a" else "x86_64"
        val apk = data.getJSONObject("packages").getJSONObject(arch)
        val url = routes(apk.getString("fileName"))[0]
        hash(apk.getString("sha256")); hash(data.getString("signerSha256"))
        return UpdateInfo(data.getInt("versionCode"), data.getString("versionName"), url,
            "https://www.example.org/releases/", data.optString("notes"), false, size(apk.getLong("bytes")),
            apk.getString("sha256"), data.getString("signerSha256"), apk.optJSONObject("delta")?.toString())
    }
    @Suppress("DEPRECATION")
    private fun verifyIdentity(file: File, info: UpdateInfo) {
        val context = Application.application
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags))
        val installed = pm.getPackageInfo(context.packageName, flags)
        require(archive.packageName == context.packageName)
        val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        require(code == info.versionCode.toLong() && code > BuildConfig.VERSION_CODE)
        fun certificates(p: android.content.pm.PackageInfo): Set<String> {
            val signatures = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures
            return requireNotNull(signatures).map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
            }.toSet()
        }
        val signers = certificates(archive)
        require(signers.isNotEmpty() && signers == certificates(installed) && signers == setOf(info.signerSha256))
    }
    suspend fun download(url: String): File = withContext(Dispatchers.IO) {
        lock.withLock {
            val info = requireNotNull(UpdateState.updateInfo.value) { "请重新检查更新" }
            require(info.downloadUrl == url && url.startsWith(DIRECT))
            hash(info.sha256); hash(info.signerSha256); size(info.fileSize)
            val name = url.removePrefix(DIRECT)
            val context = currentCoroutineContext()
            val target = File(cache, info.sha256 + ".apk")
            val partial = File(cache, info.sha256 + ".part")
            val patch = File(cache, info.sha256 + ".qnd")
            try {
                if (!ApkDelta.valid(target, info.fileSize, info.sha256)) {
                    target.delete(); partial.delete()
                    val base = File(Application.application.applicationInfo.sourceDir)
                    val split = Application.application.applicationInfo.splitSourceDirs
                    val delta = runCatching { info.deltaJson?.let(::JSONObject) }.getOrNull()
                    if (delta != null && split.isNullOrEmpty()) {
                        try {
                            require(delta.getString("format") == "qnd1")
                            require(delta.getInt("baseVersionCode") == BuildConfig.VERSION_CODE)
                            require(delta.getString("targetSha256") == info.sha256)
                            require(ApkDelta.valid(base, size(delta.getLong("baseBytes")), hash(delta.getString("baseSha256"))))
                            val patchSize = size(delta.getLong("bytes"))
                            require(patchSize < info.fileSize * 0.8)
                            UpdateState.downloadStage.value = "正在下载增量更新"
                            UpdateTransport.fetch(routes(delta.getString("fileName")), patch, patchSize,
                                hash(delta.getString("sha256")), { !context.isActive }, { done, total ->
                                    UpdateState.downloadProgress.value = done.toFloat() / total
                                })
                            context.ensureActive()
                            UpdateState.downloadStage.value = "正在合成并校验更新"
                            UpdateState.downloadProgress.value = null
                            ApkDelta.apply(base, patch, partial, info.fileSize, info.sha256) { !context.isActive }
                        } catch (e: Exception) {
                            context.ensureActive() // Cancellation must never trigger a full download.
                            partial.delete()
                        } finally { patch.delete() }
                    }
                    if (!ApkDelta.valid(partial, info.fileSize, info.sha256)) {
                        UpdateState.downloadStage.value = "正在下载完整更新"
                        UpdateTransport.fetch(routes(name), partial, info.fileSize, info.sha256,
                            { !context.isActive }, { done, total -> UpdateState.downloadProgress.value = done.toFloat() / total })
                    }
                    context.ensureActive()
                    verifyIdentity(partial, info)
                    check(partial.renameTo(target))
                }
                context.ensureActive()
                verifyIdentity(target, info)
                UpdateState.saveApkPath(target)
                target
            } finally {
                partial.delete(); patch.delete(); UpdateState.downloadStage.value = ""
            }
        }
    }
}
