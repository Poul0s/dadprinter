# Keep readable stack traces for troubleshooting on real devices
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod

# Keep IPP/IPPS client (de.gmuth:ipp-client) intact under R8
-keep class de.gmuth.** { *; }
-dontwarn de.gmuth.**

# Keep JmDNS mDNS printer discovery library intact under R8
-keep class javax.jmdns.** { *; }
-dontwarn javax.jmdns.**
-dontwarn org.slf4j.**
-dontwarn java.awt.**
-dontwarn javax.naming.**

# Keep DadPrinter enums used with valueOf/name (DataStore, Intent extras)
-keepclassmembers enum com.dadprinter.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Glance widget & entry points explicitly
-keep class com.dadprinter.app.widget.DadPrinterWidget { *; }
-keep class com.dadprinter.app.widget.DadPrinterWidgetReceiver { *; }
