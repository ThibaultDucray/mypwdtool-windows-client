# kotlinx.serialization: R8 needs to keep the compiler-generated $$serializer companions and
# their KSerializer factory methods for every @Serializable class under our own package (see
# RelayModels.kt, SyncModels.kt, NativeHostWire.kt, BackupModels.kt) — without these, serialized
# fields get renamed inconsistently between what's written and what's read back.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class fr.tducray.mypwdtool.**$$serializer { *; }
-keepclassmembers class fr.tducray.mypwdtool.** {
    *** Companion;
}
-keepclasseswithmembers class fr.tducray.mypwdtool.** {
    kotlinx.serialization.KSerializer serializer(...);
}
