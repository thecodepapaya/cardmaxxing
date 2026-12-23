# R8 keep rules for the release build (full mode, with resource shrinking).
#
# Most rules come from the libraries' own consumer rules, merged automatically (see
# build/outputs/mapping/release/configuration.txt for the full set):
#   - Room 3: keeps the generated *_Impl database and DAO constructors it creates by reflection.
#   - SQLCipher: keeps net.zetetic.database.** and its JNI descriptors (repeated below).
#   - kotlinx-serialization: keeps the generated serializers of @Serializable classes (API models, catalog and
#     template models in core-model, navigation routes) and their companion serializer() lookups.
#   - WorkManager: keeps ListenableWorker constructors, created by class name.
#   - ML Kit GenAI and Play services: their own rules.
# Activities, the receiver and the Application come from the manifest and are kept by AAPT's rules.

# SQLCipher's native code calls back into these classes by name. Its AAR ships the same rule; keeping it here
# means a library update that drops it cannot break opening the encrypted database.
-keep,includedescriptorclasses class net.zetetic.database.** { *; }
-keepclassmembers class net.zetetic.database.** { native <methods>; }

# Readable crash stack traces (line numbers, through the mapping file) without shipping source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
