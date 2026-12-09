# Reglas de ProGuard para VisualizerStudio
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class com.visualizerstudio.model.**$$serializer { *; }
-keepclassmembers class com.visualizerstudio.model.** {
    *** Companion;
}

# T10 (Fase 1): kotlinx-serialization necesita Signature para los tipos
# genéricos de las clases @Serializable (p. ej. List<Layer> en Project).
-keepattributes Signature

# Reglas ML Kit y androidsvg: NO activas. Los AAR de ML Kit ya traen sus
# propias reglas de consumidor; estas solo se activan si la segmentación
# o el render de SVG fallan en una release con minify (validar en CI y
# en dispositivo, ver informe de la Fase 1).
# -keep class com.google.mlkit.vision.segmentation.** { *; }
# -keep class com.google.mlkit.vision.common.** { *; }
# -keep class com.caverock.androidsvg.** { *; }
