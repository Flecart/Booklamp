# Room, OkHttp and kotlinx.serialization ship their own R8 rules; add app rules here only when a release build needs them.

# Readable stack traces from release builds.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
