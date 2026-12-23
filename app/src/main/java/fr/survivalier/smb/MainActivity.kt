package fr.survivalier.smb

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) { App() }
        }
    }
}

@Composable
fun App(vm: SmbViewModel = viewModel()) {
    val ctx = LocalContext.current
    LaunchedEffect(vm.message) {
        vm.message?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); vm.message = null }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.connected) Browser(vm) else Login(vm)
        }
    }
    vm.preview?.let { bmp ->
        Dialog(onDismissRequest = { vm.preview = null }) {
            Image(bmp.asImageBitmap(), "Aperçu", Modifier.fillMaxWidth().clickable { vm.preview = null })
        }
    }
}

@Composable
fun Field(label: String, value: String, secret: Boolean = false, onChange: (String) -> Unit) =
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)

@Composable
fun Login(vm: SmbViewModel) {
    val prefs = LocalContext.current.getSharedPreferences("smb", 0)
    var host by rememberSaveable { mutableStateOf(prefs.getString("host", "")!!) }
    var share by rememberSaveable { mutableStateOf(prefs.getString("share", "")!!) }
    var user by rememberSaveable { mutableStateOf(prefs.getString("user", "")!!) }
    var domain by rememberSaveable { mutableStateOf(prefs.getString("domain", "")!!) }
    var pass by remember { mutableStateOf("") }
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Connexion SMB", style = MaterialTheme.typography.headlineMedium)
        Field("Serveur (IP ou nom)", host) { host = it }
        Field("Nom du partage", share) { share = it }
        Field("Utilisateur (vide = invité)", user) { user = it }
        Field("Mot de passe", pass, true) { pass = it }
        Field("Domaine (facultatif)", domain) { domain = it }
        Button(enabled = !vm.busy && host.isNotBlank() && share.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
            prefs.edit().putString("host", host).putString("share", share)
                .putString("user", user).putString("domain", domain).apply()
            vm.connect(host, share, user, pass, domain)
        }) { Text("Se connecter") }
    }
}

@Composable
fun Browser(vm: SmbViewModel) {
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { it?.let(vm::download) }
    val pick = rememberLauncherForActivityResult(OpenMultipleDocuments()) { vm.upload(it) }
    var newDir by remember { mutableStateOf<String?>(null) }
    var toDelete by remember { mutableStateOf<Entry?>(null) }
    BackHandler { if (vm.path.isEmpty()) vm.disconnect() else vm.up() }

    Text("/" + vm.path.replace('\\', '/'), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ if (vm.path.isEmpty()) vm.disconnect() else vm.up() }) { Text("← Retour") }
        TextButton({ pick.launch(arrayOf("*/*")) }, enabled = !vm.busy) { Text("Envoyer") }
        TextButton({ newDir = "" }) { Text("+ Dossier") }
        TextButton({ vm.refresh() }) { Text("Actualiser") }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(vm.files, key = { it.name }) { e ->
            val image = e.name.substringAfterLast('.').lowercase() in listOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
            var menu by remember { mutableStateOf(false) }
            fun download() { vm.pendingDownload = e; save.launch(e.name) }
            ListItem(
                leadingContent = { Text(if (e.dir) "📁" else if (image) "🖼️" else "📄") },
                headlineContent = { Text(e.name) },
                supportingContent = { if (!e.dir) Text(android.text.format.Formatter.formatShortFileSize(LocalContext.current, e.size)) },
                trailingContent = {
                    Box {
                        TextButton({ menu = true }) { Text("⋮") }
                        DropdownMenu(menu, { menu = false }) {
                            if (!e.dir) DropdownMenuItem({ Text("Télécharger") }, { menu = false; download() })
                            DropdownMenuItem({ Text("Supprimer") }, { menu = false; toDelete = e })
                        }
                    }
                },
                modifier = Modifier.clickable(enabled = !vm.busy) {
                    if (e.dir) vm.open(e.name) else if (image) vm.showImage(e) else download()
                })
        }
    }
    newDir?.let { name ->
        AlertDialog(onDismissRequest = { newDir = null },
            title = { Text("Nouveau dossier") },
            text = { Field("Nom", name) { newDir = it } },
            confirmButton = { TextButton({ if (name.isNotBlank()) vm.mkdir(name.trim()); newDir = null }) { Text("Créer") } })
    }
    toDelete?.let { e ->
        AlertDialog(onDismissRequest = { toDelete = null },
            title = { Text("Supprimer ${e.name} ?") },
            text = { Text(if (e.dir) "Le dossier et tout son contenu seront supprimés du serveur." else "Suppression définitive sur le serveur.") },
            confirmButton = { TextButton({ vm.delete(e); toDelete = null }) { Text("Supprimer") } },
            dismissButton = { TextButton({ toDelete = null }) { Text("Annuler") } })
    }
}
