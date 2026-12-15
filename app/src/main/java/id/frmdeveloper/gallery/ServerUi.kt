package id.frmdeveloper.gallery

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.UUID

/**
 * Dialog tambah/edit satu server FTP/SFTP. [awal] ber-id kosong =
 * server baru. Ada tombol Tes koneksi yg mencoba login + baca folder
 * awal lewat vm.tesServer sebelum disimpan.
 */
@Composable
fun DialogServer(
    vm: GalleryViewModel,
    awal: ServerMedia,
    onTutup: () -> Unit,
) {
    var nama by remember { mutableStateOf(awal.nama) }
    var protokol by remember { mutableStateOf(awal.protokol.ifBlank { "ftp" }) }
    var host by remember { mutableStateOf(awal.host) }
    var port by remember {
        mutableStateOf(
            if (awal.port > 0) awal.port.toString()
            else if (awal.protokol == "sftp") "22" else "21"
        )
    }
    var user by remember { mutableStateOf(awal.user) }
    var pass by remember { mutableStateOf(awal.pass) }
    var folder by remember { mutableStateOf(awal.folder.ifBlank { "/" }) }
    var hasilTes by remember { mutableStateOf<String?>(null) }
    var sedangTes by remember { mutableStateOf(false) }

    fun rakit(): ServerMedia = ServerMedia(
        id = awal.id.ifBlank { UUID.randomUUID().toString() },
        nama = nama.trim().ifBlank { host.trim() },
        protokol = protokol,
        host = host.trim(),
        port = port.toIntOrNull() ?: if (protokol == "sftp") 22 else 21,
        user = user.trim(),
        pass = pass,
        folder = folder.trim().ifBlank { "/" },
    )

    AlertDialog(
        onDismissRequest = onTutup,
        title = { Text(if (awal.id.isBlank()) "Tambah server" else "Edit server") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row {
                    FilterChip(
                        selected = protokol == "ftp",
                        onClick = {
                            protokol = "ftp"
                            if (port == "22") port = "21"
                        },
                        label = { Text("FTP") },
                    )
                    Spacer(Modifier.width(8.dp))
                    FilterChip(
                        selected = protokol == "sftp",
                        onClick = {
                            protokol = "sftp"
                            if (port == "21") port = "22"
                        },
                        label = { Text("SFTP") },
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = nama,
                    onValueChange = { nama = it },
                    label = { Text("Nama server") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host / alamat IP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter { c -> c.isDigit() } },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text("Folder awal") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                hasilTes?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val srv = rakit()
                    if (srv.host.isBlank()) {
                        hasilTes = "Host wajib diisi dulu"
                    } else {
                        if (awal.id.isBlank()) vm.tambahServer(srv) else vm.ubahServer(srv)
                        vm.beriTahu("Server ${srv.nama} disimpan — lagi dipindai")
                        onTutup()
                    }
                }
            ) { Text("Simpan") }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = !sedangTes,
                    onClick = {
                        val srv = rakit()
                        if (srv.host.isBlank()) {
                            hasilTes = "Host wajib diisi dulu"
                        } else {
                            sedangTes = true
                            hasilTes = "Menghubungi ${srv.host}…"
                            vm.tesServer(srv) { e ->
                                sedangTes = false
                                hasilTes = if (e == null) {
                                    "Koneksi OK — folder bisa dibaca ✓"
                                } else {
                                    "Gagal: $e"
                                }
                            }
                        }
                    }
                ) { Text("Tes koneksi") }
                TextButton(onClick = onTutup) { Text("Batal") }
            }
        },
    )
}

/** Dialog aksi buat satu server tersimpan: segarkan, edit, hapus. */
@Composable
fun DialogAksiServer(
    vm: GalleryViewModel,
    server: ServerMedia,
    onTutup: () -> Unit,
    onEdit: () -> Unit,
) {
    var konfirmasiHapus by remember { mutableStateOf(false) }
    if (konfirmasiHapus) {
        AlertDialog(
            onDismissRequest = { konfirmasiHapus = false },
            title = { Text("Hapus server?") },
            text = {
                Text(
                    "Server ${server.nama} dihapus dari daftar. " +
                        "Berkas di servernya tidak ikut terhapus."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.hapusServer(server.id)
                        vm.beriTahu("Server ${server.nama} dihapus")
                        onTutup()
                    }
                ) { Text("Hapus") }
            },
            dismissButton = {
                TextButton(onClick = { konfirmasiHapus = false }) { Text("Batal") }
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onTutup,
        title = { Text(server.nama) },
        text = {
            Column {
                TextButton(
                    onClick = {
                        vm.sinkronServer()
                        vm.beriTahu("Memindai ulang server…")
                        onTutup()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Segarkan isi") }
                TextButton(
                    onClick = onEdit,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Edit") }
                TextButton(
                    onClick = { konfirmasiHapus = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Hapus server") }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onTutup) { Text("Tutup") }
        },
    )
}
