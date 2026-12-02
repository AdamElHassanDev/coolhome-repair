# Keystore / JSON / OkHttp are platform or self-describing; keep our protocol classes readable in traces.
-keepattributes SourceFile,LineNumberTable
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
