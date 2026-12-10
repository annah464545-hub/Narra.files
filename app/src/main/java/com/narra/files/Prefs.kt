package com.narra.files

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("narra_files", Context.MODE_PRIVATE)

    var showHidden: Boolean
        get() = sp.getBoolean("showHidden", false)
        set(v) = sp.edit().putBoolean("showHidden", v).apply()

    var gridMode: Boolean
        get() = sp.getBoolean("gridMode", false)
        set(v) = sp.edit().putBoolean("gridMode", v).apply()

    var sortMode: Int // 0=名前 1=日付(新しい順) 2=サイズ(大きい順) 3=種類
        get() = sp.getInt("sortMode", 0)
        set(v) = sp.edit().putInt("sortMode", v).apply()

    var dirsFirst: Boolean
        get() = sp.getBoolean("dirsFirst", true)
        set(v) = sp.edit().putBoolean("dirsFirst", v).apply()

    var confirmDelete: Boolean
        get() = sp.getBoolean("confirmDelete", true)
        set(v) = sp.edit().putBoolean("confirmDelete", v).apply()

    // 再生終了時に自動で次のファイルへ進むか（既定は手動のみ）
    var autoAdvance: Boolean
        get() = sp.getBoolean("autoAdvance", false)
        set(v) = sp.edit().putBoolean("autoAdvance", v).apply()

    // アプリを開いている間、自動で受信待機（サーバー起動）するか
    var autoReceive: Boolean
        get() = sp.getBoolean("autoReceive", true)
        set(v) = sp.edit().putBoolean("autoReceive", v).apply()

    // 受信サーバーの待機方式：0=自動待機（アプリを開いている間） 1=常時待機（閉じても待機） 2=手動起動
    // 旧設定（autoReceiveのオン/オフ）からは初回だけ移行する
    var receiveMode: Int
        get() {
            if (!sp.contains("receiveMode")) {
                val migrated = if (autoReceive) 0 else 2
                sp.edit().putInt("receiveMode", migrated).apply()
                return migrated
            }
            return sp.getInt("receiveMode", 0)
        }
        set(v) = sp.edit().putInt("receiveMode", v).apply()

    // 送受信完了の通知音を鳴らすか
    var receiveSound: Boolean
        get() = sp.getBoolean("receiveSound", true)
        set(v) = sp.edit().putBoolean("receiveSound", v).apply()

    // ゴミ箱の自動削除（入れてからこの日数がたったら完全削除。0=しない）
    var trashAutoDeleteDays: Int
        get() = sp.getInt("trashAutoDeleteDays", 30)
        set(v) = sp.edit().putInt("trashAutoDeleteDays", v).apply()

    // ゴミ箱の自動削除を最後に実行した時刻（画面に戻るたびに走査しないための間引き）
    var lastTrashPurgeAt: Long
        get() = sp.getLong("lastTrashPurgeAt", 0L)
        set(v) = sp.edit().putLong("lastTrashPurgeAt", v).apply()

    // 手動で停止したら、次に手動起動するまで自動待機を再開しない（アプリ再起動後も保持）
    var autoReceiveSuppressed: Boolean
        get() = sp.getBoolean("autoReceiveSuppressed", false)
        set(v) = sp.edit().putBoolean("autoReceiveSuppressed", v).apply()

    // SNS由来バッジをアイコン右上に表示するか
    var snsBadge: Boolean
        get() = sp.getBoolean("snsBadge", true)
        set(v) = sp.edit().putBoolean("snsBadge", v).apply()

    var themeMode: Int // 0=システム 1=ライト 2=ダーク
        get() = sp.getInt("themeMode", 0)
        set(v) = sp.edit().putInt("themeMode", v).apply()

    fun bookmarks(): MutableList<String> =
        (sp.getStringSet("bookmarks", emptySet()) ?: emptySet()).toMutableList().apply { sort() }

    fun addBookmark(path: String) {
        val set = (sp.getStringSet("bookmarks", emptySet()) ?: emptySet()).toMutableSet()
        set.add(path)
        sp.edit().putStringSet("bookmarks", set).apply()
    }

    fun removeBookmark(path: String) {
        val set = (sp.getStringSet("bookmarks", emptySet()) ?: emptySet()).toMutableSet()
        set.remove(path)
        sp.edit().putStringSet("bookmarks", set).apply()
    }

    fun isBookmarked(path: String): Boolean =
        (sp.getStringSet("bookmarks", emptySet()) ?: emptySet()).contains(path)

    fun recentFolders(): List<String> {
        val raw = sp.getString("recent", "") ?: ""
        return if (raw.isEmpty()) emptyList() else raw.split("\n")
    }

    fun tabPaths(): List<String> {
        val raw = sp.getString("tabs", "") ?: ""
        if (raw.isEmpty()) return listOf("")
        return raw.split("\n")
    }

    fun activeTab(): Int = sp.getInt("active_tab", 0)

    fun saveTabs(paths: List<String>, active: Int) {
        sp.edit().putString("tabs", paths.joinToString("\n")).putInt("active_tab", active).apply()
    }

    // SNSタブ内で開いているSNS。再起動後も同じ場所に戻れるよう保持する
    var snsDetail: String
        get() = sp.getString("sns_detail", "") ?: ""
        set(v) = sp.edit().putString("sns_detail", v).apply()

    fun recentFiles(): List<String> {
        val raw = sp.getString("recent_files", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.split("\n").filter { it.isNotEmpty() }
    }

    fun pushRecentFile(path: String) {
        val list = recentFiles().toMutableList()
        list.remove(path)
        list.add(0, path)
        val trimmed = list.take(30)
        sp.edit().putString("recent_files", trimmed.joinToString("\n")).apply()
    }

    fun replaceRecentFile(oldPath: String, newPath: String) {
        val list = recentFiles().map { if (it == oldPath) newPath else it }
        sp.edit().putString("recent_files", list.joinToString("\n")).apply()
    }

    fun pushRecent(path: String) {
        val list = recentFolders().toMutableList()
        list.remove(path)
        list.add(0, path)
        val trimmed = list.take(10)
        sp.edit().putString("recent", trimmed.joinToString("\n")).apply()
    }
}
