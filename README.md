# Lecteur d'écran

Appli Android : une bulle discrète flotte au-dessus des autres applications.
Touchez-la pour surligner les zones de texte de l'écran, touchez une zone pour l'entendre
(retouchez-la pour arrêter), retouchez la bulle pour quitter ce mode.

- **Fermer la bulle** : glissez-la sur la croix qui apparaît en bas de l'écran.
- **La rouvrir** : touchez l'icône de l'appli (pas besoin de repasser par les réglages).
- **Voix** : voix française naturelle embarquée, qui fonctionne hors ligne (voir ci-dessous).
  Si elle ne peut pas se charger, l'appli utilise la synthèse vocale du téléphone.
- **Vie privée** : l'appli n'a aucune permission réseau et aucune bibliothèque de mesure.

## Compiler

L'APK est compilé par GitHub Actions à chaque envoi (onglet *Actions*, artefact `lecteur-ecran-apk`).
Le workflow télécharge pendant la compilation :

- les bibliothèques natives de [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 1.12.20 (Apache 2.0), architectures `arm64-v8a` et `x86_64` ;
- la voix Piper `fr_FR-siwis-medium`.

Pour compiler à la main, reproduire ces deux téléchargements dans `app/src/main/jniLibs/` et
`app/src/main/assets/voix/` (voir `.github/workflows/build.yml`), puis `gradle assembleDebug`.

## Installer

1. Installer l'APK, puis ouvrir « Lecteur d'écran ».
2. Appuyer sur le bouton de réglages d'accessibilité et activer le service.
3. Android 13+ : si l'option est grisée, *Infos de l'appli > ⋮ > Autoriser les réglages restreints*.

Si le service s'éteint (par exemple après un « Forcer l'arrêt »), Android le désactive : il faut le
réactiver dans les réglages. Pour éviter cela, fermez la bulle avec la croix plutôt que de forcer l'arrêt.

## Crédits

- Voix « siwis » : University of Edinburgh, jeu de données SIWIS, licence CC BY 4.0, modèle Piper.
- Moteur : sherpa-onnx (Xiaomi Corporation, Apache 2.0), `Tts.kt` en provient.
