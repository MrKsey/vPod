# gomobile / Go-ядро vspherecore (Б.7)
-keep class go.** { *; }
-keep class app.vpod.core.** { *; }

# kotlinx.serialization: DTO и их сериализаторы
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class app.vpod.console.core.** {
    *** Companion;
}
-keepclasseswithmembers class app.vpod.console.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Tink (транзитивно из security-crypto, EncryptedSharedPreferences): ссылки только
# на compile-only аннотации, которых нет в runtime (missing_rules.txt от AGP).
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.CheckReturnValue
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn com.google.errorprone.annotations.RestrictedApi
-dontwarn javax.annotation.Nullable
-dontwarn javax.annotation.concurrent.GuardedBy
