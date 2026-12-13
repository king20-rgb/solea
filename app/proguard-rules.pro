# Soléa : règles R8
# Garde les noms de classes de l'app lisibles dans les rapports de plantage
-keepattributes SourceFile,LineNumberTable
-keep class com.ethan.iptv.** { *; }
# Bibliothèques (media3, coil, okio) : leurs règles sont fournies automatiquement
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
