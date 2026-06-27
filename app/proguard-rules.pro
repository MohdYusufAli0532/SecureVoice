# ────────────────────────────────────────────────────────────────────────
# SecureVoice — ProGuard / R8 rules for release builds
# ────────────────────────────────────────────────────────────────────────

# ── Crypto classes: obfuscate names but keep internal structure ──────────
# R8 renames these classes so reverse-engineering is harder. We keep the
# method signatures intact because they are called reflectively by
# javax.crypto infrastructure.

-keepclassmembers class com.securevoice.crypto.KeyManager {
    public *;
}

-keepclassmembers class com.securevoice.crypto.AudioEncryptionManager {
    public *;
}

-keepclassmembers class com.securevoice.crypto.SecureString {
    public *;
}

-keepclassmembers class com.securevoice.crypto.PassphraseValidator {
    public *;
}

# ── Security utilities ──────────────────────────────────────────────────
-keepclassmembers class com.securevoice.security.RootDetector {
    public *;
}

-keepclassmembers class com.securevoice.security.SecurityUtils {
    public *;
}

# ── Firebase Realtime Database model classes ────────────────────────────
# Firebase RTDB uses reflection to serialize/deserialize data classes.
-keepclassmembers class com.securevoice.signaling.CallRequest {
    *;
}

# ── JCA / JCE (Java Crypto Architecture) ────────────────────────────────
# Keep all javax.crypto and java.security classes used for PBKDF2, AES-GCM.
-keep class javax.crypto.** { *; }
-keep class java.security.** { *; }
-keep class javax.crypto.spec.** { *; }

# ── Coroutines ──────────────────────────────────────────────────────────
# Keep coroutine internals for proper stacktraces in crash reports.
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# ── Material Design components ──────────────────────────────────────────
-keep class com.google.android.material.** { *; }

# ── Navigation component ───────────────────────────────────────────────
-keepnames class androidx.navigation.fragment.NavHostFragment

# ── General Android rules ──────────────────────────────────────────────
# Keep Parcelable implementations (for Intent extras).
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}

# Keep Serializable classes.
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# ── Strip logging in release builds ─────────────────────────────────────
# Remove Log.d and Log.v calls from release APK (keep Log.e and Log.w).
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}

# ── Prevent key material from appearing in stack traces ─────────────────
# Obfuscate line numbers (but keep a mapping file for crash reports).
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable
