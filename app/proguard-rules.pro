# kotlinx.serialization: generierte Serializer der @Serializable-Klassen behalten.
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

# BouncyCastle wird nur über die Lightweight-API direkt genutzt (keine Reflexion),
# einige optionale Klassen fehlen aber auf Android.
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

# Release ohne Debug-Logs: Log.v und Log.d fallen weg (Info, Warnungen und Fehler bleiben). R8 entfernt nur den Aufruf –
# Argumente mit Seiteneffekten blieben erhalten (es gibt keine), unbenutzte Texte fallen mit weg.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# LiteRT (Sticker freistellen, cutout.SubjectSegmenter): Der native Teil ruft Java-Klassen der Laufzeit auf.
-keep class org.tensorflow.lite.** { *; }
