# Keep rules for kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.sunflower.pinpic.data.remote.dto.**$$serializer { *; }
-keepclassmembers class com.sunflower.pinpic.data.remote.dto.** {
    *** Companion;
}
-keepclasseswithmembers class com.sunflower.pinpic.data.remote.dto.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Retrofit / OkHttp generic signatures
-keepattributes Signature
-keepattributes Exceptions
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn retrofit2.**

# Keep Room entities & DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**
