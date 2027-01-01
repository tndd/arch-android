package ai.muse.archproto

import android.net.Uri
import android.widget.TextView

// ---- JSON State Backup Export / Import (Android SAF) -----------------------

private const val MAX_IMPORT_BACKUP_BYTES = 32L * 1024L * 1024L

internal fun MainActivity.launchExportStateBackup(includeHistory: Boolean = true) {
    val dateStamp = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
    val suffix = if (includeHistory) "full" else "spaces"
    val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(android.content.Intent.CATEGORY_OPENABLE)
        type = "application/json"
        putExtra(android.content.Intent.EXTRA_TITLE, "arch-backup-$suffix-$dateStamp.json")
    }
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(
            intent,
            // 保存先の選択中に Activity が再生成されても選択内容を失わないよう、要求コードで区別する。
            if (includeHistory) MainActivity.EXPORT_STATE_REQ_CODE
            else MainActivity.EXPORT_STATE_WITHOUT_HISTORY_REQ_CODE
        )
    } catch (_: Exception) {
        showInfoSnackbar("ファイル保存画面を開けませんでした")
    }
}

internal fun MainActivity.launchImportStateBackup() {
    val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(android.content.Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(android.content.Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
    }
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(intent, MainActivity.IMPORT_STATE_REQ_CODE)
    } catch (_: Exception) {
        showInfoSnackbar("ファイル選択画面を開けませんでした")
    }
}

internal fun MainActivity.exportStateToUri(uri: Uri, includeHistory: Boolean = true) {
    // UI スレッドで安全に JSONObject をスナップショットし、整形・ディスク書込はバックグラウンドへ逃がす。
    val snapshot = try {
        serializeBrowserState(
            state,
            includeHistory = includeHistory,
            includeArchive = includeHistory
        )
    } catch (_: Exception) {
        showInfoSnackbar("バックアップの作成に失敗しました")
        return
    }
    val resolver = contentResolver
    java.util.concurrent.ForkJoinPool.commonPool().execute {
        val ok = try {
            val json = snapshot.toString(2)
            resolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException("OutputStream unavailable")
            true
        } catch (_: Exception) {
            false
        }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            showInfoSnackbar(if (ok) "バックアップを保存しました" else "バックアップの保存に失敗しました")
        }
    }
}

internal fun MainActivity.importStateFromUri(uri: Uri) {
    val resolver = contentResolver
    java.util.concurrent.ForkJoinPool.commonPool().execute {
        val imported = try {
            val raw = resolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_IMPORT_BACKUP_BYTES) throw IllegalStateException("Backup too large")
                    out.write(buf, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
            raw?.let { BrowserState.fromJson(org.json.JSONObject(it)) }
        } catch (_: Exception) {
            null
        }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (imported == null) {
                showInfoSnackbar("バックアップファイルが不正または大きすぎます")
                return@runOnUiThread
            }
            val spaceCount = imported.spaces.size
            val tabCount = imported.spaces.sumOf { it.tabs.size }
            val favCount = imported.favorites.size
            val histCount = imported.history.size
            val archCount = imported.archive.size
            val msg = TextView(this).apply {
                text = buildString {
                    append("以下の内容で現在のデータを上書き復元しますか？\n\n")
                    append("・スペース: ${spaceCount}件（タブ ${tabCount}件）\n")
                    append("・お気に入り: ${favCount}件\n")
                    append("・履歴: ${histCount}件 / アーカイブ: ${archCount}件")
                }
                textSize = TextSize.BODY
                setTextColor(muted)
            }
            showDarkDialog(
                title = "バックアップを復元",
                body = msg,
                positiveLabel = "復元する",
                negativeLabel = "キャンセル",
                danger = true
            ) {
                applyImportedBrowserState(imported)
            }
        }
    }
}

internal fun MainActivity.applyImportedBrowserState(imported: BrowserState) {
    stopBackgroundMedia()
    webViewManager.destroyAll()
    webViewManager.clearAllTabStates()
    webViewManager.clearSecuritySessionAllows()
    state = imported
    state.markHistoryModified()
    saveState(immediate = true)
    applyDarkMode()
    val activeFav = state.activeFavorite()
    if (activeFav != null) {
        showFavoriteWebView(activeFav, quietInitialLoad = true)
    } else {
        val tab = state.ensureSelectedTab()
        showTabWebView(tab, quietInitialLoad = true)
    }
    applyTextZoom()
    applyDesktopMode()
    refreshSidebarDynamic()
    syncSettingsSwitches()
    showInfoSnackbar("バックアップを復元しました")
}
