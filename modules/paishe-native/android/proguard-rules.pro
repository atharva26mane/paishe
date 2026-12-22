# PdfBox-Android (statement import). It ships its own keep rules; its optional JPEG2000 decoder isn't included.
-dontwarn com.gemalto.jp2.**
# Crypto for password-locked PDFs: providers are looked up by name, so keep BouncyCastle whole.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
