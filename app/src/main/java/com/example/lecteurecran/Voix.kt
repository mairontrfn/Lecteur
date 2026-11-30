package com.example.lecteurecran

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Lecture à voix haute.
 *
 * Voix principale : une voix française Piper (« siwis ») embarquée dans l'APK et exécutée
 * hors ligne par sherpa-onnx. Si elle ne peut pas être chargée, on se rabat sur la synthèse
 * vocale du téléphone.
 *
 * Toutes les méthodes publiques sont à appeler depuis le thread principal.
 */
class Voix(context: Context) {

    private val ctx = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile private var moteur: OfflineTts? = null
    @Volatile private var courant: Travail? = null
    @Volatile private var libere = false

    // Voix de secours (synthèse du système), utilisée seulement si le moteur embarqué échoue.
    private var systeme: TextToSpeech? = null
    private var systemePret = false
    private var enAttente: Travail? = null

    private class Travail(val id: Long, val texte: String, val fini: (Long) -> Unit) {
        @Volatile var annule = false
        @Volatile var piste: AudioTrack? = null
    }

    init {
        // Chargement du modèle en arrière-plan : les lectures demandées entre-temps patientent
        // dans la même file.
        executor.execute { chargerMoteur() }
    }

    // ---------- API ----------

    /** Lit [texte]. [fini] est appelé avec [id] quand la lecture se termine normalement. */
    fun parler(texte: String, id: Long, fini: (Long) -> Unit) {
        arreter()
        if (libere) return
        val propre = texte.replace(Regex("\\s+"), " ").trim()
        if (propre.isEmpty()) return
        val t = Travail(id, propre, fini)
        courant = t
        try {
            executor.execute { jouer(t) }
        } catch (_: Exception) {
            courant = null
        }
    }

    fun arreter() {
        val t = courant
        courant = null
        enAttente = null
        if (t != null) {
            t.annule = true
            try {
                t.piste?.pause()
                t.piste?.flush()
            } catch (_: Throwable) {
            }
        }
        try {
            systeme?.stop()
        } catch (_: Throwable) {
        }
    }

    fun liberer() {
        libere = true
        arreter()
        try {
            systeme?.shutdown()
        } catch (_: Throwable) {
        }
        systeme = null
        try {
            executor.execute {
                try {
                    moteur?.free()
                } catch (_: Throwable) {
                }
                moteur = null
            }
            executor.shutdown()
        } catch (_: Exception) {
        }
    }

    // ---------- Moteur embarqué ----------

    private fun chargerMoteur() {
        try {
            val racine = preparerDonnees()
            val vits = OfflineTtsVitsModelConfig(
                model = "$DOSSIER/fr_FR-siwis-medium.onnx",
                tokens = "$DOSSIER/tokens.txt",
                dataDir = File(racine, "espeak-ng-data").absolutePath,
            )
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = vits,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu",
                ),
            )
            val tts = OfflineTts(assetManager = ctx.assets, config = config)

            // Cette version de la bibliothèque ne signale pas l'échec du chargement : on vérifie
            // que le pointeur natif est valide avant d'utiliser le moteur.
            val champ = OfflineTts::class.java.getDeclaredField("ptr")
            champ.isAccessible = true
            check(champ.getLong(tts) != 0L) { "modèle de voix non chargé" }

            if (libere) {
                tts.free()
                return
            }
            moteur = tts
        } catch (t: Throwable) {
            Log.e(TAG, "Voix embarquée indisponible, repli sur la voix du système", t)
            moteur = null
        }
    }

    /** Copie les données de prononciation (espeak-ng) hors de l'APK, une seule fois. */
    private fun preparerDonnees(): File {
        val racine = File(ctx.filesDir, DOSSIER)
        val marqueur = File(racine, ".pret-v1")
        if (!marqueur.exists()) {
            File(racine, "espeak-ng-data").deleteRecursively()
            copierDossier("$DOSSIER/espeak-ng-data", File(racine, "espeak-ng-data"))
            marqueur.writeText("ok")
        }
        return racine
    }

    private fun copierDossier(chemin: String, destination: File) {
        val enfants = ctx.assets.list(chemin) ?: emptyArray()
        if (enfants.isEmpty()) {
            destination.parentFile?.mkdirs()
            ctx.assets.open(chemin).use { entree ->
                destination.outputStream().use { sortie -> entree.copyTo(sortie) }
            }
        } else {
            destination.mkdirs()
            for (nom in enfants) copierDossier("$chemin/$nom", File(destination, nom))
        }
    }

    private fun creerPiste(frequence: Int): AudioTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setSampleRate(frequence)
            .build()
        val minimum = AudioTrack.getMinBufferSize(
            frequence,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        val taille = maxOf(minimum, frequence * 4) // environ une seconde d'avance
        val attributs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        return AudioTrack(
            attributs,
            format,
            taille,
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
    }

    /** Exécuté sur le thread du moteur. */
    private fun jouer(t: Travail) {
        if (t.annule || libere) return
        val m = moteur
        if (m == null) {
            handler.post { parlerSysteme(t) }
            return
        }
        var piste: AudioTrack? = null
        try {
            val frequence = m.sampleRate()
            val p = creerPiste(frequence)
            piste = p
            t.piste = p
            if (t.annule) return
            p.play()

            var ecrits = 0L
            m.generateWithCallback(text = t.texte, sid = 0, speed = 1.0f) { echantillons ->
                if (t.annule) return@generateWithCallback 0
                var position = 0
                while (position < echantillons.size && !t.annule) {
                    val n = p.write(
                        echantillons,
                        position,
                        echantillons.size - position,
                        AudioTrack.WRITE_NON_BLOCKING,
                    )
                    if (n < 0) return@generateWithCallback 0
                    if (n == 0) Thread.sleep(8) else position += n
                }
                ecrits += echantillons.size
                if (t.annule) 0 else 1
            }

            if (!t.annule) {
                // Laisse jouer la fin du tampon avant de signaler que c'est terminé.
                p.stop()
                val limite = SystemClock.uptimeMillis() + ecrits * 1000L / frequence + 3000L
                while (!t.annule && p.playbackHeadPosition < ecrits &&
                    SystemClock.uptimeMillis() < limite
                ) {
                    Thread.sleep(20)
                }
                if (!t.annule) t.fini(t.id)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Échec de la voix embarquée, repli sur la voix du système", e)
            if (!t.annule) handler.post { parlerSysteme(t) }
        } finally {
            t.piste = null
            try {
                piste?.release()
            } catch (_: Throwable) {
            }
        }
    }

    // ---------- Voix de secours (synthèse du système) ----------

    private fun parlerSysteme(t: Travail) {
        if (t.annule || libere) return
        enAttente = t
        val s = systeme
        if (s == null) {
            systeme = TextToSpeech(ctx) { statut -> handler.post { systemeInitialise(statut) } }
        } else if (systemePret) {
            lancerSysteme()
        }
    }

    private fun systemeInitialise(statut: Int) {
        val s = systeme ?: return
        if (statut != TextToSpeech.SUCCESS) return
        val r = s.setLanguage(Locale.FRENCH)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            s.setLanguage(Locale.getDefault())
        }
        s.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = termineSysteme(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) =
                termineSysteme(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = termineSysteme(utteranceId)
        })
        systemePret = true
        lancerSysteme()
    }

    private fun lancerSysteme() {
        val t = enAttente ?: return
        enAttente = null
        val s = systeme ?: return
        if (t.annule) return
        val texte = t.texte.take(TextToSpeech.getMaxSpeechInputLength() - 1)
        s.speak(texte, TextToSpeech.QUEUE_FLUSH, null, t.id.toString())
    }

    private fun termineSysteme(id: String?) {
        handler.post {
            val c = courant ?: return@post
            if (c.id.toString() == id && !c.annule) c.fini(c.id)
        }
    }

    private companion object {
        const val TAG = "LecteurEcran"
        const val DOSSIER = "voix"
    }
}
