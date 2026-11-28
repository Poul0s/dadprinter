# Keep IPP client & JmDNS classes intact for release builds
-keep class de.gmuth.ipp.** { *; }
-keep class javax.jmdns.** { *; }
-dontwarn javax.jmdns.**
-dontwarn org.slf4j.**
