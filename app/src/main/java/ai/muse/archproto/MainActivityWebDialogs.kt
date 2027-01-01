package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.http.SslError
import android.text.InputType
import android.view.Gravity
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

// ---- Custom JS dialogs, SSL & HTTP warning sheets, non-polluting error overlay ----

private fun jsDialogHostTitle(url: String?, fallback: String): String {
    val host = try { url?.let { Uri.parse(it).host }?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }
    return host ?: fallback
}

internal fun MainActivity.showJsAlertDialog(url: String?, message: String?, result: JsResult) {
    val body = TextView(this).apply {
        text = message.orEmpty()
        textSize = 14.5f
        setTextColor(textMain)
    }
    showDarkDialog(
        title = jsDialogHostTitle(url, "ページからのメッセージ"),
        body = body,
        positiveLabel = "OK",
        negativeLabel = null,
        onDismiss = {
            result.cancel()
        },
        onPositive = {
            result.confirm()
        }
    )
}

internal fun MainActivity.showJsConfirmDialog(url: String?, message: String?, result: JsResult) {
    val body = TextView(this).apply {
        text = message.orEmpty()
        textSize = 14.5f
        setTextColor(textMain)
    }
    val cancel = { result.cancel() }
    showDarkDialog(
        title = jsDialogHostTitle(url, "確認"),
        body = body,
        positiveLabel = "OK",
        negativeLabel = "キャンセル",
        onNegative = cancel,
        onDismiss = cancel,
        onPositive = {
            result.confirm()
        }
    )
}

internal fun MainActivity.showJsPromptDialog(
    url: String?,
    message: String?,
    defaultValue: String?,
    result: JsPromptResult
) {
    val input = darkDialogInput("", defaultValue.orEmpty())
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        if (!message.isNullOrBlank()) {
            addView(TextView(this@showJsPromptDialog).apply {
                text = message
                textSize = 14f
                setTextColor(muted)
                setPadding(0, 0, 0, dp(10))
            })
        }
        addView(input)
    }
    val cancel = { result.cancel() }
    showDarkDialog(
        title = jsDialogHostTitle(url, "入力"),
        body = box,
        positiveLabel = "OK",
        negativeLabel = "キャンセル",
        onNegative = cancel,
        onDismiss = cancel,
        onPositive = {
            result.confirm(input.text.toString())
        }
    )
    showKeyboard(input)
}

internal fun MainActivity.showJsBeforeUnloadDialog(url: String?, message: String?, result: JsResult) {
    val textMsg = message?.takeIf { it.isNotBlank() } ?: "このページから移動してもよろしいですか？入力内容が失われる場合があります。"
    val body = TextView(this).apply {
        text = textMsg
        textSize = 14.5f
        setTextColor(muted)
    }
    val cancel = { result.cancel() }
    showDarkDialog(
        title = "${jsDialogHostTitle(url, "ページ")} から移動",
        body = body,
        positiveLabel = "移動する",
        negativeLabel = "留まる",
        danger = true,
        onNegative = cancel,
        onDismiss = cancel,
        onPositive = {
            result.confirm()
        }
    )
}

internal fun MainActivity.showSslErrorDialog(
    error: SslError,
    handler: SslErrorHandler,
    onProceed: () -> Unit
) {
    val reason = when (error.primaryError) {
        SslError.SSL_EXPIRED -> "証明書の有効期限が切れています"
        SslError.SSL_IDMISMATCH -> "証明書のホスト名が一致しません"
        SslError.SSL_NOTYETVALID -> "証明書がまだ有効になっていません"
        SslError.SSL_UNTRUSTED -> "証明書の認証局が信頼されていません（自己署名など）"
        else -> "SSL 証明書の検証に失敗しました (code: ${error.primaryError})"
    }
    val host = HttpSecurityPolicy.extractHost(error.url) ?: error.url.orEmpty()
    val issuer = error.certificate?.issuedBy?.dName?.takeIf { it.isNotBlank() } ?: "不明"
    val body = TextView(this).apply {
        text = "$host への接続は安全ではありません。\n\n理由: $reason\n発行者: $issuer"
        textSize = 13.5f
        setTextColor(muted)
    }
    val cancel = { handler.cancel() }
    showDarkDialog(
        title = "証明書の警告",
        body = body,
        positiveLabel = "危険を理解して続行",
        negativeLabel = "戻る（推奨）",
        danger = true,
        onNegative = cancel,
        onDismiss = cancel,
        onPositive = {
            onProceed()
        }
    )
}

internal fun MainActivity.showCleartextHttpWarningDialog(
    httpUrl: String,
    onUpgradeHttps: () -> Unit,
    onProceedHttp: () -> Unit
) {
    val host = HttpSecurityPolicy.extractHost(httpUrl) ?: httpUrl
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@showCleartextHttpWarningDialog).apply {
            text = "「$host」は暗号化されていない HTTP 接続です。まずは安全な HTTPS での接続をおすすめします。"
            textSize = 14f
            setTextColor(muted)
            setPadding(0, 0, 0, dp(14))
        })
        addView(TextView(this@showCleartextHttpWarningDialog).apply {
            text = "HTTP のまま開く（非推奨）"
            textSize = 13.5f
            setTextColor(Color.rgb(0xFF, 0x6B, 0x73))
            gravity = Gravity.CENTER
            background = rippleRounded(Color.argb(0x24, 0xD9, 0x43, 0x4E), 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                dismissActiveSheet()
                onProceedHttp()
            }
        })
    }
    showDarkDialog(
        title = "暗号化されていない接続",
        body = box,
        positiveLabel = "HTTPS で開く（推奨）",
        negativeLabel = "キャンセル",
        onPositive = { onUpgradeHttps() }
    )
}

internal fun MainActivity.hideWebErrorOverlay() {
    val existing = webErrorOverlay ?: return
    webErrorOverlay = null
    webContainer.removeView(existing)
}

internal fun MainActivity.showWebErrorOverlay(
    failingUrl: String,
    errorCode: Int,
    description: String,
    onRetry: () -> Unit
) {
    hideWebErrorOverlay()
    val palette = themePalette
    val host = HttpSecurityPolicy.extractHost(failingUrl) ?: failingUrl
    val wrap = FrameLayout(this).apply {
        setBackgroundColor(palette.sidebarBottom)
        setPadding(dp(24), dp(24), dp(24), dp(24))
        elevation = dpF(5)
        // 下の WebView に届かないタッチを渡し、通常のページと同じスワイプ操作を使えるようにする。
        setOnTouchListener { _, event ->
            webView.dispatchTouchEvent(event)
            true
        }
    }
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(palette.sheetBg, 18, palette.sheetBorder, 1)
        setPadding(dp(22), dp(22), dp(22), dp(20))
    }
    card.addView(TextView(this).apply {
        text = "ページを表示できません"
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
    })
    card.addView(TextView(this).apply {
        text = host
        textSize = 13f
        setTextColor(muted)
        setPadding(0, dp(6), 0, dp(12))
    })
    card.addView(TextView(this).apply {
        text = "${description.ifBlank { "ネットワークエラー" }} (code: $errorCode)"
        textSize = 12.5f
        setTextColor(muted)
        background = rounded(palette.commandBarCard, 10)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) }
    })
    card.addView(TextView(this).apply {
        text = "再読み込み"
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = rippleRounded(palette.accentColor, 12)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        setOnClickListener {
            hapticTick(this)
            onRetry()
        }
    })
    wrap.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
    webContainer.addView(wrap, FrameLayout.LayoutParams(-1, -1))
    webErrorOverlay = wrap
}

internal fun MainActivity.showHttpAuthDialog(
    handler: HttpAuthHandler,
    host: String,
    realm: String?
) {
    val userInput = darkDialogInput("ユーザー名").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    val passInput = darkDialogInput("パスワード").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        if (!realm.isNullOrBlank()) {
            addView(TextView(this@showHttpAuthDialog).apply {
                text = realm
                textSize = 13f
                setTextColor(muted)
                setPadding(0, 0, 0, dp(10))
            })
        }
        addView(userInput)
        addView(passInput)
    }
    val cancel = { handler.cancel() }
    showDarkDialog(
        title = "$host にログイン",
        body = box,
        positiveLabel = "ログイン",
        negativeLabel = "キャンセル",
        onNegative = cancel,
        onDismiss = cancel,
        onPositive = {
            handler.proceed(userInput.text.toString(), passInput.text.toString())
        }
    )
    showKeyboard(userInput)
}

