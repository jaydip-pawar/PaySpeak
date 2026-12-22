# PaySpeak R8 / ProGuard Rules

# Preserve generic signatures, annotations, inner classes, and line numbers for ONNX, Room, Coroutines & diagnostics
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*

# Keep ONNX Runtime JNI classes/methods invoked from libonnxruntime4j_jni.so
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep PaySpeak native libopus + Sonic JNI bridge (symbol names match payspeak_opus_jni.c)
-keep class com.pp.payspeak.core.speech.voicepack.OpusNativeDecoder {
    native <methods>;
    *;
}

# Keep Room entities, DAOs, and database classes
-keep class com.pp.payspeak.database.** { *; }
-keep class com.pp.payspeak.model.** { *; }

# Keep WorkManager workers & InputMergers instantiated by reflection (work-runtime 2.9.1 consumer rules omit <init>!)
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.InputMerger {
    public <init>();
}
-keep class com.pp.payspeak.services.ServiceWatchdogWorker { *; }
-keep class com.pp.payspeak.services.PaymentAnnouncementWorker { *; }
-keep class com.pp.payspeak.services.ModelSyncWorker { *; }
-keep class com.pp.payspeak.services.FeedbackUploadWorker { *; }
-keep class com.pp.payspeak.services.PassExpiryWatchdogWorker { *; }
-keep class com.pp.payspeak.services.MerchantStatsUploadWorker { *; }

# Keep custom View constructors invoked by LayoutInflater reflection
-keepclassmembers class com.pp.payspeak.ui.components.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Keep Google Mobile Ads & Google AdMob Mediation adapters (InMobi SDK + adapter)
-keep class com.google.android.gms.ads.** { *; }
-keep class com.google.ads.mediation.** { *; }
-dontwarn com.google.android.gms.ads.**
-dontwarn com.google.ads.mediation.**
-keep class com.inmobi.** { *; }
-dontwarn com.inmobi.**

# Keep Google Play Billing, Play In-App Updates, and Media3 hooks
-keep class com.android.billingclient.api.** { *; }
-dontwarn com.android.billingclient.**
-keep class com.google.android.play.core.appupdate.** { *; }
-keep class com.google.android.play.core.install.** { *; }
-dontwarn com.google.android.play.core.**
-dontwarn androidx.media3.**
