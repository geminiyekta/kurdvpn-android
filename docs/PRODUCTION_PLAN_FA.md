# نقشه مهندسی تکمیل KurdVPN Android (نه ادعای تکمیل)

## قرارداد اتصال سه‌حالته

1. XRAY: هسته Xray واقعاً شروع و سلامت‌سنجی می‌شود، سپس VPN تنها از مسیر آن حرکت می‌کند.
2. MASTERDNS: کتابخانه MasterDnsVPN Go با `gomobile bind` به AAR تولید می‌شود و اتصال Domain/Key/Resolvers را برقرار می‌کند. یک پل TUN->SOCKS معتبر برای کل گوشی لازم است.
3. DUAL: **یک** `VpnService` فعال می‌ماند؛ در آن، هر دو موتور به صورت محلی اجرا و packet router بر اساس سیاست کاربر به outbound مناسب ارسال می‌کند. اتصال دو VPN مستقل در سطح سیستم راه‌حل نیست.

## برای اتصال واقعی موتور دوگانه چه مواردی ضروری‌اند؟

- Pin کردن نسخه و commit دقیق Xray، v2rayNG، MasterDnsVPN و بررسی مجوزها؛ همراه‌کردن فایل‌های AAR از منبع معتبر و SHA-256.
- ارائه adapterهای واقعی `TunnelEngine` برای شروع/توقف موتور Xray و Go MasterDNS، حفاظت Socket ها از VPN (Android `VpnService.protect`) و تایید پاسخ خارج از تونل.
- ساخت Router برای ترافیک TUN: IPv4/IPv6، TCP/UDP، DNS mapping و domain-based policies. دامنه همه بسته‌ها مشخص نیست (ECH، اتصال IP، QUIC)؛ باید fallback سیاستی و fail-closed تعریف شود.
- هیچ ارتباط DIRECT هنگام از کارافتادن موتور مجاز نیست مگر کاربر صریحاً bypass خاصی درخواست کرده باشد.
- جدا کردن تست «reachability» از «latency» و «speed»؛ برای تست هر کانفیگ باید موتور آزمایشی مستقل با پورت متفاوت راه‌اندازی شود و ترافیک از همان کانفیگ عبور کند.
- نگهداری Status واقعی موتور، Log سانسورشده، VPN notification، بازاتصال روی جابه‌جایی Wi-Fi/Cell، قطع صحیح موقع حذف دسترسی.
- UI فقط زمانی CONNECTED نشان بدهد که کل مسیر tun->engine->remote->response تأیید شده باشد.

## ماتریس تست قبل از اعلام نسخه نهایی

| آزمون | XRAY | MasterDNS | DUAL |
|---|---|---|---|
| VLESS TLS/REALITY, WS, gRPC | نیاز به دستگاه | — | نیاز به دستگاه |
| Domain / Key / Resolver / Cipher | — | نیاز به دستگاه | نیاز به دستگاه |
| یک موتور از کار افتاد، نشت مستقیم رخ نداد | نیاز به دستگاه | نیاز به دستگاه | نیاز به دستگاه |
| گذار Wi-Fi به Cellular | نیاز به دستگاه | نیاز به دستگاه | نیاز به دستگاه |
| IPv4 / IPv6 / DNS leak / QUIC | نیاز به دستگاه | نیاز به دستگاه | نیاز به دستگاه |
| بنچمارک جداگانه هر کانفیگ، بدون توقف تونل اصلی | نیاز به دستگاه | نیاز به دستگاه | نیاز به دستگاه |

## مراجع

- https://developer.android.com/reference/android/net/VpnService
- https://github.com/2dust/v2rayNG
- https://github.com/Hidden-Node/MasterDnsVPN-AndroidClient
- https://github.com/masterking32/MasterDnsVPN
