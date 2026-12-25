# Keep JNI native methods and classes referenced from native C++ code
-keep class com.neptype.voice.engine.NativeTranscribeEngine { *; }
-keep class com.neptype.voice.engine.NativeTranscribeResult { *; }
-keep class com.neptype.voice.engine.NativeModelInfo { *; }
-keep interface com.neptype.voice.engine.ModelOptimizeProgressListener { *; }

# Keep Android components declared in AndroidManifest.xml
-keep public class com.neptype.voice.NepTypeApplication
-keep public class com.neptype.voice.MainActivity
-keep public class com.neptype.voice.intent.** { *; }
-keep public class com.neptype.voice.service.** { *; }
