-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# JNI entry points must keep their class/member names so the native
# libraries (Rust wboard_core, whisper.cpp wboard_whisper) can bind by name.
-keep class com.wboard.ime.bridge.WBoardRust { *; }
-keep class com.wboard.ime.voice.WhisperEngine { *; }
