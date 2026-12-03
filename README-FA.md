# پروژه Tvm Android WebView

- نام نمایشی برنامه: **Tvm**
- شناسه: `com.tadvine.tvm`
- حداقل نسخه: Android 9 (API 28)
- آیکون: لوگوی ارسالی Live TV Channel
- ساخت APK: GitHub Actions

## روش پیشنهادی (بدون نیاز به اکشن استخراج ZIP)

1. این ZIP را روی گوشی یا کامپیوتر استخراج کنید.
2. تمام محتویات استخراج‌شده، شامل پوشه‌های `app` و `.github` و فایل‌های Gradle را در ریشه مخزن GitHub قرار دهید.
3. Commit کنید.
4. به تب Actions بروید و `Build Tvm Android APK` را اجرا کنید.
5. بعد از سبز شدن اجرا، Artifact با نام `Tvm-Android-APK` را دانلود کنید. فایل `app-debug.apk` داخل ZIP دانلودی است.

## اگر می‌خواهید ZIP را داخل مخزن آپلود کنید و GitHub آن را استخراج کند

1. فایل ZIP پروژه را با نام دقیق `tvm-source.zip` در ریشه مخزن قرار دهید.
2. فایل `.github/workflows/build-apk.yml` را نیز باید جداگانه در مسیر مخزن قرار دهید تا GitHub اصلاً Workflow را بشناسد. (Workflow داخل ZIP به‌تنهایی قابل اجرا نیست؛ GitHub باید ابتدا فایل Workflow را در مخزن ببیند.)
3. اجرای Workflow، `tvm-source.zip` را با دستور `unzip` استخراج و سپس APK را می‌سازد.

روش اول ساده‌تر است و نیازی به نگهداری ZIP داخل مخزن ندارد.
