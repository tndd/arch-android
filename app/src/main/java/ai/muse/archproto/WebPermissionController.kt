package ai.muse.archproto

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.widget.TextView

/** 複数のランタイム権限要求が連続しても先行コールバックを潰さず順次処理するキュー。 */
internal class RuntimePermissionQueue(
    private val isGranted: (String) -> Boolean,
    private val launchSystemRequest: (Array<String>) -> Unit
) {
    private data class Request(
        val permissions: List<String>,
        val onResult: (Boolean) -> Unit
    )

    private val queue = ArrayDeque<Request>()
    private var inFlight: Request? = null

    fun enqueue(permissions: Array<String>, onResult: (Boolean) -> Unit) {
        val distinct = permissions.distinct()
        if (inFlight == null && distinct.all(isGranted)) {
            onResult(true)
            return
        }
        queue.addLast(Request(distinct, onResult))
        drainNext()
    }

    fun onSystemResult(allGranted: Boolean) {
        val active = inFlight ?: return
        inFlight = null
        active.onResult(allGranted)
        drainNext()
    }

    private fun drainNext() {
        while (inFlight == null && queue.isNotEmpty()) {
            val next = queue.removeFirst()
            val missing = next.permissions.filter { !isGranted(it) }
            if (missing.isEmpty()) {
                next.onResult(true)
            } else {
                inFlight = next
                launchSystemRequest(missing.toTypedArray())
            }
        }
    }
}

/** サイトと Android の権限要求を仲介する。 */
internal class WebPermissionController(private val activity: MainActivity) {
    private val runtimePermissionQueue = RuntimePermissionQueue(
        isGranted = { activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
        launchSystemRequest = { activity.requestPermissions(it, MainActivity.RUNTIME_PERMISSION_REQ_CODE) }
    )

    fun requestRuntimePermissions(permissions: Array<String>, onResult: (granted: Boolean) -> Unit) {
        runtimePermissionQueue.enqueue(permissions, onResult)
    }

    fun onSystemResult(allGranted: Boolean) = runtimePermissionQueue.onSystemResult(allGranted)

    fun handleWebPermissionRequest(request: PermissionRequest) {
        with(activity) {
            val originHost = request.origin?.host?.takeIf { it.isNotBlank() }
                ?: request.origin?.toString()
                ?: "このサイト"
            val resources = request.resources ?: emptyArray()
            val neededAndroidPerms = mutableListOf<String>()
            val permKeys = mutableListOf<String>()
            val labels = mutableListOf<String>()
            for (res in resources) {
                when (res) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                        neededAndroidPerms += Manifest.permission.CAMERA
                        permKeys += SITE_PERM_CAMERA
                        labels += "カメラ"
                    }
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                        neededAndroidPerms += Manifest.permission.RECORD_AUDIO
                        permKeys += SITE_PERM_MICROPHONE
                        labels += "マイク"
                    }
                    PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> {
                        labels += "保護されたメディア"
                    }
                }
            }
            if (labels.isEmpty()) {
                request.deny()
                return
            }
            if (permKeys.isNotEmpty()) {
                val savedStates = permKeys.map { state.getSitePermission(originHost, it) }
                if (savedStates.all { it == true }) {
                    if (neededAndroidPerms.isEmpty()) {
                        try { request.grant(resources) } catch (_: Exception) {}
                    } else {
                        requestRuntimePermissions(neededAndroidPerms.distinct().toTypedArray()) { granted ->
                            try { if (granted) request.grant(resources) else request.deny() } catch (_: Exception) {}
                        }
                    }
                    return
                }
                if (savedStates.any { it == false }) {
                    try { request.deny() } catch (_: Exception) {}
                    return
                }
            }
            val msg = TextView(this).apply {
                text = "「$originHost」が ${labels.distinct().joinToString("・")} へのアクセスを要求しています。"
                textSize = 14.5f
                setTextColor(muted)
            }
            showDarkDialog(
                title = "サイトの権限要求",
                body = msg,
                positiveLabel = "許可",
                negativeLabel = "拒否",
                onNegative = {
                    permKeys.forEach { state.setSitePermission(originHost, it, false) }
                    saveState()
                    try { request.deny() } catch (_: Exception) {}
                },
                onDismiss = {
                    // 背景タップ・戻る・PiP 時は今回限り拒否とし、永続拒否は保存しない。
                    try { request.deny() } catch (_: Exception) {}
                },
                onPositive = {
                    permKeys.forEach { state.setSitePermission(originHost, it, true) }
                    saveState()
                    if (neededAndroidPerms.isEmpty()) {
                        try { request.grant(resources) } catch (_: Exception) {}
                    } else {
                        requestRuntimePermissions(neededAndroidPerms.distinct().toTypedArray()) { granted ->
                            try {
                                if (granted) request.grant(resources) else request.deny()
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            )
        }
    }

    fun handleGeolocationPermissionRequest(
        origin: String,
        callback: GeolocationPermissions.Callback
    ) {
        with(activity) {
            val host = Uri.parse(origin).host?.takeIf { it.isNotBlank() } ?: origin
            fun hasAnyLocationPermission(): Boolean =
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

            fun grantLocationWithRuntimeCheck() {
                if (hasAnyLocationPermission()) {
                    callback.invoke(origin, true, true)
                    return
                }
                requestRuntimePermissions(
                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                ) { granted ->
                    val allowed = granted || hasAnyLocationPermission()
                    // Android 側の拒否を記憶させると、後で権限を許可してもサイトで使えなくなる。
                    callback.invoke(origin, allowed, allowed)
                }
            }

            when (state.getSitePermission(host, SITE_PERM_LOCATION)) {
                true -> {
                    grantLocationWithRuntimeCheck()
                    return
                }
                false -> {
                    callback.invoke(origin, false, false)
                    return
                }
                null -> Unit
            }
            val msg = TextView(this).apply {
                text = "「$host」が現在地の利用を要求しています。"
                textSize = 14.5f
                setTextColor(muted)
            }
            showDarkDialog(
                title = "位置情報の要求",
                body = msg,
                positiveLabel = "許可",
                negativeLabel = "拒否",
                onNegative = {
                    state.setSitePermission(host, SITE_PERM_LOCATION, false)
                    saveState()
                    callback.invoke(origin, false, false)
                },
                onDismiss = {
                    callback.invoke(origin, false, false)
                },
                onPositive = {
                    state.setSitePermission(host, SITE_PERM_LOCATION, true)
                    saveState()
                    grantLocationWithRuntimeCheck()
                }
            )
        }
    }
}
