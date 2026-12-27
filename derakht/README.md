# Derakht Tapper — LumberJack (`@gamebot`)

اپلیکیشن اندروید **آفلاین** و کم‌حجم (بدون کتابخانهٔ خارجی و بدون نیاز به OCR یا اینترنت) برای بازی **LumberJack** در بات تلگرام (`@gamebot`).

## ساختار و نحوهٔ کار
1. **تحلیل اسکرین‌شات پیوست (`sample1.jpg`):**
   - تنهٔ درخت در مرکز صفحه (`x ≈ 50%`).
   - شاخه‌های قهوه‌ای با برگ سبز در چپ یا راست تنه.
   - نوار تایمر و امتیاز عددی در بالای تنه.
   - دو دکمهٔ چوبی دایره‌ای در پایین صفحه: چپ (`←`) و راست (`→`).
2. **قانون بازی:**
   - با هر ضربه یک بخش از پایین تنه بریده می‌شود و شاخه‌ها یک پله پایین می‌آیند.
   - شاخهٔ پایین در **چپ** ← ضربه به **راست** (`→`).
   - شاخهٔ پایین در **راست** ← ضربه به **چپ** (`←`).
3. **اجزای پروژه:**
   - `core/Side.kt`, `core/DecisionEngine.kt`: هستهٔ تصمیم‌گیری (Pure JVM) با تست واحد.
   - `capture/BranchDetector.kt`: تشخیص رنگی شاخه‌ها و جهت بازیکن.
   - `capture/ButtonDetector.kt`: تشخیص موقعیت دکمه‌های چپ و راست.
   - `capture/ScreenCaptureService.kt`: کپچر صفحه با `MediaProjection`.
   - `accessibility/AutoTapService.kt`: اجرای خودکار تپ با `AccessibilityService`.
   - `overlay/OverlayHud.kt`: نمایش وضعیت لحظه‌ای روی صفحه.
   - `tools/harness/harness.py`: تست آفلاین و replay.

## اجرا
1. از منوی **Releases** یا `derakht/deliverables/DerakhtTapper-trial-debug.apk` فایل APK را نصب کنید.
2. **Accessibility Service** و مجوز **Overlay** را فعال کنید.
3. ابتدا در حالت **آزمایشی (Dry-Run)** روی بازی تست کنید و سپس آن را خاموش کنید تا تپ خودکار انجام شود.
