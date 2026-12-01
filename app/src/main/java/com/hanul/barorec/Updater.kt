package com.hanul.barorec

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * GitHub Releases에서 새 버전을 확인하고, APK를 PackageInstaller 세션에 미리 받아 둔다.
 * 설치는 사용자가 한 번 확인해야 한다 (Android 정책).
 *
 * 배포 방법: versionCode와 versionName(주.부.수, 예: 1.21.0)을 올려 빌드하고,
 * 같은 서명 키로 서명한 APK를 태그 `v<versionName>` 릴리스에 첨부한다. 저장소는 공개 상태여야 한다.
 */
object Updater {

    /** 릴리스를 확인할 GitHub 저장소 (owner/repo). */
    const val REPOSITORY = "hanul2752/BaroRec"
    private const val AUTO_INTERVAL_MS = 6L * 60 * 60 * 1000
    private const val PREFS = "updater"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_AUTO = "auto_update"

    data class Release(
        val version: String,
        val notes: String,
        val apkUrl: String,
        val apkSize: Long,
        val pageUrl: String,
    )

    sealed class State {
        object Idle : State()
        object Checking : State()
        object UpToDate : State()
        data class Available(val release: Release) : State()
        data class Downloading(val release: Release, val progress: Int) : State()
        data class Ready(val release: Release, val sessionId: Int) : State()
        object Installing : State()
        data class Failed(val message: String, val release: Release?) : State()
    }

    @Volatile var state: State = State.Idle
        private set
    private var installingRelease: Release? = null

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val listeners = LinkedHashSet<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun set(newState: State) {
        state = newState
        main.post { listeners.toList().forEach { it() } }
    }

    fun currentVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"

    fun isAutoEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true)

    fun setAutoEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO, enabled).apply()
    }

    val hasUpdate: Boolean
        get() = when (state) {
            is State.Available, is State.Downloading, is State.Ready -> true
            is State.Failed -> (state as State.Failed).release != null
            else -> false
        }

    /** 앱 시작 시 호출. 자동 업데이트가 켜져 있고 마지막 확인 후 6시간이 지났으면 확인 후 다운로드한다. */
    fun autoCheck(context: Context) {
        if (!isAutoEnabled(context)) return
        if (state !is State.Idle && state !is State.UpToDate && state !is State.Failed) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0L) < AUTO_INTERVAL_MS) return
        check(context, download = true)
    }

    /** 새 버전을 확인한다. [download]가 true면 찾은 즉시 받아 둔다. */
    fun check(context: Context, download: Boolean) {
        if (state is State.Checking || state is State.Downloading || state is State.Installing) return
        val app = context.applicationContext
        val current = currentVersion(app)
        set(State.Checking)
        executor.execute {
            try {
                cleanupSessions(app)
                val release = fetchLatest()
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                if (release == null || compareVersions(release.version, current) <= 0) {
                    set(State.UpToDate)
                } else {
                    set(State.Available(release))
                    if (download) downloadBlocking(app, release)
                }
            } catch (e: Exception) {
                set(State.Failed(app.getString(R.string.update_err_check), null))
            }
        }
    }

    fun download(context: Context) {
        val release = when (val s = state) {
            is State.Available -> s.release
            is State.Failed -> s.release
            else -> null
        } ?: return
        val app = context.applicationContext
        executor.execute { downloadBlocking(app, release) }
    }

    /** 받아 둔 APK 설치를 시작한다. 시스템 설치 확인 화면이 뜬다. */
    fun install(context: Context) {
        val ready = state as? State.Ready ?: return
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        try {
            val session = installer.openSession(ready.sessionId)
            val intent = Intent(app, InstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(app, ready.sessionId, intent, flags)
            installingRelease = ready.release
            set(State.Installing)
            session.commit(pending.intentSender)
            session.close()
        } catch (e: Exception) {
            set(State.Failed(app.getString(R.string.update_err_install), ready.release))
        }
    }

    /** 설치 결과 처리 (InstallReceiver에서 호출). */
    internal fun onInstallFailed(context: Context) {
        set(State.Failed(context.getString(R.string.update_err_install), installingRelease))
    }

    /** 설치 확인 화면에서 취소하면 세션이 사라지므로 다시 받을 수 있는 상태로 돌린다. */
    internal fun onInstallCancelled() {
        val release = installingRelease
        set(if (release != null) State.Available(release) else State.Idle)
    }

    private fun downloadBlocking(app: Context, release: Release) {
        val installer = app.packageManager.packageInstaller
        var sessionId = -1
        try {
            set(State.Downloading(release, 0))
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                if (release.apkSize > 0) setSize(release.apkSize)
                if (Build.VERSION.SDK_INT >= 31) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            sessionId = installer.createSession(params)
            val conn = open(release.apkUrl)
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, if (total > 0) total else -1).use { out ->
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        var written = 0L
                        var lastProgress = -1
                        while (input.read(buffer).also { read = it } >= 0) {
                            out.write(buffer, 0, read)
                            written += read
                            if (total > 0) {
                                val p = (written * 100 / total).toInt()
                                if (p != lastProgress) {
                                    lastProgress = p
                                    set(State.Downloading(release, p))
                                }
                            }
                        }
                        if (total > 0 && written != total) throw IllegalStateException("size mismatch")
                    }
                    session.fsync(out)
                }
            }
            conn.disconnect()
            set(State.Ready(release, sessionId))
        } catch (e: Exception) {
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            set(State.Failed(app.getString(R.string.update_err_download), release))
        }
    }

    /** 이전에 받다 만 세션을 정리한다. */
    private fun cleanupSessions(app: Context) {
        val installer = app.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
    }

    private class HttpStatusException(val code: Int) : Exception("HTTP $code")

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "BaroRec-Android")
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw HttpStatusException(code)
        }
        return conn
    }

    /** 최신 릴리스. 아직 배포된 릴리스가 없으면(404) null = 최신 버전으로 본다. */
    private fun fetchLatest(): Release? {
        val conn = try {
            open("https://api.github.com/repos/$REPOSITORY/releases/latest")
        } catch (e: HttpStatusException) {
            if (e.code == 404) return null
            throw e
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        return parseRelease(text)
    }

    /** GitHub 릴리스 JSON에서 버전, 노트, APK 주소를 읽는다. APK가 없으면 null. */
    fun parseRelease(text: String): Release? {
        val json = JSONObject(text)
        val tag = json.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val assets = json.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                return Release(
                    version = tag.removePrefix("v").removePrefix("V"),
                    notes = json.optString("body").trim(),
                    apkUrl = a.getString("browser_download_url"),
                    apkSize = a.optLong("size", -1L),
                    pageUrl = json.optString("html_url"),
                )
            }
        }
        return null
    }

    /**
     * 버전 비교. a > b면 양수.
     * 기본은 주.부.수(1.21.0)를 점으로 나눈 숫자로 차례로 비교한다 (1.21.0 > 1.20 > 1.2.0).
     * 점이 하나인 예전 버전끼리(1.20 등)는 소수로 비교한다.
     */
    fun compareVersions(a: String, b: String): Int {
        val decimal = Regex("""^\d+(\.\d+)?$""")
        if (decimal.matches(a) && decimal.matches(b)) {
            return java.math.BigDecimal(a).compareTo(java.math.BigDecimal(b))
        }
        fun parts(v: String) = v.split('.', '-', '+').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }
}
