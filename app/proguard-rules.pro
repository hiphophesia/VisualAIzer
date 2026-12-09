# Reglas de ProGuard para VisualizerStudio
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class com.visualizerstudio.model.**$$serializer { *; }
-keepclassmembers class com.visualizerstudio.model.** {
    *** Companion;
}
