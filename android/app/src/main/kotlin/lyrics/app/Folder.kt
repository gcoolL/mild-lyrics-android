package lyrics.app

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable

/**
 * The system's folder picker, answered with the folder as a path inside its
 * volume ("Music/Albums") -- what MediaStore files songs under, so the
 * library can be narrowed without any storage access of its own.
 */
@Composable
fun rememberFolderPicker(onPicked: (String) -> Unit): () -> Unit {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return@rememberLauncherForActivityResult
        onPicked(id.substringAfter(':', "").trim('/'))
    }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return { pick.pick(ctx, null) }
}

/** How a chosen folder reads on screen. */
fun folderName(path: String) = if (path.isBlank()) "Every song on this phone" else path.trim('/')
