package fr.survivalier.smb

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.*
import java.util.EnumSet

data class Entry(val name: String, val dir: Boolean, val size: Long)

@OptIn(ExperimentalCoroutinesApi::class)
class SmbViewModel(app: Application) : AndroidViewModel(app) {
    var connected by mutableStateOf(false); private set
    var path by mutableStateOf(""); private set
    var files by mutableStateOf(listOf<Entry>()); private set
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)
    var preview by mutableStateOf<Bitmap?>(null)
    var pendingDownload: Entry? = null

    private var client: SMBClient? = null
    private var share: DiskShare? = null
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val resolver get() = getApplication<Application>().contentResolver

    private fun full(name: String, base: String = path) = if (base.isEmpty()) name else "$base\\$name"

    private fun task(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: e.javaClass.simpleName }
            catch (e: OutOfMemoryError) { message = "Image trop grande" }
            finally { busy = false }
        }
    }

    fun connect(host: String, shareName: String, user: String, pass: String, domain: String) = task {
        withContext(io) {
            close()
            val c = SMBClient().also { client = it }
            val auth = if (user.isBlank()) AuthenticationContext.guest()
                       else AuthenticationContext(user, pass.toCharArray(), domain)
            share = c.connect(host.trim()).authenticate(auth).connectShare(shareName.trim()) as DiskShare
        }
        path = ""
        load()
        connected = true
    }

    private suspend fun load() {
        val dir = path
        files = withContext(io) {
            share!!.list(dir)
                .filter { it.fileName != "." && it.fileName != ".." }
                .map { Entry(it.fileName, it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L, it.endOfFile) }
                .sortedWith(compareBy<Entry> { !it.dir }.thenBy { it.name.lowercase() })
        }
    }

    fun refresh() = task { load() }
    fun open(name: String) = task { path = full(name); files = emptyList(); load() }
    fun up() = task { path = path.substringBeforeLast('\\', ""); files = emptyList(); load() }
    fun mkdir(name: String) = task { withContext(io) { share!!.mkdir(full(name)) }; load() }

    fun delete(e: Entry) = task {
        val p = full(e.name)
        withContext(io) { if (e.dir) share!!.rmdir(p, true) else share!!.rm(p) }
        load()
    }

    private fun openRead(p: String) = share!!.openFile(p, EnumSet.of(AccessMask.GENERIC_READ), null,
        SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)

    fun download(uri: Uri) {
        val e = pendingDownload ?: return
        val p = full(e.name)
        task {
            withContext(io) {
                try {
                    openRead(p).use { f ->
                        f.inputStream.use { input -> resolver.openOutputStream(uri)!!.use { input.copyTo(it, 65536) } }
                    }
                } catch (x: Exception) {
                    runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                    throw x
                }
            }
            message = "Téléchargé : ${e.name}"
        }
    }

    fun upload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val dir = path
        task {
            try {
                withContext(io) {
                    for (uri in uris) {
                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "fichier"
                        val target = full(name.replace('/', '_').replace('\\', '_'), dir)
                        resolver.openInputStream(uri)!!.use { input ->
                            // FILE_CREATE : échoue si le fichier existe, rien n'est écrasé
                            val file = share!!.openFile(target, EnumSet.of(AccessMask.GENERIC_WRITE), null,
                                SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_CREATE, null)
                            try { file.use { f -> f.outputStream.use { input.copyTo(it, 65536) } } }
                            catch (x: Exception) { runCatching { share!!.rm(target) }; throw x }
                        }
                    }
                }
                message = "${uris.size} fichier(s) envoyé(s)"
            } finally { load() }
        }
    }

    fun showImage(e: Entry) = task {
        require(e.size < 40_000_000) { "Image trop grande pour l'aperçu" }
        val p = full(e.name)
        preview = withContext(io) {
            val bytes = openRead(p).use { f -> f.inputStream.use { it.readBytes() } }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / sample > 2048) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: error("Format d'image non reconnu")
        }
    }

    private fun close() { runCatching { client?.close() }; client = null; share = null }

    fun disconnect() {
        if (busy) return
        connected = false; files = emptyList()
        viewModelScope.launch(io) { close() }
    }

    override fun onCleared() { val c = client; Thread { runCatching { c?.close() } }.start() }
}
