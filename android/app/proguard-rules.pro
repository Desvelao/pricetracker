# ML Kit builds its internals through a component registry (lambdas + reflection). R8 breaks it in release builds:
# BarcodeScanning.getClient threw a NullPointerException when the scanner opened.
-keep class com.google.mlkit.** { *; }
-keep class com.google.firebase.components.** { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar { *; }
-keep class com.google.android.gms.internal.mlkit_vision_** { *; }
-dontwarn com.google.mlkit.**

# WorkManager creates the worker by class name (reflection) in the sync flavour.
-keep class app.example.pricetracker.SyncWorker { <init>(...); }
