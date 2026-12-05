# TipsTopNetwork desktop — ProGuard rules for the release build.
#
# OkHttp ships optional platform integrations (Android, Conscrypt, OpenJSSE,
# BouncyCastle JSSE) whose classes do not exist on a desktop JVM. ProGuard
# treats their unresolved references as fatal; they are never loaded at
# runtime on Windows, so silence those warnings specifically.
-dontwarn android.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontnote
