# ==============================================================================
# TT66YY R8 / ProGuard 规则：开启全量字节码压缩、内联与树摇优化，同时保留可读堆栈
# ==============================================================================

# 保留源码行号、泛型签名与可读类名（供设置页第 4 项崩溃日志直接排障）
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-dontobfuscate

# kotlinx.serialization
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.tt66yy.reader.**$$serializer { *; }
-keepclassmembers class com.tt66yy.reader.** {
    *** Companion;
}
-keepclasseswithmembers class com.tt66yy.reader.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room 实体、DAO 与数据库实现类
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.tt66yy.reader.data.local.** { *; }

# Jsoup / OkHttp / Okio 可选依赖容错
-dontwarn org.jsoup.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
