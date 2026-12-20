# The Rust library looks these up by name through JNI; R8 must not rename them.
-keep class com.videocompressor.app.NativeBridge { *; }
-keep interface com.videocompressor.app.ProgressListener { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
