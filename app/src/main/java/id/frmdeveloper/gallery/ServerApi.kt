package id.frmdeveloper.gallery

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * Sumber media dari server FTP/SFTP (fitur v1.110): model server,
 * klien protokol, pemindai rekursif, dan proxy HTTP lokal yg
 * menerjemahkan permintaan (termasuk Range) ke baca per-offset di
 * server — biar Coil/ExoPlayer/MediaMetadataRetriever bisa streaming
 * item server persis kayak URL http biasa. File ini murni JVM (tanpa
 * API Android) supaya logika protokolnya bisa dites di luar aplikasi.
 */
data class ServerMedia(
    val id: String,
    val nama: String,
    val protokol: String,
    val host: String,
    val port: Int,
    val user: String,
    val pass: String,
    val folder: String,
)

/** Satu berkas/folder hasil daftar isi server. */
data class BerkasServer(
    val path: String,
    val nama: String,
    val ukuran: Long,
    val diubahMs: Long,
    val folder: Boolean,
)

val EKST_GAMBAR = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
val EKST_VIDEO = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "mpg", "mpeg")
val EKST_AUDIO = setOf("mp3", "flac", "m4a", "ogg", "opus", "wav", "aac", "wma", "aiff")

/** 0 = gambar, 1 = video, 2 = audio, -1 = bukan media. */
fun kategoriBerkas(nama: String): Int = when (nama.substringAfterLast('.', "").lowercase()) {
    in EKST_GAMBAR -> 0
    in EKST_VIDEO -> 1
    in EKST_AUDIO -> 2
    else -> -1
}

fun mimeDariNama(nama: String): String = when (nama.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "bmp" -> "image/bmp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "avif" -> "image/avif"
    "mp4", "m4v" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "mov" -> "video/quicktime"
    "avi" -> "video/x-msvideo"
    "3gp" -> "video/3gpp"
    "ts" -> "video/mp2t"
    "mpg", "mpeg" -> "video/mpeg"
    "mp3" -> "audio/mpeg"
    "flac" -> "audio/flac"
    "m4a" -> "audio/mp4"
    "ogg" -> "audio/ogg"
    "opus" -> "audio/opus"
    "wav" -> "audio/wav"
    "aac" -> "audio/aac"
    "wma" -> "audio/x-ms-wma"
    "aiff" -> "audio/aiff"
    else -> "application/octet-stream"
}

/** Klien satu server: daftar isi, ukuran, dan buka stream per-offset. */
interface KlienServer : Closeable {
    fun daftar(path: String): List<BerkasServer>
    fun ukuran(path: String): Long
    fun buka(path: String, offset: Long): InputStream
}

fun buatKlien(server: ServerMedia): KlienServer =
    if (server.protokol == "sftp") KlienSftp(server) else KlienFtp(server)

private fun gabungPath(induk: String, nama: String): String =
    induk.trimEnd('/') + "/" + nama

private class KlienFtp(private val server: ServerMedia) : KlienServer {
    private var ftp: FTPClient? = null

    @Synchronized
    private fun sambung(): FTPClient {
        ftp?.let { if (it.isConnected) return it }
        val c = FTPClient()
        c.connectTimeout = 15_000
        c.defaultTimeout = 15_000
        c.connect(server.host, server.port)
        if (!c.login(server.user, server.pass)) {
            c.disconnect()
            error("Login FTP ditolak server")
        }
        c.enterLocalPassiveMode()
        c.setFileType(FTP.BINARY_FILE_TYPE)
        c.bufferSize = 256 * 1024
        ftp = c
        return c
    }

    @Synchronized
    override fun daftar(path: String): List<BerkasServer> {
        val c = sambung()
        return c.listFiles(path).map { f ->
            BerkasServer(
                path = gabungPath(path, f.name),
                nama = f.name,
                ukuran = f.size,
                diubahMs = f.timestamp?.timeInMillis ?: 0L,
                folder = f.isDirectory,
            )
        }
    }

    @Synchronized
    override fun ukuran(path: String): Long {
        val c = sambung()
        val satu = runCatching { c.mlistFile(path) }.getOrNull()
        if (satu != null) return satu.size
        val induk = path.substringBeforeLast('/', "/").ifBlank { "/" }
        val nama = path.substringAfterLast('/')
        return c.listFiles(induk).firstOrNull { it.name == nama }?.size ?: -1L
    }

    override fun buka(path: String, offset: Long): InputStream {
        val c = FTPClient()
        c.connectTimeout = 15_000
        c.defaultTimeout = 15_000
        c.connect(server.host, server.port)
        if (!c.login(server.user, server.pass)) {
            runCatching { c.disconnect() }
            error("Login FTP ditolak server")
        }
        c.enterLocalPassiveMode()
        c.setFileType(FTP.BINARY_FILE_TYPE)
        c.bufferSize = 256 * 1024
        if (offset > 0) c.restartOffset = offset
        val mentah = c.retrieveFileStream(path) ?: run {
            val balasan = c.replyString.trim()
            runCatching { c.disconnect() }
            error("FTP tidak bisa membuka berkas: $balasan")
        }
        return object : InputStream() {
            private var tutup = false
            override fun read(): Int = mentah.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = mentah.read(b, off, len)
            override fun available(): Int = mentah.available()
            override fun close() {
                if (tutup) return
                tutup = true
                runCatching { mentah.close() }
                runCatching { c.completePendingCommand() }
                runCatching { c.logout() }
                runCatching { c.disconnect() }
            }
        }
    }

    @Synchronized
    override fun close() {
        runCatching { ftp?.logout() }
        runCatching { ftp?.disconnect() }
        ftp = null
    }
}

private class KlienSftp(private val server: ServerMedia) : KlienServer {
    private var sesi: Session? = null
    private var kanal: ChannelSftp? = null

    @Synchronized
    private fun sambung(): ChannelSftp {
        kanal?.let { if (it.isConnected) return it }
        val s = sesiBaru()
        val ch = s.openChannel("sftp") as ChannelSftp
        ch.connect(15_000)
        sesi = s
        kanal = ch
        return ch
    }

    private fun sesiBaru(): Session {
        val jsch = JSch()
        val s = jsch.getSession(server.user, server.host, server.port)
        s.setPassword(server.pass)
        s.setConfig("StrictHostKeyChecking", "no")
        s.connect(15_000)
        return s
    }

    @Synchronized
    override fun daftar(path: String): List<BerkasServer> {
        val ch = sambung()
        val hasil = mutableListOf<BerkasServer>()
        val daftar = ch.ls(path)
        for (e in daftar) {
            val entri = e as ChannelSftp.LsEntry
            if (entri.filename == "." || entri.filename == "..") continue
            val a = entri.attrs
            hasil += BerkasServer(
                path = gabungPath(path, entri.filename),
                nama = entri.filename,
                ukuran = a.size,
                diubahMs = a.mTime * 1000L,
                folder = a.isDir,
            )
        }
        return hasil
    }

    @Synchronized
    override fun ukuran(path: String): Long = sambung().stat(path).size

    override fun buka(path: String, offset: Long): InputStream {
        val s = sesiBaru()
        val ch = s.openChannel("sftp") as ChannelSftp
        ch.connect(15_000)
        val mentah = try {
            ch.get(path, null, offset)
        } catch (e: Exception) {
            runCatching { ch.disconnect() }
            runCatching { s.disconnect() }
            throw e
        }
        return object : InputStream() {
            private var tutup = false
            override fun read(): Int = mentah.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = mentah.read(b, off, len)
            override fun available(): Int = mentah.available()
            override fun close() {
                if (tutup) return
                tutup = true
                runCatching { mentah.close() }
                runCatching { ch.disconnect() }
                runCatching { s.disconnect() }
            }
        }
    }

    @Synchronized
    override fun close() {
        runCatching { kanal?.disconnect() }
        runCatching { sesi?.disconnect() }
        kanal = null
        sesi = null
    }
}

/**
 * Pindai rekursif dari folder awal server: kumpulkan berkas media
 * saja (gambar/video/audio), batasi kedalaman + jumlah berkas biar
 * server besar tidak dipindai selamanya.
 */
fun pindaiServer(server: ServerMedia, maksBerkas: Int = 5000, maksDalam: Int = 12): List<BerkasServer> {
    val awal = server.folder.ifBlank { "/" }
    val hasil = mutableListOf<BerkasServer>()
    buatKlien(server).use { klien ->
        val antre = ArrayDeque<Pair<String, Int>>()
        antre.add(awal to 0)
        while (antre.isNotEmpty() && hasil.size < maksBerkas) {
            val (dir, dalam) = antre.removeFirst()
            val isi = runCatching { klien.daftar(dir) }.getOrDefault(emptyList())
            for (b in isi) {
                if (hasil.size >= maksBerkas) break
                if (b.folder) {
                    if (dalam < maksDalam) antre.add(b.path to dalam + 1)
                } else if (kategoriBerkas(b.nama) >= 0) {
                    hasil += b
                }
            }
        }
    }
    return hasil
}

/** Tes koneksi: null = sukses, selain itu pesan error ringkas. */
fun tesKoneksiServer(server: ServerMedia): String? = try {
    buatKlien(server).use { it.daftar(server.folder.ifBlank { "/" }) }
    null
} catch (e: Exception) {
    (e.message ?: e.javaClass.simpleName).take(120)
}

/**
 * Proxy HTTP lokal (127.0.0.1) buat streaming item server.
 * URL: /s/<idServer>/<path ter-encode per segmen>. Mendukung GET,
 * HEAD, dan Range (bytes) — dijawab 200/206 dgn Content-Length pasti.
 * Satu koneksi backend baru per permintaan: sederhana + tahan banting.
 */
object ProxyServer {
    private var soket: ServerSocket? = null

    @Volatile
    var portAktif: Int = 18123
        private set

    /** Diisi lapisan aplikasi: cari ServerMedia dari id-nya. */
    @Volatile
    var cariServer: (String) -> ServerMedia? = { null }

    @Synchronized
    fun mulai() {
        if (soket != null) return
        val s = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("127.0.0.1", 18123))
            }
        } catch (e: Exception) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("127.0.0.1", 0))
            }
        }
        portAktif = s.localPort
        soket = s
        thread(isDaemon = true, name = "proxy-server") {
            while (!s.isClosed) {
                val klien = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { layani(klien) }
            }
        }
    }

    private fun layani(s: Socket) {
        s.use { sok ->
            sok.soTimeout = 60_000
            val masukan = sok.getInputStream().buffered()
            val keluaran = sok.getOutputStream()
            val baris = bacaBaris(masukan) ?: return
            val bagian = baris.split(' ')
            if (bagian.size < 2) return
            val metode = bagian[0]
            val target = bagian[1]
            val header = mutableMapOf<String, String>()
            while (true) {
                val h = bacaBaris(masukan) ?: break
                if (h.isEmpty()) break
                val titik = h.indexOf(':')
                if (titik > 0) header[h.substring(0, titik).trim().lowercase()] =
                    h.substring(titik + 1).trim()
            }
            if (metode != "GET" && metode != "HEAD") {
                tulisStatus(keluaran, 405, "Method Not Allowed")
                return
            }
            val tanpaQuery = target.substringBefore('?')
            val segmen = tanpaQuery.split('/').filter { it.isNotEmpty() }
            if (segmen.size < 3 || segmen[0] != "s") {
                tulisStatus(keluaran, 404, "Not Found")
                return
            }
            val server = cariServer(segmen[1])
            if (server == null) {
                tulisStatus(keluaran, 404, "Not Found")
                return
            }
            val path = "/" + segmen.drop(2).joinToString("/") {
                URLDecoder.decode(it, "UTF-8")
            }
            try {
                layaniBerkas(server, path, metode == "HEAD", header["range"], keluaran)
            } catch (e: Exception) {
                runCatching { tulisStatus(keluaran, 502, "Bad Gateway") }
            }
        }
    }

    private fun layaniBerkas(
        server: ServerMedia,
        path: String,
        kepalaSaja: Boolean,
        range: String?,
        keluaran: OutputStream,
    ) {
        buatKlien(server).use { klien ->
            val total = klien.ukuran(path)
            if (total < 0) {
                tulisStatus(keluaran, 404, "Not Found")
                return
            }
            var awal = 0L
            var akhir = total - 1
            var parsial = false
            if (range != null && range.startsWith("bytes=")) {
                val spec = range.removePrefix("bytes=").split(',')[0].trim()
                val strip = spec.split('-', limit = 2)
                if (strip.size == 2) {
                    if (strip[0].isEmpty()) {
                        val n = strip[1].toLongOrNull() ?: 0L
                        if (n > 0) {
                            awal = maxOf(0L, total - n)
                            parsial = true
                        }
                    } else {
                        awal = strip[0].toLongOrNull() ?: 0L
                        akhir = strip[1].toLongOrNull() ?: (total - 1)
                        parsial = true
                    }
                }
            }
            if (awal > total - 1) {
                val h = buildString {
                    append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                    append("Content-Range: bytes */$total\r\n")
                    append("Content-Length: 0\r\nConnection: close\r\n\r\n")
                }
                keluaran.write(h.toByteArray(Charsets.US_ASCII))
                keluaran.flush()
                return
            }
            akhir = minOf(akhir, total - 1)
            val panjang = akhir - awal + 1
            val h = buildString {
                append(if (parsial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: ${mimeDariNama(path)}\r\n")
                append("Content-Length: $panjang\r\n")
                append("Accept-Ranges: bytes\r\n")
                if (parsial) append("Content-Range: bytes $awal-$akhir/$total\r\n")
                append("Connection: close\r\n\r\n")
            }
            keluaran.write(h.toByteArray(Charsets.US_ASCII))
            keluaran.flush()
            if (kepalaSaja || panjang <= 0) return
            klien.buka(path, awal).use { aliran ->
                val buf = ByteArray(256 * 1024)
                var sisa = panjang
                while (sisa > 0) {
                    val n = aliran.read(buf, 0, minOf(buf.size.toLong(), sisa).toInt())
                    if (n < 0) break
                    keluaran.write(buf, 0, n)
                    sisa -= n
                }
                keluaran.flush()
            }
        }
    }

    private fun tulisStatus(keluaran: OutputStream, kode: Int, teks: String) {
        val isi = teks.toByteArray(Charsets.UTF_8)
        val h = "HTTP/1.1 $kode $teks\r\nContent-Type: text/plain\r\n" +
            "Content-Length: ${isi.size}\r\nConnection: close\r\n\r\n"
        keluaran.write(h.toByteArray(Charsets.US_ASCII))
        keluaran.write(isi)
        keluaran.flush()
    }

    private fun bacaBaris(masukan: InputStream): String? {
        val sb = StringBuilder()
        var sebelumnya = -1
        while (true) {
            val c = masukan.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code && sebelumnya == '\r'.code) {
                return sb.substring(0, sb.length - 1)
            }
            sb.append(c.toChar())
            sebelumnya = c
        }
    }
}

/** URL proxy buat satu berkas di server (segmen path di-encode). */
fun urlProxyServer(server: ServerMedia, path: String): String {
    val terenkode = path.trimStart('/').split('/').joinToString("/") {
        URLEncoder.encode(it, "UTF-8").replace("+", "%20")
    }
    return "http://127.0.0.1:${ProxyServer.portAktif}/s/${server.id}/$terenkode"
}
