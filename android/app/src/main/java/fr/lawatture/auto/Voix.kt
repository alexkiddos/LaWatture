package fr.lawatture.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Annonces vocales : baissent la musique le temps de parler et sortent sur la voie « guidage » de la voiture.
 * La synthèse vocale du téléphone peut être indisponible au démarrage, perdre sa connexion (moteur mis à jour, arrêté
 * par le système) ou ne pas avoir de voix française : elle est alors relancée au besoin, avec repli sur la langue du
 * téléphone, et [diagnostic] dit ce qui ne va pas (affiché quand on règle la voix dans la voiture).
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
            override fun onDone(id: String?) = rendre(id)
            @Deprecated("Remplacé par onError(id, code)") override fun onError(id: String?) = rendre(id)
            override fun onError(id: String?, code: Int) { Log.w("LaWatture", "Voix : erreur $code"); rendre(id) }
        })
        prete = true; attente?.let { parler(it) }; attente = null
    }
    private fun rendre(id: String?) { if (id == dernier) audio?.abandonAudioFocusRequest(focus) }      // pas si une autre annonce a pris la suite
    /** Relance la synthèse si elle n'a pas démarré ou a décroché (pas plus d'une fois toutes les 15 s). */
    private fun relancer() {
        if (SystemClock.elapsedRealtime() - lance < 15_000) return
        runCatching { tts.shutdown() }; tts = creer()
    }
    fun dire(texte: String, alerte: Boolean) {
        if (mode == "muet" || mode == "alertes" && !alerte) return
        if (prete) parler(texte) else { attente = texte; relancer() }
    }
    private fun parler(t: String) {
        dernier = "lw${n++}"; audio?.requestAudioFocus(focus)
        val r = runCatching { tts.speak(t, TextToSpeech.QUEUE_FLUSH, Bundle(), dernier) }.getOrDefault(TextToSpeech.ERROR)
        if (r != TextToSpeech.SUCCESS) {                    // service décroché : relancé, l'annonce part dès qu'il est prêt
            audio?.abandonAudioFocusRequest(focus); echec("Synthèse vocale du téléphone déconnectée, relance en cours")
            attente = t; relancer()
        }
    }
    /** Annonce d'essai (réglage de la voix dans la voiture) ; renvoie le problème éventuel. */
    fun essayer(texte: String): String? { if (mode != "muet") dire(texte, true); return diagnostic }
    /** Vrai pendant une annonce : l'info trafic attend la fin d'une consigne plutôt que de la couper. */
    val parle: Boolean get() = prete && runCatching { tts.isSpeaking }.getOrDefault(false)
    fun taire() { attente = null; if (prete) runCatching { tts.stop() }; audio?.abandonAudioFocusRequest(focus) }
}
