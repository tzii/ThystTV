# Rules for the full flavor's Google libraries (see app/build.gradle.kts).

# ML Kit registers its components by reflection; R8 in AGP 9 strips them otherwise.
-keep class com.google.mlkit.nl.languageid.** { *; }
-keep class com.google.mlkit.nl.translate.NaturalLanguageTranslateRegistrar { *; }
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar { *; }
