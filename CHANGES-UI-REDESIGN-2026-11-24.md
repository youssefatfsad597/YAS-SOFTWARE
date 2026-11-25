# تغييرات واجهة الاستخدام — YAS SOFTWARE v4.1 (2026-11-24)

إعادة تصميم UI/UX كاملة (**واجهة فقط**) — مفيش أي تغيير في البروتوكولات أو USB أو
المصادقة أو اللودرز أو الـ ViewModel أو الخادم/الليسنز. كل زر وكل عملية متوصّل
بنفس الدوال القديمة بالظبط.

## الملفات المعدلة (2)

| الملف | نوعه | إيه اللي اتغير |
| --- | --- | --- |
| `app/src/main/java/com/edl/flasher/ui/EdlMainScreen.kt` | تعديل | نظام التصميم + الشريط العلوي + التابات + نوافذ التأكيد + مكونات اتصال جديدة (كلها في نفس الملف) |
| `app/build.gradle.kts` | تعديل | `versionCode` 11→12 و `versionName` 4.0→4.1 |

## 1) نظام التصميم الجديد (Deep Navy & Cyan)

- الباليتة (object `Yas`): خلفيات Navy أعمق (`0x060A13/0x0C1322/0x121B2E`)، حدود
  أهدأ، وأكسنت **Cyan** (`Primary 0x0891B2` + `SkyText 0x22D3EE`). أسماء التوكنات
  زي ما هي — يعني كل الشاشات اتحدثت لوحدها من غير أي تغيير بنيوي.
- الزوايا: `S6` 6→8dp و `S8` 8→12dp (أنعم وأحدث).
- زراير Primary بخلفية متدرجة Cyan خفيفة (Brush) — والأزرار المعطلة بتفضل مسطحة
  وواضحة إنها معطلة.

## 2) الشريط العلوي المبسط

- زراير "Erase FRP" و"Factory Reset" (خاصين بـ 9008) اتنقلوا لقائمة **TOOLS ▾**
  عشان الشريط يفضل نضيف في كل التابات — نفس الأزرار بنفس التفعيل (firehoseReady).
- زرار جديد **"دليل الاتصال"** بيفتح الدليل المخصص للتاب اللي انت فيه.
- نص الإصدار في البراند بقى `v4.1`.
- قسم "الشريط العلوي" في تبويب شرح اتحدث عشان يطابق الشكل الجديد.

## 3) التابات بتصميم Pills

التاب النشط بقى Chip معبّى بلون الأكسنت بدل الخط السفلي — نفس التابات التسعة
بنفس الترتيب والوظائف (X216B / X135G / T505N / T509 / Read GPT / XML Flasher /
Samsung Odin / MTP-ADB / شرح).

## 4) دليل اتصال لكل تاب (GuideSheet + guideForTab)

- كل تاب له دليل مخصص بعنوانه وطريقة اتصاله: خطوات مرقمة بالعربي + تحذيرات +
  **رسمة متجهية** (`DeviceGlyph`) بتوضح الجهاز وأزرار الصوت والكابل
  (ولوضع EDL: توصيلة الأخضر بالأسود في الكابل المعدل).
- **المحتوى كله منقول من شرح التطبيق نفسه** (EXPLAIN_* وهنتس التابات) — مفيش
  أي خطوات اخترعناها، ومفصولة صح بين BROM / EDL 9008 / Unisoc / Odin / ADB / MTP.

## 5) شاشة الاتصال الإرشادية (ConnectionOverlay + CountdownRing)

- بتنفتح لما تدوس Connect في **X135G** و **Samsung Odin** (أول اتصال — Re-connect
  بيفضل زرار مباشر زي ما هو).
- بعداد 30 ثانية (UI-level بس — مش بيغير ولا يقطع منطق اكتشاف USB).
- حالات لحظية: "في انتظار الجهاز..." / "جاري الاتصال..." / "تم الاتصال بالجهاز" /
  "انتهت المهلة".
- الخطوط الأخيرة من **اللوج الحقيقي** ظاهرة جوه الشاشة (مفيش رسائل مزيفة).
- عند النجاح: بتقفل لوحدها وتفتح كونسول اللوج على طول (dock → CONSOLE).
- عند انتهاء المهلة: تشيك-ليست المراجعة + زرار **Retry** (بينادي نفس callback
  القديم) + Close.
- الاتصال نفسه بينادي `onX135gConnect` / `onConnectOdinDevice` زي ما هو بالظبط.

## 6) شرح قبل تنفيذ العمليات الخطرة

`YASConfirmDialog` اتضاف له باراميتر اختياري `risk` — سطر تحذير عربي داخل نافذة
التأكيد بيجاوب على "إيه اللي هيحصل لبياناتي؟". اتضاف لكل العمليات الخطرة:
مسح الأقسام (فردي وجماعي)، Factory Reset، Erase FRP (9008 + MTK)،
Format via misc، Knox (X216B/T505N/T509)، FRP+MDM (T509)،
T505N (Format + FRP / Erase FRP / Restore Storage / Format Download Mode)،
Format MTP، Change Serial، Change CSC. كل النوافذ التانية شغالة زي ما هي.

## 7) مراجعة التصميم: دمج ميزات X135G الجديدة (EMI + BCB) — إصلاح بناء الـ CI

نسخة التصميم الأولى كانت مبنية على لقطة أقدم من الريبو، فدفعة X135G الأخيرة
(وضع EMI Preloader + كاتب BCB/MISC/PARA/RO المتحقق عليه) طلعت من الريبو **بعد**
اللحطة دي — فلما اتطبق ملف `EdlMainScreen.kt` المعدل فوق الريبو الحالي، الـ CI
فشل بـ 10 أخطاء `Cannot find a parameter with this name: onX135g…` في
`MainActivity.kt` (سطور 240–249). المراجعة دي دمجت كل الميزات دي داخل التصميم:

- الباراميترات العشرة رجعت لتوقيع `EdlMainScreen` و `X135GTab` **بنفس الأنواع
  الحرفية** من نسخة الريبو الحالية: `onX135gResolveDaDialog: (Boolean) -> Unit`,
  `onX135gSetEmiMode: (String) -> Unit`, `onX135gSaveEmiPreloader: () -> Unit`,
  `onX135gShowCacheFolder: () -> Unit`, `onX135gResolveEmiDialog: () -> Unit`,
  `onX135gReadBcb: () -> Unit`, `onX135gWriteBcb: (String, String) -> Unit`,
  `onX135gBackupToCache: (String) -> Unit`, `onX135gEraseRaw: (String) -> Unit`,
  `onX135gPickRawImage: (String) -> Unit`.
- زراير EMI جوه كارت "X135G Service" بنفس ستايل التصميم: تبديل
  **EMI PRELOADER (FROM DEVICE / EXTERNAL FILE)**، **Save EMI preloader from
  device**، عرض `x135gEmiInfoText` بنص مونو، و **Show cache folder** — بنفس
  شروط التفعيل (DA ready / not busy) بتاعة الريبو.
- نافذتي البوابات اترجعت بنفس المنطق: حوار **وضع BROM (preloader غير متاح)**
  (`x135gEmiDialog`) وحوار **بوابة DA v6** (`x135gDaDialog`) — العناوين والرسائل
  والخطر (`danger = !dlg.accepted`) حرفيًا زي الريبو.
- حوار **Write BCB / RO / MISC / PARA** (`X135gRawPartitionsDialog`) اترجع كامل:
  4 تابات (BCB / MISC / PARA / RO — تاب RO بيتعطل لو القسم مش في الـ GPT)،
  بريستاتات BCB (Factory reset / Fastboot / Recovery) + أمر مخصص،
  Backup / Write image / Erase لكل قسم، وتحذير قسم para — وكل نوافذ التأكيد
  الخطيرة فيها اتضاف ليها سطر `risk` العربي (اتساقًا مع نظام v4.1).
- زرار **Write BCB / RO / MISC / PARA** اتضاف في كارت Service (تحت Reboot)،
  والشرح العربي (Hint) اتحدث في الكارتين ليغطي الزراير الجديدة.
- **مفيش أي تغيير في المنطق**: كل الدوال دي callbacks بتتوصل بـ ViewModel
  الريبو زي ما هي (`viewModel::x135gSetEmiMode` إلخ) — الشغل ده UI فقط.

## اللي ماتلمسش خالص

- `EdlViewModel.kt` وكل ملفات `protocol/` و `usb/` — البروتوكولات والـ USB ومنطق
  العمليات زي ما هي حرفيًا.
- نظام الليسنز والخادم (Supabase) و `auth/` — ماتغيرش.
- الفيرموير المدمج و `assets/` — زي ما هو.

## التحقق

- البناء اتعمل محليًا على **شجرة مطابقة لحالة الريبو الحالية** (كل ملفات
  الميزات الجديدة: `MainActivity.kt` بكل مواضع النداء الـ 21، `EdlViewModel.kt`،
  `MtkServiceGates.kt`، `MtkDaXml.kt`، `MtkBromProtocol.kt`، `MtkSlaKeys.kt`):
  `:app:compileOnlineReleaseKotlin` — نفس المهمة اللي فشلت في الـ CI —
  **BUILD SUCCESSFUL** بنفس Gradle 8.7 و AGP 8.5.2 و Kotlin المستخدمين في CI.
- التطابق اتأكد سطر بسطر: أرقام سطور أخطاء الـ CI (240–249) مطابقة لملف
  `MainActivity.kt` المُبنى عليه، وكل أسماء/أنواع الباراميترات منسوخة حرفيًا
  من نسخة الريبو.
- للتأكد الكامل: شغّل workflow "Build YAS SOFTWARE APK" زي العادة.
