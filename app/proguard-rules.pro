# ===== قواعد R8 لتطبيق DreamTV =====
# أرقام الأسطر لتقارير الأعطال (بدون أسماء الملفات الأصلية)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute x
# Gson يعتمد على أسماء الحقول والأنواع العامة
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class * extends com.google.gson.reflect.TypeToken
-keep class com.google.gson.reflect.TypeToken { *; }
# كلاسات التطبيق: أسماؤها تتشوّش، لكن حقولها وبانياتها تبقى (لقراءة ردود اللوحة والحفظ)
-keepclassmembers class com.mytv.player.** {
    <fields>;
    <init>(...);
}
-keepclassmembers enum com.mytv.player.** { *; }
# مكتبات
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn okhttp3.internal.platform.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class org.jellyfin.** { *; }
-keep public class * extends com.bumptech.glide.module.AppGlideModule
-keep class com.bumptech.glide.GeneratedAppGlideModuleImpl { *; }
