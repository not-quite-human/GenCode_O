# İskelet aşamasında release için minify kapalıdır; açıldığında bu kurallar başlangıç noktasıdır.

# Ktor / SLF4J / JVM'e özgü sınıflar Android'de yoktur
-dontwarn java.lang.management.**
-dontwarn org.slf4j.**
-dontwarn io.ktor.**

# OkHttp isteğe bağlı sağlayıcılar
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
