# تلاش برای ساخت APK در محیط سندباکس — نتیجه و مدرک (۲۰۲۶-۱۲-۲۶)

هدف: تحویل APK امضاشده. نتیجه: **بیلد واقعی APK در این محیط ممکن نبود**؛
به‌جای جعل خروجی، علت دقیق و مسیر جایگزین مستند شده است.

## چه چیزی بررسی/تلاش شد

1. **JDK روی سیستم نیست** و نصبش ممکن نبود:
   - `java/javac/gradle/sdkmanager` در PATH یافت نشد.
   - `apt-get` به مخازن دبیان دسترسی نداشت (اتصال رد شد).
   - دانلود JDK از GitHub Releases در مراحل redirect به
     `objects.githubusercontent.com` گیر کرد (خارج از هاست‌های مجاز محیط).
2. **Android SDK / مخازن گوگل در دسترس نیستند** (خروجی خالی/SSL error):
   - `dl.google.com` (SDK platform/build-tools) — مسدود
   - `maven.google.com` (پلاگین و کتابخانه‌های اندروید) — مسدود
   - `services.gradle.org` (توزیع Gradle) — مسدود
   - حتی با JDK فرضی، Android Gradle Plugin و وابستگی‌ها قابل دانلود نبودند.
3. **تنها مسیر دانلودِ باز:** `github.com` و `codeload.github.com` — از همین مسیر
   tarball رسمی Gradle 8.9.0 گرفته شد و `gradle-wrapper.jar` و `gradlew` دقیقاً
   استخراج و در پروژه گذاشته شدند (تا روی دستگاه شما بدون گام اضافه کار کند).
4. اجرای `./gradlew --version` در همین محیط:
   ```
   ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH.
   ```
   → بیلد APK در سندباکس عملاً و صادقانه ناموفق است.

## در عوض چه چیزی اثبات شد (آفلاین)

- `tools/harness`: **۳۳/۳۳ سناریوی replay** (از جمله همهٔ گیت‌های ایمنی موتور تصمیم)
  و **۸/۸ فریم سینتیک** با تشخیص واقعی رنگ دکمه‌ها روی تصویر — پاس.
- ۱۲ فایل XML پروژه از نظر well-formed بودن بررسی شدند — سالم.

## مسیر ساخت APK امضاشده (روی دستگاه شما یا CI)

هر دو مسیر در README مستندند و بدون تغییر کد کار می‌کنند:

- **Android Studio:** باز کردن پروژه → Sync → `Build > Build APK(s)`
  (APK دیباگِ امضاشده) یا release با `keystore.properties` خودتان (APK ریلیزِ امضاشده).
- **GitHub Actions:** workflow آمادهٔ `.github/workflows/build-apk.yml`
  روی رانر گیت‌هاب اجرا می‌شود (اینترنت آزاد دارد)، تست‌های واحد JVM را اجرا می‌کند
  و هر دو APK را artifact تحویل می‌دهد؛ با Secretهای `KEYSTORE_*` نسخهٔ ریلیز
  با کلید شما امضا می‌شود.

## تست روی دستگاه واقعی

هنوز انجام نشده است. موفقیت نهایی طبق چک‌لیست
`docs/REAL_DEVICE_TEST_FA.md` سنجیده می‌شود، نه طبق این سند.
