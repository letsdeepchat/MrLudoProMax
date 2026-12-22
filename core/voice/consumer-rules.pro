# WebRTC calls back into its Java classes by name from native code.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
