# Keep kotlinx.serialization serializers and Salk domain models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.binarybears.salk.**$$serializer { *; }
-keepclassmembers class com.binarybears.salk.** {
    *** Companion;
}
-keepclasseswithmembers class com.binarybears.salk.** {
    kotlinx.serialization.KSerializer serializer(...);
}
