package fr.lawatture.auto

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.webkit.JavascriptInterface
import androidx.core.content.FileProvider
import java.io.File

/** Menu « Partager » du téléphone pour le site (window.LWPartage) : une WebView n'a ni navigator.share ni téléchargement. */
class Partage(private val a: Activity) {
    @JavascriptInterface fun texte(titre: String, texte: String) =
        envoyer(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, titre).putExtra(Intent.EXTRA_TEXT, texte), titre)

    @JavascriptInterface fun fichier(nom: String, contenu: String) {
        val dossier = File(a.cacheDir, "partage").apply { deleteRecursively(); mkdirs() }          // le dernier fichier suffit
        val f = File(dossier, nom.replace(Regex("[^A-Za-z0-9._-]"), "-").trimStart('.').ifEmpty { "trajet.gpx" }).apply { writeText(contenu) }
        val u = FileProvider.getUriForFile(a, "${a.packageName}.partage", f)
        envoyer(Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri(f.name, u) }, f.name)
    }
    private fun envoyer(i: Intent, titre: String) = a.runOnUiThread { a.startActivity(Intent.createChooser(i, titre)) }
}
