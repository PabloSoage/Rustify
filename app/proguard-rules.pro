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

-keep class com.varuna.rustify.bridge.NativeEngine { *; }
-keep class com.varuna.rustify.bridge.** { *; }
-keepclassmembers class com.varuna.rustify.bridge.** { *; }

# YoutubeDL-android
-keep class com.yausername.youtubedl_android.** { *; }
-keepclassmembers class com.yausername.youtubedl_android.** { *; }

# Jackson (Used by YoutubeDL-android, to read yt-dlp's answer into the mapper classes kept above). It
# finds their fields by their annotations, and its own enums and serializers by reflection; the rest of
# it R8 may drop: kept whole, it was 0.9 MB of the APK.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod
-keep @interface com.fasterxml.jackson.annotation.** { *; }
-keepclassmembers enum com.fasterxml.jackson.** { *; }
-keepclassmembers class com.fasterxml.jackson.databind.** { public <init>(...); }
-dontwarn com.fasterxml.jackson.databind.**
-dontwarn java.beans.**
-dontwarn org.w3c.dom.bootstrap.**

# Apache Commons (Used by YoutubeDL-android to unpack its Python): called, never looked up by name, but
# for the extra fields of a zip entry, which compress creates through their constructors.
-keepclassmembers class * implements org.apache.commons.compress.archivers.zip.ZipExtraField { public <init>(); }
-dontwarn org.apache.commons.compress.**

-dontwarn org.apache.commons.io.**

# Ktor's client (the shared module's lyrics, DJ and share requests). Its JVM utilities name
# java.lang.management to tell whether a debugger is attached, inside a catch, and log through
# SLF4J's API, whose bindings Android does not have; neither is reached on a phone.
-dontwarn java.lang.management.**
-dontwarn org.slf4j.**

# Media3 has its own consumer rules
# -keep class androidx.media3.** { *; }
# ML Kit (lyrics translation, language id, Gemini Nano for the DJ and the chat) finds its components
# by reflection: the manifest lists each ComponentRegistrar by name and ComponentDiscovery calls its
# no-argument constructor. R8 sees no caller and removed those constructors, so in the release
# build — never in debug, which is not minified — every ML Kit feature failed to start ("Could not
# instantiate …CommonComponentRegistrar" in logcat) and Gemini Nano read as "no on-device AI".
-keep class * implements com.google.firebase.components.ComponentRegistrar { public <init>(); }
