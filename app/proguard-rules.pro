# 纯平台 API，release 混淆只需保留入口与 Service 名字（manifest 里按类名反射构造）。
-keep class com.duan.lynkmusic.PlayerService { *; }
-keep class com.duan.lynkmusic.MainActivity { *; }
-keepclassmembers class com.duan.lynkmusic.PlayerService$Listener { *; }
