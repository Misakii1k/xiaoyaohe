# ProGuard / R8 rules for pure native 小药盒 Android app

# Keep legacy one-shot exporter JavascriptInterface methods (removable after v1.6.0)
-keepclassmembers class com.medbox.app.nativeapp.migration.LegacyExportBridge$ExportJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep kotlinx.serialization serializers & Room entities
-keepattributes *Annotation*, InnerClasses, Signature
-keepclassmembers class com.medbox.app.nativeapp.**$$serializer { *; }
-keepclassmembers class com.medbox.app.nativeapp.** {
    *** Companion;
}

# Keep Alarm BroadcastReceivers & Services invoked by Android OS
-keep class com.medbox.app.MedicationAlarmReceiver { *; }
-keep class com.medbox.app.MedicationAlarmBootReceiver { *; }
-keep class com.medbox.app.ReminderTimeChangeReceiver { *; }
-keep class com.medbox.app.AlarmRingService { *; }
-keep class com.medbox.app.MedboxAccessibilityService { *; }
