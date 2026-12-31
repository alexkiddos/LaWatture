package fr.lawatture.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.util.Locale

/**
 * Annonces vocales : baissent la musique le temps de parler et sortent sur la voie « guidage » de la voiture.
 * La synthèse vocale du téléphone peut être indisponible au démarrage, perdre sa connexion (moteur mis à jour, arrêté
 * par le système) ou ne pas avoir de voix française : elle est alors relancée au besoin, avec repli sur la langue du
 * téléphone, et [diagnostic] dit ce qui ne va pas (affiché quand on règle la voix dans la voiture).
 *
 * Android Auto en filaire : certains moteurs de synthèse ignorent les attributs audio et sortent sur la voie
 * « média », muette dans la voiture tant que la source n'est pas le téléphone (radio, clé USB…). L'annonce est donc
 * d'abord synthétisée dans un fichier, puis jouée par un MediaPlayer avec l'usage « guidage » : c'est l'appli, pas le
 * moteur, qui choisit la voie. Repli sur la lecture directe si la synthèse en fichier échoue.
 */
class Voix(ctx: Context) {
    private val ctx = ctx.applicationContext
    /** 'tout', 'alertes' (hors tracé, étapes, arrivée) ou 'muet' : mêmes valeurs que sur le site. */
    var mode = "tout"
        set(v) { field = v; if (v == "muet") taire() }
    private val attributs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributs)
        .setOnAudioFocusChangeListener { }.build()
    private var prete = false
    private var attente: String? = null
    private var n = 0
    private var lance = 0L
    @Volatile private var dernier = ""
    /** null : tout va bien ; sinon la raison, en clair. */
    var diagnostic: String? = "Synthèse vocale en cours de démarrage"; private set
    private val main = Handler(Looper.getMainLooper())
    private var lecteur: MediaPlayer? = null
    @Volatile private var synthese = false
    private var tts: TextToSpeech = creer()

    private fun creer(): TextToSpeech { lance = SystemClock.elapsedRealtime(); prete = false
        return TextToSpeech(ctx) { etat -> if (etat == TextToSpeech.SUCCESS) preparer() else echec("Synthèse vocale du téléphone indisponible") } }
    private fun echec(t: String) { diagnostic = t; prete = false; Log.w("LaWatture", "Voix : $t") }

    private fun preparer() {
        val l = tts.setLanguage(Locale.FRANCE)
        diagnostic = if (l == TextToSpeech.LANG_MISSING_DATA || l == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.getDefault()); "Voix française non installée : réglages du téléphone, Synthèse vocale"
        } else null
        if (diagnostic != null) Log.w("LaWatture", "Voix : $diagnostic")
        tts.setAudioAttributes(attributs); tts.setSpeechRate(1.03f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id?.startsWith("f") == true) main.post { jouer(id) } else rendre(id) }
            @Deprecated("Remplacé par onError(id, code)") override fun onError(id: String?) = erreur(id, -1)
            override fun onError(id: String?, code: Int) = erreur(id, code)
        })
        prete = true; attente?.let { parler(it) }; attente = null
    }
    private fun rendre(id: String?) { if (id == dernier || id == null) { synthese = false; audio?.abandonAudioFocusRequest(focus) } }   // pas si une autre annonce a pris la suite
    private fun erreur(id: String?, code: Int) {
        Log.w("LaWatture", "Voix : erreur $code ($id)")
        if (id?.startsWith("f") == true && id == dernier) main.post { direct(texteDe[id] ?: return@post) } else rendre(id)
    }
    private fun fichier(id: String) = File(ctx.cacheDir, "voix-$id.wav")
    private val texteDe = HashMap<String, String>()
    /** Lecture du fichier synthétisé, sur la voie « guidage » de la voiture. */
    private fun jouer(id: String) {
        if (id != dernier) { fichier(id).delete(); texteDe.remove(id); return }      // une annonce plus récente a pris la suite
        val f = fichier(id); val t = texteDe.remove(id)
        arreterLecteur()
        val m = MediaPlayer()
        try {
            m.setAudioAttributes(attributs); m.setDataSource(f.path)
            m.setOnCompletionListener { it.release(); if (lecteur === it) lecteur = null; f.delete(); rendre(id) }
            m.setOnErrorListener { mp, a, b -> Log.w("LaWatture", "Voix : lecture $a/$b"); mp.release(); if (lecteur === mp) lecteur = null; f.delete(); rendre(id); true }
            m.prepare(); lecteur = m; m.start(); synthese = false
        } catch (e: Exception) {
            Log.w("LaWatture", "Voix : lecture impossible", e); m.release(); f.delete(); if (t != null) direct(t) else rendre(id)
        }
    }
    private fun arreterLecteur() { lecteur?.let { runCatching { it.stop() }; it.release() }; lecteur = null }
    /** Repli : lecture directe par le moteur. */
    private fun direct(t: String) {
        dernier = "d${n++}"
        val r = runCatching { tts.speak(t, TextToSpeech.QUEUE_FLUSH, Bundle(), dernier) }.getOrDefault(TextToSpeech.ERROR)
        if (r != TextToSpeech.SUCCESS) rendre(null)
    }
    /** Relance la synthèse si elle n'a pas démarré ou a décroché (pas plus d'une fois toutes les 15 s). */
    private fun relancer() {
        if (SystemClock.elapsedRealtime() - lance < 15_000) return
        runCatching { tts.shutdown() }; tts = creer()
    }
    fun dire(texte: String, alerte: Boolean) {
        if (mode == "muet" || mode == "alertes" && !alerte) return
        if (prete) parler(texte) else { attente = texte; relancer() }
    }
    /** Annonce de la page du téléphone (LWVoix), qui applique elle-même son réglage tout / alertes / muet. */
    fun annoncer(texte: String) { if (prete) parler(texte) else { attente = texte; relancer() } }
    private fun parler(t: String) {
        dernier = "f${n++}"; arreterLecteur(); runCatching { tts.stop() }
        if (audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_FAILED) Log.w("LaWatture", "Voix : focus audio refusé")
        texteDe.clear(); texteDe[dernier] = t; synthese = true
        val r = runCatching { tts.synthesizeToFile(t, Bundle(), fichier(dernier), dernier) }.getOrDefault(TextToSpeech.ERROR)
        if (r != TextToSpeech.SUCCESS) {                    // service décroché : relancé, l'annonce part dès qu'il est prêt
            synthese = false; audio?.abandonAudioFocusRequest(focus); echec("Synthèse vocale du téléphone déconnectée, relance en cours")
            attente = t; relancer()
        }
    }
    /** Annonce d'essai (réglage de la voix dans la voiture) ; renvoie le problème éventuel. */
    fun essayer(texte: String): String? { if (mode != "muet") dire(texte, true); return diagnostic }
    /** Vrai pendant une annonce : l'info trafic attend la fin d'une consigne plutôt que de la couper. */
    val parle: Boolean get() = synthese || lecteur?.let { runCatching { it.isPlaying }.getOrDefault(false) } == true ||
        prete && runCatching { tts.isSpeaking }.getOrDefault(false)
    fun taire() { attente = null; dernier = ""; synthese = false; main.post { arreterLecteur() }; if (prete) runCatching { tts.stop() }; audio?.abandonAudioFocusRequest(focus) }
}
