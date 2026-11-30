package com.example.lecteurecran

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var statut: TextView
    private lateinit var boutonBulle: Button
    private lateinit var boutonReglages: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val d = resources.displayMetrics.density
        val pad = (24 * d).toInt()

        val colonne = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val titre = TextView(this).apply {
            text = "Lecteur d'écran"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF111827.toInt())
        }
        statut = TextView(this).apply {
            textSize = 15f
            setPadding(0, pad / 3, 0, pad / 2)
        }
        val aide = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFF374151.toInt())
            setLineSpacing(0f, 1.15f)
            text = "• Touchez la bulle : les zones de texte sont surlignées.\n" +
                "• Touchez une zone pour l'entendre, retouchez-la pour arrêter.\n" +
                "• Retouchez la bulle pour quitter ce mode.\n" +
                "• Glissez la bulle sur la croix en bas de l'écran pour la fermer. " +
                "Pour la rouvrir, touchez simplement l'icône de l'appli.\n\n" +
                "Tout fonctionne sans connexion : aucun texte ne quitte le téléphone."
        }
        boutonBulle = Button(this).apply {
            setOnClickListener {
                val service = LireService.instance
                if (service != null) {
                    if (service.bulleVisible()) service.fermerBulle() else service.afficherBulle()
                }
                majEtat()
            }
        }
        boutonReglages = Button(this).apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val credits = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, pad, 0, 0)
            text = "Voix : « siwis » (Université d'Édimbourg, licence CC BY 4.0), " +
                "modèle Piper, exécuté par sherpa-onnx (Apache 2.0)."
        }

        colonne.addView(titre)
        colonne.addView(statut)
        colonne.addView(aide)
        colonne.addView(boutonBulle)
        colonne.addView(boutonReglages)
        colonne.addView(credits)

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(colonne)
        })
    }

    override fun onResume() {
        super.onResume()
        // Si le service tourne, ouvrir l'appli suffit à ramener la bulle.
        LireService.instance?.afficherBulle()
        majEtat()
    }

    private fun majEtat() {
        val service = LireService.instance
        if (service != null) {
            statut.text = "● Service actif"
            statut.setTextColor(0xFF15803D.toInt())
            boutonBulle.visibility = View.VISIBLE
            boutonBulle.text = if (service.bulleVisible()) "Masquer la bulle" else "Afficher la bulle"
            boutonReglages.text = "Réglages d'accessibilité"
        } else {
            statut.text = "● Service désactivé : activez-le dans les réglages d'accessibilité."
            statut.setTextColor(0xFFB45309.toInt())
            boutonBulle.visibility = View.GONE
            boutonReglages.text = "Activer le service"
        }
    }
}
