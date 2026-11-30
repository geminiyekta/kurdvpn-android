# KurdVPN Android

نسخهٔ مستقل KurdVPN برای گوشی اندروید. رابط فارسی از WebView خود دستگاه استفاده می‌کند و اتصال را یک `VpnService` بومی در همان APK برقرار می‌کند.

## نصب

1. فایل [KurdVPN-Android-arm64.apk](downloads/KurdVPN-Android-arm64.apk) را روی گوشی دانلود و باز کنید. اگر Android اجازه خواست، نصب از برنامه‌ای که فایل را باز کرده فعال کنید.
2. در برنامه کانفیگ V2Ray یا پروفایل Master DNS را اضافه کنید. هنگام نخستین اتصال، درخواست VPN اندروید را تأیید کنید.
3. از پنل، **V2Ray**، **Master DNS** یا **ترکیبی** را انتخاب کنید. در حالت ترکیبی، اتصال به سرور V2Ray از داخل تونل MasterDnsVPN می‌گذرد.

این APK برای **Android 8.0 به بالا با پردازندهٔ ARM64** ساخته شده و حجم آن حدود ۱۵ مگابایت است. با کلید توسعه امضا شده است. وضعیت ساخت و اتصال روی دستگاه با هم متفاوت‌اند. نصب و هر سه حالت شبکه روی گوشی واقعی هنوز تأیید نشده‌اند.

## مدیریت کانفیگ‌ها

- لینک‌های VLESS، VMess، Trojan و Shadowsocks و اشتراک‌های متنی، Base64 و خروجی‌های سازگار JSON/Xray.
- اشتراک HTTPS، افزودن و به‌روزرسانی با حفظ نسخهٔ قبلی در صورت خطا.
- دریافت کانفیگ از فهرست ایران و دو منبع عمومی دیگر GitHub. فقط کانفیگ‌هایی افزوده می‌شوند که از شبکهٔ دستگاه آزمون HTTPS را پاس کنند.
- آزمون اتصال و سرعت دانلود، حذف کانفیگ‌های نامعتبر و انتخاب کم‌تأخیرترین کانفیگ آزموده‌شده.
- پروفایل Master DNS با دامنه، کلید، روش رمزگذاری و resolver. مقادیر پروفایل سرور باید در دسترس باشند.

اطلاعات کانفیگ در حافظهٔ خصوصی همین برنامه نگهداری می‌شود. VPN ترافیک برنامه‌های گوشی را هدایت می‌کند. خود KurdVPN برای برقراری اتصال هسته‌ها از رابط VPN کنار گذاشته می‌شود تا حلقهٔ شبکه ایجاد نشود. ترافیک DNS دریافت‌شده از TUN از طریق DNS-over-HTTPS در مسیر انتخابی هدایت می‌شود.

## ساخت محلی

با JDK، Python 3، Android SDK Platform 35 و Build Tools 35.0.0 روی Linux:

```bash
export ANDROID_HOME=/path/to/android-sdk
./build.sh
```

خروجی در `build/KurdVPN-Android-arm64.apk` ساخته می‌شود. اسکریپت سلامت بسته‌های بومی را با SHA-256 بررسی می‌کند. نصب به‌روزرسانی روی APK قبلی به همان هویت امضا نیاز دارد. کلید محلی در `build` نگهداری می‌شود.

## هسته‌های بومی

- [AndroidLibXrayLite v26.11.26](https://github.com/2dust/AndroidLibXrayLite/tree/v26.11.26) و [Xray-core 676eaf66](https://github.com/XTLS/Xray-core/tree/676eaf66f8f0) برای پروتکل‌های V2Ray.
- [hev-socks5-tunnel c5584fe](https://github.com/heiher/hev-socks5-tunnel/tree/c5584feca8f6df70ee53eb2879e034b849a3d15a) برای انتقال TUN به SOCKS5. بسته‌بندی مرجع آن از [v2rayNG 2.3.15 F-Droid](https://github.com/2dust/v2rayNG/releases/tag/2.3.15) آمده است.
- [MasterDnsVPN v2026.11.18](https://github.com/masterking32/MasterDnsVPN/tree/v2026.11.18.210322-7198b45) برای تونل DNS.
- متن مجوز هسته‌ها در [app/assets/licenses](app/assets/licenses) و داخل APK قرار دارد.
