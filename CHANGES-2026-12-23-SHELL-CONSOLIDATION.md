# تغييرات 2026-12-23 — توحيد الشِل، مؤشر الجهاز، ونقل أدوات الطاقة (v4.9.6)

تنفيذ ذرّي واحد على كل الملفات اللي تحت. مفيش كود ميت ولا stubs ولا مسارات مكسورة.

## الملفات المعدّلة (7) + الجديد (1)

| الملف | التغيير |
| --- | --- |
| `ui/YasVersion.kt` | **جديد** — مصدر واحد للحقيقة للإصدار من `BuildConfig.VERSION_NAME`؛ تعديل `versionName` في gradle هو الخطوة الوحيدة لتحديث كل مكان |
| `ui/EdlViewModel.kt` | أول سطر في اللوج بيطبع `v4.9.6` من `YasVersion` (كان `v4.4` ثابت)؛ `clearLogs` سيب سطر تعريف بدل كونسول فاضي |
| `ui/EdlMainScreen.kt` | TopBar خفّى: اتشال `Reboot` / `Power Off` / قائمة TOOLS (`Erase FRP (9008)` و `Factory Reset (9008)`) وقسم العرض الضيق الميت + استيرادات DropdownMenu؛ الإصدار في البراند من `YasVersion`؛ **تبويب GPT Partitions**: كارت جديد `Device Power & Service` فيه Reboot (برتقالي) / Power Off (أحمر فاتح) / Erase FRP (9008) / Factory Reset (9008) بأزرار تأكيد + شارات Firehose/GPT؛ كونسول جديد: لوجو 24dp + إصدار + وضع الاتصال، فواصل، هامش أسطر، فوتر تقدّم منظم؛ شرح قسم "الشريط العلوي" اتحدّث للأزرار الجديدة |
| `ui/YasShell.kt` | إزالة `MT6789` الوهمي من هيدر Home؛ **مؤشر جهاز حي** في أقصى يمين الهيدر (DevicePill: اسم الوضع المكتشف "MTK Preloader / 9008 EDL / Samsung Odin / Unisoc BROM / ADB / MTP" بأخضر نابض، و"لا يوجد جهاز" في الحالة الفارغة)؛ **حذف صفحة الـ detail الوسيطة بالكامل** مع `deviceActionGrid` وأزرار "أزرار X135G الخاصة" الوهمية وأزرار TOOLS التوسعية الوهمية ومدخل "Erase FRP (9008)" من قائمة الأدوات — أي دوس على جهاز (Home أو Devices) بيفتح تابه الحقيقي مباشرةً بأزراره الفعلية (X135G: Connect Preloader / Erase FRP / Format via misc...)؛ أدوات Home "Tools": كل الصفوف بمعالجات حقيقية و"Factory Reset" بقى حقيقي مع مربع حوار تأكيد (كان redirect)؛ لوحة DeviceInspector (IMEI/Serial/COPY) كانت ممرّرة ومش معروضة أبدًا — بتتعرض دلوقتي في صفحة Devices؛ شارة وضع الجهاز في DeviceInfoCard بقت حقيقية بدل "PRELOADER" الثابتة؛ نصوص الشرح الزخرفية اتشالت؛ إصدار الهيدر من `YasVersion` |
| `auth/AuthGate.kt` (online) | لوحة الألوان والطباعة موحّدة مع التطبيق نفسه (قيم Yas الأساسية + كروت زجاجية + بلوبات الخلفية بدل كارت معتم مرتفع)؛ فوتر `YAS SOFTWARE · v4.9.6` في شاشة الدخول؛ تحقق بريد حقيقي (`Patterns.EMAIL_ADDRESS`) مع خطأ ميداني؛ IME: Next على البريد و Done على كلمة المرور بيسجّل دخول؛ حماية من تكرار `verify()` المتزامن (سباق كان يخلي الشاشة عالقة "جارٍ التحقق")؛ رسالة واضحة لفشل الجلسة المحفوظة؛ مسح كلمة المرور من الفورم عند تسجيل الخروج/نجاح الدخول |
| `res/drawable-nodpi/yas_provisioning_qr_x216b.png` | إعادة توليد 2500×2750 (10:11 مطابق لمكان العرض) — القديم كان 340×340 مربع بيتشوه عموديًا وباهت على الشاشات الكثيفة؛ الـ payload اتأكد بنفس البايتات بعد التوليد |
| `DELETE_THESE_FROM_src_main.txt` + `*.kt.txt` | ملفات `.kt.txt` القديمة (EdlMainScreen / EdlViewModel / AtCommandTransport / MtpDeviceInfoReader / MtkDaXml) اتمسحت من src — كود ميت بنصوص إصدارات قديمة |

## التحقق

- توازن الأقواس/الأقواس الدائرية لكل ملف معدّل (فحص واعٍ بالسلاسل النصية والتعليقات): ناجح.
- كل مراجع `R.drawable.*` موجودة فعلًا (yas_logo / yas_provisioning_qr / yas_provisioning_qr_x216b) — صفر أصول مكسورة.
- كل باراميترات `YasShell` مربوطة في مكان النداء الوحيد، و`ReadGptTab` استلم `onResetDevice/onResetFrp/onFactoryReset` — صفر مسارات مكسورة.
- صفر صفحات وسيطة redirect-only لكل الموديلات (مش استثناء X135G فقط).
- سلسلة الإصدار واحدة: هيدر الشِل + براند TopBar + الكونسول + لوج التشغيل + فوتر الدخول = `4.9.6` من `BuildConfig`.
- بناء APK الكامل بيتعمل في CI (`.github/workflows/main.yml`) — لا يوجد Android SDK في بيئة التنفيذ هنا؛ الفحوص الساكنة فوق هي البديل المقصود.
