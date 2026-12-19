# kotlinx.serialization ships its own rules. Keep names of @Serializable classes' companions only.
-keepattributes *Annotation*, InnerClasses

# Native code in LiteRT-LM calls these classes by name, and the library ships no rules of its own.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.android.play.core.**
-dontwarn com.google.android.gms.tasks.**
# WorkManager (Improve.kt) opens its Room database by class name; without these the release build crashes at launch.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
