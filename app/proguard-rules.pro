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
