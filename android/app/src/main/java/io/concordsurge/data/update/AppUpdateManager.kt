package io.concordsurge.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.concordsurge.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest

private const val CONNECT_TIMEOUT_MS = 15_000
private const val READ_TIMEOUT_MS = 30_000
private const val MAX_REDIRECTS = 6
private const val MAX_TEXT_BYTES = 1024 * 1024
private const val MAX_APK_BYTES = 350L * 1024 * 1024

class AppUpdateManager(
    private val context: Context,
    private val proxyProvider: () -> Proxy? = { null },
) {
    private val appContext = context.applicationContext
    private val userAgent = "ConcordSurge/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})"

    sealed interface CheckResult {
        data class UpToDate(val latest: UpdateReleaseInfo?) : CheckResult
        data class UpdateAvailable(val release: UpdateReleaseInfo) : CheckResult
    }

    sealed interface InstallLaunchResult {
        data object Launched : InstallLaunchResult
        data object PermissionRequired : InstallLaunchResult
        data class Failed(val message: String) : InstallLaunchResult
    }

    suspend fun checkForUpdate(
        config: UpdateConfig,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        currentVersionName: String = BuildConfig.VERSION_NAME,
    ): CheckResult = withContext(Dispatchers.IO) {
        val candidate = when (config.sourceType) {
            UpdateSourceType.GITHUB_RELEASE -> fetchGitHubRelease(config)
            UpdateSourceType.CUSTOM_URL -> fetchCustomManifest(config)
        } ?: return@withContext CheckResult.UpToDate(null)

        if (UpdateParsers.isNewer(candidate, currentVersionCode, currentVersionName)) {
            CheckResult.UpdateAvailable(candidate)
        } else {
            CheckResult.UpToDate(candidate)
        }
    }

    private fun fetchGitHubRelease(config: UpdateConfig): UpdateReleaseInfo? {
        val repo = config.githubRepo.trim().removePrefix("https://github.com/").trim('/')
        require('/' in repo) { "GitHub 仓库格式应为 owner/repo（例如 DaqiGit/concord-surge）" }
        val apiUrl = if (config.includePrerelease) {
            "https://api.github.com/repos/$repo/releases?per_page=10"
        } else {
            "https://api.github.com/repos/$repo/releases/latest"
        }
        val token = config.githubToken.takeIf { it.isNotBlank() }
        val response = try {
            fetchText(
                url = apiUrl,
                accept = "application/vnd.github+json",
                bearerToken = token,
            )
        } catch (e: HttpStatusException) {
            when (e.code) {
                404 -> {
                    if (token == null) {
                        throw IOException("未找到 Release（如果是私有仓库，请在下方填写只读 GitHub Token）")
                    }
                    return null
                }
                401 -> throw IOException("GitHub Token 无效或已过期 (HTTP 401)")
                403 -> throw IOException("GitHub API 访问受限或触发频率限制 (HTTP 403)，可填写 Token 提高额度")
                else -> throw e
            }
        }
        val parsed = UpdateParsers.parseGitHubReleases(response, repo, config.includePrerelease) ?: return null
        var release = parsed.release

        // If the release attaches `latest.json`, enrich versionCode & sha256 from it while keeping
        // the GitHub asset API URL so private repo downloads still work.
        val manifestUrl = if (token != null && parsed.manifestAssetApiUrl != null) {
            parsed.manifestAssetApiUrl
        } else {
            parsed.manifestAssetUrl
        }
        if (manifestUrl != null) {
            runCatching {
                val accept = if (manifestUrl == parsed.manifestAssetApiUrl) "application/octet-stream" else "application/json"
                val manifestRaw = fetchText(manifestUrl, accept = accept, bearerToken = token)
                val fromManifest = UpdateParsers.parseCustomManifest(manifestRaw, manifestUrl, release.sourceLabel)
                release = release.copy(
                    versionName = fromManifest.versionName.ifBlank { release.versionName },
                    versionCode = fromManifest.versionCode ?: release.versionCode,
                    sha256 = fromManifest.sha256 ?: release.sha256,
                    apkSizeBytes = if (release.apkSizeBytes > 0L) release.apkSizeBytes else fromManifest.apkSizeBytes,
                )
            }
        }

        // If SHA-256 is still missing, try fetching the attached SHA256SUMS / *.sha256 asset.
        if (release.sha256 == null) {
            val checksumUrl = if (token != null && parsed.checksumAssetApiUrl != null) {
                parsed.checksumAssetApiUrl
            } else {
                parsed.checksumAssetUrl
            }
            if (checksumUrl != null) {
                runCatching {
                    val accept = if (checksumUrl == parsed.checksumAssetApiUrl) "application/octet-stream" else "text/plain"
                    val checksumRaw = fetchText(checksumUrl, accept = accept, bearerToken = token)
                    val found = UpdateParsers.extractSha256FromText(checksumRaw, release.apkFileName)
                    if (found != null) release = release.copy(sha256 = found)
                }
            }
        }
        return release
    }

    private fun fetchCustomManifest(config: UpdateConfig): UpdateReleaseInfo {
        val url = config.customManifestUrl.trim()
        require(url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            "请先填写有效的自定义更新清单 URL（http:// 或 https://）"
        }
        val token = config.customToken.takeIf { it.isNotBlank() }
        val raw = fetchText(url = url, accept = "application/json", bearerToken = token)
        val parsed = UpdateParsers.parseCustomManifest(raw, url, sourceLabel = "自定义更新源")
        validateCustomManifestApkScheme(url, parsed.apkUrl)
        return parsed
    }

    suspend fun downloadAndVerify(
        release: UpdateReleaseInfo,
        config: UpdateConfig,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
        onVerifying: () -> Unit,
    ): UpdateDownloadState.ReadyToInstall = withContext(Dispatchers.IO) {
        val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
        // Clean stale downloads before starting a fresh one.
        updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

        val safeName = release.apkFileName.replace(Regex("""[^A-Za-z0-9._-]"""), "_").let {
            if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk"
        }
        val partFile = File(updatesDir, "$safeName.part")
        val finalFile = File(updatesDir, safeName)

        val reqPolicy = resolveDownloadRequest(release, config)
        val conn = openFollowingRedirects(
            initialUrl = reqPolicy.url,
            accept = reqPolicy.accept,
            bearerToken = reqPolicy.bearerToken,
            credentialOriginUrl = reqPolicy.credentialOriginUrl,
        )
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val contentLength = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            if (contentLength > MAX_APK_BYTES) {
                throw IOException("安装包体积异常（超过 350 MB）")
            }
            var totalRead = 0L
            var lastReportedAt = 0L
            val buf = ByteArray(32 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        totalRead += n
                        if (totalRead > MAX_APK_BYTES) {
                            throw IOException("安装包体积超出限制")
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastReportedAt >= 80L || (contentLength > 0L && totalRead >= contentLength)) {
                            lastReportedAt = now
                            onProgress(totalRead, contentLength)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(totalRead, if (contentLength > 0L) contentLength else totalRead)
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        } finally {
            conn.disconnect()
        }

        onVerifying()
        val computedSha = digest.digest().joinToString("") { "%02x".format(it) }
        val expectedSha = release.sha256?.lowercase()
        if (expectedSha != null && !expectedSha.equals(computedSha, ignoreCase = true)) {
            runCatching { partFile.delete() }
            throw IOException("SHA-256 校验失败，文件可能已损坏或被篡改，已自动删除。")
        }

        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            runCatching { partFile.delete() }
        }

        val archive = readArchiveInfo(finalFile)
            ?: run {
                runCatching { finalFile.delete() }
                throw IOException("下载的文件不是有效的 Android APK 安装包")
            }
        if (archive.packageName != appContext.packageName) {
            runCatching { finalFile.delete() }
            throw IOException("APK 包名不匹配（期望 ${appContext.packageName}，实际 ${archive.packageName}）")
        }

        val signatureMatches = checkSignatureMatch(archive)
        val apkVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archive.versionCode.toLong()
        }

        UpdateDownloadState.ReadyToInstall(
            release = release,
            filePath = finalFile.absolutePath,
            sha256Computed = computedSha,
            sha256Verified = expectedSha != null,
            signatureMatches = signatureMatches,
            apkVersionName = archive.versionName,
            apkVersionCode = apkVersionCode,
        )
    }

    fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || appContext.packageManager.canRequestPackageInstalls()

    fun buildInstallPermissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun launchInstaller(filePath: String): InstallLaunchResult {
        val file = File(filePath)
        if (!file.exists()) return InstallLaunchResult.Failed("安装包缓存已过期，请重新下载")
        if (!canInstallPackages()) return InstallLaunchResult.PermissionRequired
        return try {
            val uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            appContext.startActivity(intent)
            InstallLaunchResult.Launched
        } catch (t: Throwable) {
            InstallLaunchResult.Failed(t.message ?: "无法调起系统安装器")
        }
    }

    private fun readArchiveInfo(apkFile: File): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(flags.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
            }
        }.getOrNull()
    }

    private fun checkSignatureMatch(archive: PackageInfo): Boolean? {
        val installed = runCatching {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(flags.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, flags)
            }
        }.getOrNull() ?: return null

        val installedCerts = certDigests(installed)
        val archiveCerts = certDigests(archive)
        if (installedCerts.isEmpty() || archiveCerts.isEmpty()) return null
        return installedCerts.any { it in archiveCerts }
    }

    private fun certDigests(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners ?: info.signingInfo?.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()
        return sigs.map { sig ->
            MessageDigest.getInstance("SHA-256")
                .digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun fetchText(url: String, accept: String, bearerToken: String?): String {
        val conn = openFollowingRedirects(url, accept = accept, bearerToken = bearerToken)
        return try {
            val bytes = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_TEXT_BYTES) throw IOException("响应体过大")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            bytes.toString(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Manually follows HTTP redirects so cross-host redirects (such as GitHub API -> signed S3 URL)
     * never leak or forward the `Authorization` header (which S3 rejects with 400).
     * When Concord's loopback proxy is active, tries it first (since this app is excluded from its
     * own VPN TUN) and falls back to a direct connection on transport failure.
     */
    private fun openFollowingRedirects(
        initialUrl: String,
        accept: String,
        bearerToken: String?,
        credentialOriginUrl: String = initialUrl,
    ): HttpURLConnection {
        val proxy = proxyProvider()?.takeIf { it != Proxy.NO_PROXY }
        if (proxy != null) {
            try {
                return openFollowingRedirectsWithProxy(initialUrl, accept, bearerToken, proxy, credentialOriginUrl)
            } catch (err: HttpStatusException) {
                if (err.code != 407 && err.code !in 502..504) throw err
            } catch (_: IOException) {
                // Fall back to direct / system route below.
            }
        }
        return openFollowingRedirectsWithProxy(initialUrl, accept, bearerToken, null, credentialOriginUrl)
    }

    private fun openFollowingRedirectsWithProxy(
        initialUrl: String,
        accept: String,
        bearerToken: String?,
        proxy: Proxy?,
        credentialOriginUrl: String = initialUrl,
    ): HttpURLConnection = openFollowingRedirectsInternal(
        initialUrl = initialUrl,
        accept = accept,
        bearerToken = bearerToken,
        proxy = proxy,
        userAgent = userAgent,
        credentialOriginUrl = credentialOriginUrl,
    )

    class HttpStatusException(val code: Int, detail: String) : IOException("请求失败 (HTTP $code): $detail")

    internal data class DownloadRequestPolicy(
        val url: String,
        val accept: String,
        val bearerToken: String?,
        val credentialOriginUrl: String,
    )

    companion object {
        internal fun validateCustomManifestApkScheme(manifestUrl: String, apkUrl: String) {
            val parsedManifest = URL(manifestUrl)
            val parsedApk = URL(apkUrl)
            val apkScheme = parsedApk.protocol.lowercase()
            if (apkScheme != "http" && apkScheme != "https") {
                throw IOException("不支持的安装包协议: $apkScheme")
            }
            if (parsedManifest.protocol.equals("https", ignoreCase = true) && apkScheme == "http") {
                throw IOException("拒绝从 HTTPS 更新清单下载非加密 HTTP 安装包: ${parsedApk.host}")
            }
        }

        internal fun resolveDownloadRequest(
            release: UpdateReleaseInfo,
            config: UpdateConfig,
        ): DownloadRequestPolicy {
            if (config.sourceType == UpdateSourceType.GITHUB_RELEASE) {
                val token = config.githubToken.takeIf { it.isNotBlank() }
                val useGithubAssetApi = token != null && !release.apkAssetApiUrl.isNullOrBlank()
                val downloadUrl = if (useGithubAssetApi) release.apkAssetApiUrl!! else release.apkUrl
                val accept = if (useGithubAssetApi) "application/octet-stream" else "*/*"
                return DownloadRequestPolicy(
                    url = downloadUrl,
                    accept = accept,
                    bearerToken = token,
                    credentialOriginUrl = downloadUrl,
                )
            }

            val manifestUrl = config.customManifestUrl.trim()
            if (manifestUrl.isBlank()) {
                throw IOException("缺少自定义更新清单来源 URL")
            }
            validateCustomManifestApkScheme(manifestUrl, release.apkUrl)
            val parsedManifest = URL(manifestUrl)
            val parsedApk = URL(release.apkUrl)
            val rawToken = config.customToken.takeIf { it.isNotBlank() }
            val effectiveToken = if (rawToken != null && shouldAttachBearerToken(parsedManifest, parsedApk)) {
                rawToken
            } else {
                null
            }
            return DownloadRequestPolicy(
                url = release.apkUrl,
                accept = "*/*",
                bearerToken = effectiveToken,
                credentialOriginUrl = manifestUrl,
            )
        }
        internal fun effectivePort(url: URL): Int = when {
            url.port > 0 -> url.port
            url.protocol.equals("https", ignoreCase = true) -> 443
            url.protocol.equals("http", ignoreCase = true) -> 80
            else -> -1
        }

        /**
         * Returns true only when [targetUrl] has the exact same scheme, host, and effective port
         * as [initialUrl], preventing Bearer token leakage across cross-host, cross-port, or
         * `https -> http` scheme-downgrade redirects.
         */
        internal fun shouldAttachBearerToken(initialUrl: URL, targetUrl: URL): Boolean {
            if (!initialUrl.protocol.equals(targetUrl.protocol, ignoreCase = true)) return false
            if (!initialUrl.host.equals(targetUrl.host, ignoreCase = true)) return false
            return effectivePort(initialUrl) == effectivePort(targetUrl)
        }

        /**
         * Validates a redirect hop from [fromUrl] to [toUrl]:
         * - Only `http` and `https` schemes are allowed.
         * - Any `https -> http` downgrade (same-host or cross-host) is rejected.
         */
        internal fun validateRedirectHop(fromUrl: URL, toUrl: URL) {
            val fromScheme = fromUrl.protocol.lowercase()
            val toScheme = toUrl.protocol.lowercase()
            if (toScheme != "http" && toScheme != "https") {
                throw IOException("不支持的重定向协议: $toScheme")
            }
            if (fromScheme == "https" && toScheme == "http") {
                throw IOException("拒绝从 HTTPS 降级重定向到非加密 HTTP: ${toUrl.host}")
            }
        }

        internal fun openFollowingRedirectsInternal(
            initialUrl: String,
            accept: String,
            bearerToken: String?,
            proxy: Proxy?,
            userAgent: String,
            credentialOriginUrl: String = initialUrl,
        ): HttpURLConnection {
            var currentUrl = initialUrl
            val parsedInitial = URL(initialUrl)
            val parsedCredentialOrigin = URL(credentialOriginUrl)
            val initialScheme = parsedInitial.protocol.lowercase()
            if (initialScheme != "http" && initialScheme != "https") {
                throw IOException("不支持的协议: $initialScheme")
            }
            if (parsedCredentialOrigin.protocol.equals("https", ignoreCase = true) && initialScheme == "http") {
                throw IOException("拒绝从 HTTPS 更新来源降级请求非加密 HTTP: ${parsedInitial.host}")
            }
            var previousUrl = parsedInitial
            for (hop in 0..MAX_REDIRECTS) {
                val parsedUrl = URL(currentUrl)
                if (hop > 0) {
                    validateRedirectHop(previousUrl, parsedUrl)
                }
                val rawConn = if (proxy != null && !isLoopbackHostStatic(parsedUrl.host)) {
                    parsedUrl.openConnection(proxy)
                } else {
                    parsedUrl.openConnection()
                }
                val conn = (rawConn as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", accept)
                    if (bearerToken != null && shouldAttachBearerToken(parsedCredentialOrigin, parsedUrl)) {
                        setRequestProperty("Authorization", "Bearer $bearerToken")
                    }
                }
                val code = conn.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) throw HttpStatusException(code, "重定向响应缺少 Location")
                    val nextUrlStr = UpdateParsers.resolveUrl(currentUrl, location)
                    val nextUrl = URL(nextUrlStr)
                    validateRedirectHop(parsedUrl, nextUrl)
                    previousUrl = parsedUrl
                    currentUrl = nextUrlStr
                    continue
                }
                if (code !in 200..299) {
                    val detail = runCatching { conn.errorStream?.bufferedReader()?.readText()?.take(200) }.getOrNull()
                    conn.disconnect()
                    throw HttpStatusException(code, detail ?: "HTTP $code")
                }
                return conn
            }
            throw IOException("重定向次数过多")
        }

        private fun isLoopbackHostStatic(host: String?): Boolean {
            val h = host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
            return h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1" || h == "127.0.0.1" || h.startsWith("127.")
        }
    }
}
