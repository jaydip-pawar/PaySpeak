# PaySpeak R8 / ProGuard Rules

# Keep ONNX Runtime JNI classes/methods invoked from libonnxruntime4j_jni.so
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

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

# Keep Google Play Billing, Play In-App Updates, Media3, AppLovin MAX, and InMobi mediation SDK classes
-keep class com.android.billingclient.** { *; }
-dontwarn com.android.billingclient.**
-keep class com.google.android.play.core.appupdate.** { *; }
-keep class com.google.android.play.core.install.** { *; }
-dontwarn com.google.android.play.core.**
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class com.applovin.** { *; }
-dontwarn com.applovin.**
-keep class com.inmobi.** { *; }
-dontwarn com.inmobi.**

# Preserve line numbers for readable crash diagnostics
-keepattributes SourceFile,LineNumberTable
