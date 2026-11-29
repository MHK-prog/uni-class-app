# یونی کلاس (UniClass) برای اندروید

یونی کلاس (UniClass) یک برنامهٔ بومی Kotlin و Jetpack Compose است و سایت را در WebView باز نمی‌کند. فونت وزیر داخل برنامه است و درس‌ها، زمان‌ها، یادداشت‌ها، پیوندها، رویدادها و تنظیمات را روی دستگاه نگه می‌دارد. از منوی برنامه می‌توانید زنگ هشدار کلاس‌ها را روشن کنید و زمان یادآوری را انتخاب کنید.

The minimum Android version is Android 7 (API 24). GitHub Actions builds and signs a release APK on pushes to `main`. Configure these repository Actions secrets:

- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

برای بررسی فایل‌های آموزشیار داخل پوشهٔ Downloads، از ریشهٔ مخزن دستور `.\scripts\report-amozeshyar-import.ps1` را در PowerShell اجرا کنید. گزارش هر PDF و MHT در پوشهٔ موقت ویندوز ذخیره می‌شود. اجرای محلی به JDK 17، Android SDK 35 و دسترسی Gradle به مخزن‌های وابستگی نیاز دارد. تست حفظ اطلاعات هم پیش از ساخت هر APK در GitHub Actions اجرا می‌شود.

The web version remains in the repository root and continues to deploy through GitHub Pages. The APK is built from the native Android project.

To move existing data from an older WebView APK, export its JSON backup before installing this native version, then use Settings → Load backup. The native app uses its own local storage and cannot read the old WebView's private browser storage directly.
