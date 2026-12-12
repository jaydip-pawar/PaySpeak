# PaySpeak R8 / ProGuard Rules

# Keep ONNX Runtime JNI classes/methods invoked from libonnxruntime4j_jni.so
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep AndroidSVG classes
-keep class com.caverock.androidsvg.** { *; }
-dontwarn com.caverock.androidsvg.**

# Keep Room entities, DAOs, and database classes
-keep class com.pp.payspeak.database.** { *; }
-keep class com.pp.payspeak.model.** { *; }

# Keep WorkManager workers instantiated by reflection
-keep class com.pp.payspeak.services.ServiceWatchdogWorker { *; }
-keep class com.pp.payspeak.services.SetupReminderWorker { *; }
-keep class com.pp.payspeak.services.PaymentAnnouncementWorker { *; }

# Preserve line numbers for readable crash diagnostics
-keepattributes SourceFile,LineNumberTable
