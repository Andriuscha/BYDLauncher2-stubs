# ===================================================================
# Сохраняем IPC-класс BinderCursor для работы с DiCarServer (BYD)
# ===================================================================

# Сохраняем целиком пакет com.byd.spi.ipc.cursor и все его внутренние классы
-keep class com.byd.spi.ipc.cursor.** { *; }
-keepclassmembers class com.byd.spi.ipc.cursor.** { *; }

# Сохраняем атрибуты вложенности
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod