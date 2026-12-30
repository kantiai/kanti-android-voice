-dontwarn org.jspecify.annotations.**
-dontwarn com.google.re2j.**
-dontwarn java.net.http.**
# Readable crash reports from people who open an issue.
-keepattributes SourceFile,LineNumberTable
# PdfBox optional public-key encryption and signature classes. We never sign or open protected documents.
-dontwarn org.bouncycastle.**
# No image rendering. JPXFilter's optional JPEG 2000 decoder is absent.
-dontwarn com.gemalto.jp2.JP2Decoder
