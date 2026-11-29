# Urgent Ring R8 rules (release: isMinifyEnabled + isShrinkResources).
#
# Most libraries ship their own consumer rules inside the AAR and need nothing here:
# - Room 2.6 keeps every RoomDatabase subclass's no-arg constructor (it loads AppDatabase_Impl by
#   name). Entities and DAOs are used only from the generated code, so they need no rule.
# - WorkManager keeps ListenableWorker subclasses' (Context, WorkerParameters) constructor
#   (AutoLocationWorker, FamilyPollWorker are created by class name).
# - DataStore Preferences keeps its shaded protobuf-lite message fields.
# - Play Billing keeps its AIDL service interfaces.
# - Activities, services, receivers and the tile in AndroidManifest.xml (including zxing's
#   com.journeyapps.barcodescanner.CaptureActivity) are kept by AAPT's generated rules.
# - Enum values()/valueOf() (MissKind.valueOf in AutoLocationWorker) are kept by
#   proguard-android-optimize.txt.
#
# Reflection in this app is only on framework classes, which R8 never renames:
# OemCompat calls the hidden AppOpsManager.checkOpNoThrow(int,int,String), and
# WhatsAppCallListener reads Notification extras (PendingIntent, Person) via BundleCompat.
# JSON is parsed by hand with org.json (backend/ApiModels.kt, FamilyApi.kt, family payloads):
# no reflective (de)serialisation, so no model classes need keeping.

# Room: belt and braces for the database class it instantiates by name
# (Room.databaseBuilder looks up "<package>.AppDatabase_Impl").
-keep class com.dndbypass.urgentring.data.AppDatabase_Impl { <init>(); }

# Tink (Family v2): only com.google.crypto.tink.subtle.X25519 is used, by direct calls, so R8
# may shrink the rest. Tink's unused parts reference optional libraries that are not on the
# classpath (Google HTTP client for KeysDownloader, Joda time, annotation-only artifacts);
# without these, R8 stops with "Missing class" errors. They are never loaded at runtime.
-dontwarn com.google.api.client.http.**
-dontwarn org.joda.time.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn org.checkerframework.**
