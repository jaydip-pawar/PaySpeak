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
-keep class com.pp.payspeak.services.ModelSyncWorker { *; }
-keep class com.pp.payspeak.services.FeedbackUploadWorker { *; }
-keep class com.pp.payspeak.services.PassExpiryWatchdogWorker { *; }

# Keep Google Play Billing and Media3 classes
-keep class com.android.billingclient.** { *; }
-dontwarn com.android.billingclient.**
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Preserve line numbers for readable crash diagnostics
-keepattributes SourceFile,LineNumberTable
