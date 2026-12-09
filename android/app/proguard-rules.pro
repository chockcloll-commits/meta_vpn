# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# ---------------------------------------------------------------------------
# Meta VPN — R8 keep rules (added 2026-12-09, APK-size pass).
# minifyEnabled + shrinkResources are ON for both debug and release, so
# anything reached by reflection, JNI, the manifest, or the Capacitor
# bridge must be kept explicitly — R8 cannot see those references.
# RISK: a missing rule here fails at BUILD time in CI (usually) but a
# wrongly-stripped reflective call can also fail only at RUNTIME, so the
# real-device test on the owner's phone is the final proof. When in
# doubt this file errs on keeping whole packages rather than single
# classes.
# ---------------------------------------------------------------------------

# Keep annotations R8 needs to see at runtime (Capacitor's @PluginMethod
# / @CapacitorPlugin, @Keep, etc.) and generic signatures.
-keepattributes *Annotation*, Signature, Exceptions, InnerClasses, EnclosingMethod

# --- Our own code: keep everything ---------------------------------------
# MainActivity, MetaVpnPlugin, MetaVpnService, MetaVpnBootReceiver,
# SystemBarsPlugin, ConfigTranslator and every helper in the package.
# The service + receiver are manifest entry points; the plugins are
# registered by class from MainActivity and their @PluginMethod methods
# are invoked by Capacitor via reflection; ConfigTranslator is called
# from the service. Keeping the whole package is the safe call — it is
# small (a few classes) and the size win comes from the libraries, not
# from shrinking our own code.
-keep class com.meta.vpn.** { *; }

# --- gomobile JNI bridge --------------------------------------------------
# Generated Java for the xray AAR (com.meta.vpn.xray.xraymobile.XrayPoint,
# SocketProtector). Its methods are called from MetaVpnService AND from
# Go-side JNI (native method names/signatures must survive exactly).
-keep class com.meta.vpn.xray.** { *; }

# --- gobind runtime ---------------------------------------------------------
# go.seq.* is the Java side of the gobind bridge (Seq/Ref/Proxy). It is
# tiny and reached from the generated XrayPoint code; keep it whole —
# if R8 stripped its internals the tunnel bridge would die at runtime
# with no build error.
-keep class go.seq.** { *; }

# --- Native methods everywhere --------------------------------------------
# Any native method (incl. gomobile's) must keep its exact name/signature.
-keepclasseswithmembernames class * {
    native <methods>;
}

# --- Capacitor ------------------------------------------------------------
# Core bridge + plugin loading are reflection-driven (plugin classes are
# instantiated by name from capacitor.plugins.json / @CapacitorPlugin).
-keep class com.getcapacitor.** { *; }
-keepclassmembers class * extends com.getcapacitor.Plugin {
    @com.getcapacitor.PluginMethod <methods>;
}
# WebView JS bridge interface used by Capacitor.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# --- Capacitor plugins ----------------------------------------------------
# Push notifications (the only @capacitor/* plugin in package.json):
# loaded by class name from capacitor.plugins.json; its FCM service is a
# manifest entry point.
-keep class com.capacitorjs.plugins.pushnotifications.** { *; }
# Firebase (FCM transport underneath the push plugin) ships its own
# consumer ProGuard rules; keep its entry points as belt-and-braces.
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**

# --- org.json ---------------------------------------------------------------
# ConfigTranslator builds/parses Xray JSON configs with org.json; the
# classes are referenced directly, but keep the package whole — it is
# small and JSON field access must not be renamed out from under the
# reflective/serialized use in the service.
-keep class org.json.** { *; }

# --- Android entry points ---------------------------------------------------
# Manifest-referenced components R8 cannot see as used.
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.app.Activity
-keep public class * extends androidx.appcompat.app.AppCompatActivity
# VpnService.Builder / Parcelable-style inner classes in our service.
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# --- AndroidX / support libs ------------------------------------------------
# Their consumer rules cover most of it; keep the splash-screen + core
# entry points that are reached from the manifest / styles.
-keep class androidx.core.splashscreen.** { *; }
-dontwarn androidx.**

# ---------------------------------------------------------------------------
# Jetpack Compose rebuild (branch compose/ui, 2026-12-09).
# Compose, Navigation, DataStore, OkHttp and Firebase ship their own
# consumer ProGuard rules — R8 applies those automatically. What is added
# here is only what those rules do NOT cover:
#  * Gson models (the panel API DTOs): the field names ARE the JSON wire
#    names, and Gson reads them by reflection. The DTO package is inside
#    com.meta.vpn.** (kept whole above), but keep the members explicitly
#    so a future narrowing of that rule cannot silently break the API.
#  * Retrofit service interface methods (annotation-driven, reflection).
#  * DataStore Preferences serializer internals (protobuf-lite) — belt
#    and braces; DataStore's own consumer rules normally cover this.
#  * FirebaseMessagingService entry point is a manifest Service (kept by
#    the `extends android.app.Service` rule above).
# ---------------------------------------------------------------------------
-keepattributes Signature, *Annotation*, Exceptions
-keep interface com.meta.vpn.data.api.MetaApiService { *; }
-keepclassmembers class com.meta.vpn.data.api.** {
    <fields>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn com.google.firebase.messaging.**
-dontwarn androidx.datastore.**
-dontwarn androidx.compose.**
-dontwarn androidx.navigation.**
