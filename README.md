# LeafMeme

Bibliothèque Android d'**images de mèmes** de Pierre, triée comme il veut.
Pas de vidéo ni de GIF animé : c'est le territoire de LeafGIF.

## Fonctions (0.2.0)

- Import d'images (une, plusieurs, ou partage depuis une autre application vers LeafMeme).
- Grille visuelle dense avec vraies miniatures, recherche (nom, étiquettes, textes), favoris.
- Catégories colorées créables, renommables, supprimables ; tri libre (mon ordre, date, nom, favoris).
- Renommer, étiquettes, plein écran avec zoom (pincer, double-touche pour revenir).
- Partage en un toucher, copie, ouvrir ailleurs, corbeille récupérable.
- Création de mème : texte haut/bas sur une image choisie (taille et couleur réglables),
  ajouté comme nouvelle image sans modifier l'original.
- Idées texte de l'ancienne version conservées (migration sans perte, ancienne clé intacte)
  et nouvelles idées ajoutables dans l'onglet Idées.
- Couleurs propres à LeafMeme : palette signature Soleil (jaune/orange), autres palettes,
  clair/sombre/automatique, accent libre, réglages persistés.
- Export/import de l'organisation en JSON (catégories, noms, favoris, étiquettes, idées).
  Les fichiers images d'origine ne sont jamais déplacés ni modifiés.
- Journal de crash lisible dans les Réglages.

## Technique

- Kotlin / Jetpack Compose, données locales (SharedPreferences), aucun compte, hors ligne.
- GitHub Actions : tests unitaires + APK Debug + APK Release (non signée) sur `main`,
  les branches `feature/**` et les Pull Requests.
- Signature Debug de CI non stable : installer par-dessus l'ancienne version,
  ne jamais désinstaller pour tester (données locales).

## Améliorations d'interface et fonctions ajoutées

- Accueil clair : recherche en haut, catégories à toucher en haut, grille dense
  portrait/paysage, densité réglable (dense/normale/grande), taille de texte réglable.
- Favoris, récents, historique d'ouverture, bouton aléatoire, statistiques simples.
- Appui long : sélection multiple (favoris, ranger dans une catégorie, partager
  plusieurs images, corbeille), annuler après mise à la corbeille, restauration.
- Sous-catégories (dossier parent), étiquettes, note personnelle par mème.
- Création : modèles de texte, taille, couleur, épaisseur du contour, brouillon enregistré.
- Plein écran : zoom pincer, double-touche, défilement vertical (glisser ou boutons).
- Doublons : recherche par empreinte/adresse, copies en trop à la corbeille.
- Sauvegarde automatique locale de l'organisation à chaque changement ;
  export/import complet JSON (réglages inclus).
- Mode calme, écran de chargement au texte éditable, écran d'erreur lisible,
  journal de crash dans les Réglages.
