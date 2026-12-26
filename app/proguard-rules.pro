# LSPosed 通过 assets/xposed_init 按类名加载入口，混淆后必须保留原名。
-keep class dev.bcbcoloros.ModuleEntry { *; }

# 清单组件由默认规则保留；这里再固定模块内部互相调用的入口，避免 hook 回调被裁掉。
-keep class dev.bcbcoloros.** { *; }

-dontwarn de.robv.android.xposed.**
-keep class de.robv.android.xposed.** { *; }

-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature
