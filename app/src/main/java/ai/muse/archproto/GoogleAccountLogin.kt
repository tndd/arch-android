package ai.muse.archproto

import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.webkit.WebView
import android.widget.Toast
import org.json.JSONObject
import java.lang.ref.WeakReference

internal class GoogleAccountLogin(private val activity: MainActivity) {
    companion object {
        const val REQUEST = 1006
        private const val GOOGLE = "com.google"
        private const val ORIGIN = "https://accounts.google.com"

        fun matches(url: String?) = url?.startsWith("$ORIGIN/") == true

        // 遷移と評価の間にページが変わる場合に備え、実行先でもオリジンと入力欄を検査する。
        fun script(email: String? = null): String = """
            (() => {
              if (window.location.origin !== '$ORIGIN' || window.top !== window) return false;
              const field = document.querySelector('input#identifierId[type="text"][autocomplete~="username"],input#identifierId[type="email"],input[name="identifier"][type="email"]');
              if (!field || field.disabled || field.readOnly || field.value ||
                  !field.getClientRects().length || getComputedStyle(field).visibility !== 'visible') return false;
              ${if (email == null) "" else """
              field.value = ${JSONObject.quote(email)};
              field.dispatchEvent(new Event('input', {bubbles:true}));
              field.dispatchEvent(new Event('change', {bubbles:true}));
              """}
              return true;
            })()
        """.trimIndent()
    }

    private class Page(view: WebView, val url: String) {
        val source = WeakReference(view)
    }

    private var offered: Page? = null
    private var pending: Page? = null
    private var dialog: AlertDialog? = null

    fun navigating(view: WebView) {
        if (pending?.source?.get() === view) pending = null
        if (offered?.source?.get() === view) {
            offered = null
            dialog?.dismiss()
        }
    }

    private fun current(view: WebView, url: String) =
        !activity.isFinishing && !activity.isDestroyed && activity.isWebViewInitialized() &&
            activity.webView === view && view.isShown && matches(url) && view.url == url

    fun offer(view: WebView, url: String, manual: Boolean = false) {
        if (!current(view, url) || pending != null) return
        if (!manual && offered?.source?.get() === view) return
        val page = Page(view, url)
        offered = page
        checkField(view, page, if (manual) 0 else 4, manual)
    }

    private fun checkField(view: WebView, page: Page, retries: Int, manual: Boolean) {
        val url = page.url
        if (offered !== page || !current(view, url)) return
        view.evaluateJavascript(script()) { available ->
            if (offered !== page || !current(view, url)) return@evaluateJavascript
            if (available != "true") {
                // Google は読み込み完了後にも入力欄を描画する。別のページに移ったら再試行しない。
                if (retries > 0) {
                    view.postDelayed({ checkField(view, page, retries - 1, manual) }, 600)
                } else if (manual) notice("Google の空のメールアドレス欄で使えます")
                return@evaluateJavascript
            }
            dialog?.dismiss()
            dialog = AlertDialog.Builder(activity)
                .setTitle("端末の Google アカウントを使う")
                .setMessage("Arch が選択したメールアドレスを取得し、accounts.google.com に入力します。「次へ」の後にパスキーが表示されたら、端末の画面ロックで認証できます。")
                .setNegativeButton("手入力", null)
                .setPositiveButton("アカウントを選択") { _, _ ->
                    if (offered === page && current(view, url)) choose(page)
                }
                .setOnDismissListener { if (dialog === it) dialog = null }
                .show()
        }
    }

    private fun choose(page: Page) {
        pending = page
        try {
            val intent = AccountManager.newChooseAccountIntent(
                null, null, arrayOf(GOOGLE), null, null, null, null
            )
            activity.startActivityForResult(intent, REQUEST)
        } catch (_: ActivityNotFoundException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }

    private fun unavailable() {
        pending = null
        notice("この端末ではアカウントを選択できません")
    }

    fun result(code: Int, data: Intent?) {
        val page = pending ?: return
        pending = null
        val view = page.source.get() ?: return
        if (code != Activity.RESULT_OK || !current(view, page.url)) return
        if (data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE) != GOOGLE) return
        val email = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.takeIf { it.isNotBlank() } ?: return
        view.evaluateJavascript(script(email)) {
            if (it != "true" && current(view, page.url)) notice("入力欄が変わったため入力を中止しました")
        }
    }

    private fun notice(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
}
