# SQLCipher's native code calls back into its Java classes by name (JNI); R8 must not rename or drop them.
-keep class net.zetetic.database.** { *; }
-keepclassmembers class net.zetetic.database.** { native <methods>; }
