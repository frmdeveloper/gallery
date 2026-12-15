package id.frmdeveloper.gallery

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Penyimpanan daftar server FTP/SFTP: JSON di SharedPreferences.
 * Kata sandi ikut tersimpan lokal di perangkat (sama kayak token
 * Drive di DriveStore) — tidak pernah keluar dari aplikasi.
 */
object ServerStore {
    private const val PREF = "server_media"
    private const val KUNCI = "daftar"

    fun muat(context: Context): List<ServerMedia> {
        val teks = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KUNCI, null) ?: return emptyList()
        val arr = runCatching { JSONArray(teks) }.getOrNull() ?: return emptyList()
        val hasil = mutableListOf<ServerMedia>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            hasil += ServerMedia(
                id = o.optString("id"),
                nama = o.optString("nama"),
                protokol = o.optString("protokol", "ftp"),
                host = o.optString("host"),
                port = o.optInt("port", 21),
                user = o.optString("user"),
                pass = o.optString("pass"),
                folder = o.optString("folder", "/"),
            )
        }
        return hasil.filter { it.id.isNotBlank() && it.host.isNotBlank() }
    }

    fun simpan(context: Context, daftar: List<ServerMedia>) {
        val arr = JSONArray()
        for (s in daftar) {
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("nama", s.nama)
                    .put("protokol", s.protokol)
                    .put("host", s.host)
                    .put("port", s.port)
                    .put("user", s.user)
                    .put("pass", s.pass)
                    .put("folder", s.folder)
            )
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KUNCI, arr.toString()).apply()
    }
}
