# JNI 桥接类：包名与类名被 native 导出符号（Java_com_vnt_*）固定引用，禁止裁剪/改名
-keep class com.vnt.** { *; }
-keepclasseswithmembernames class com.vnt.** {
    native <methods>;
}