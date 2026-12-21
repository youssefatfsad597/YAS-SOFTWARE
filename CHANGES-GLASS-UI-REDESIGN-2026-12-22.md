# YAS SOFTWARE — دمج ملفات الإصلاح + تطبيق تصميم "Glass" الجديد (2026-12-22)

هذا الباتش بيعمل حاجتين على مستودع `YAS-SOFTWARE-main` الأصلي:

## 1) دمج حزمة `YAS-SOFTWARE-fixes` فوق المشروع

الملفات الخمسة دي اتنسخت حرفيًا من حزمة الإصلاح فوق نفس المسارات في المستودع
(نسخ فوق، مفيش دمج يدوي لأن كل ملف بديل كامل):

| الملف | ملاحظة |
| --- | --- |
| `app/src/main/java/com/edl/flasher/protocol/MtkDaXml.kt` | نسخة الإصلاح (أحدث وأكبر من اللي كانت في main) |
| `app/src/main/java/com/edl/flasher/protocol/MtkServiceGates.kt` | نسخة الإصلاح |
| `app/src/main/java/com/edl/flasher/ui/EdlViewModel.kt` | نسخة الإصلاح (+80 سطر عن القديمة) |
| `app/src/main/java/com/edl/flasher/ui/EdlMainScreen.kt` | نسخة الإصلاح (+150 سطر عن القديمة) — وفوقها اتطبق تصميم الـ Glass (تحت) |
| `app/src/main/java/com/edl/flasher/MainActivity.kt` | نسخة الإصلاح |

## 2) تطبيق تصميم "Redesign Concept" (الزجاجي / Glass) على `EdlMainScreen.kt`

الملفات المرجعية: `Main.dc.html` / `Devices.dc.html` / `Odin.dc.html` / `Console.dc.html` /
`ReadGpt.dc.html` من مشروع "YAS Software — Redesign Concept".

بما إن التطبيق كله (9 تابات) مبني فوق نظام تصميم مركزي واحد (`object Yas` + مكونات
مشتركة زي `YASCard` / `StatusBadge` / `TopBar` / `TabBar`)، التعديل اتعمل على الطبقة
المشتركة دي عشان يطبّق على كل الشاشات مرة واحدة من غير ما يلمس أي منطق أو أي شاشة
بمفردها (**UI فقط — زي سياسة v4.1 القديمة بالظبط**، مفيش أي تغيير في USB/البروتوكول/الـ ViewModel):

- **خلفية زجاجية جديدة (`GlassBackdrop`)**: تدرّج شعاعي كحلي غامق
  (`#121B36 → #070A14 → #03050A`) + 3 كرات لون مموّهة (`blur`) بنفس ألوان التصميم
  (Cyan أعلى يمين، Violet أسفل يسار، Green أسفل يمين) — بديل عن الخلفية السادة
  `Yas.Bg` اللي كانت موجودة، وبتحل محلها في جذر الشاشة فقط (الخلفية القديمة لسه
  موجودة وبتتستخدم في عناصر تانية زي الكونسول والحقول).
- **بطاقات زجاجية (`YASCard`)**: بدل الخلفية الكحلية السادة، بقت شفافة بيضاء خفيفة
  (`rgba(255,255,255,.05)` عادي / `.10` للبطاقة المميزة `elevated`) مع حواف دائرية
  أكبر (16dp بدل 12dp) وبوردر زجاجي ناعم — نفس شكل كروت الأجهزة في `Devices.dc.html`.
- **بادج الحالة (`StatusBadge`)**: بقى دائري بالكامل (Pill) بدل مستطيل بزوايا، زي
  بادج "Connected" في أعلى يمين `Main.dc.html`.
- **الشريط العلوي والتابات (`TopBar` / `TabBar`)**: الخلفية السادة اتشالت وبقت
  شفافة زجاجية عشان خلفية الـ `GlassBackdrop` تبان من وراها، والتاب النشط بقى Pill
  كامل الاستدارة بدل Chip بزوايا.
- **ألوان/أشكال جديدة في `object Yas`**: `GlassFill` / `GlassFillStrong` /
  `GlassBorder` / `GlassBorderSoft` + ألوان الكرات `BlobCyan` / `BlobSky` /
  `BlobViolet` / `BlobGreen`، وأشكال `S16` / `S20` / `Pill` بجانب `S6` / `S8`
  القديمة (محدش اتمسح — كل استخدام قديم فضل زي ما هو).

### اللي اتحافظ عليه زي ما هو

- كل الـ 9 تابات، كل الـ callbacks، كل منطق USB/EDL/Odin/ADB — **من غير أي تغيير**.
- الكونسول (`ConsolePanel`) وألوان سطور اللوج (`logColor`) زي ما هي.
- `minSdk = 26`: تأثير `Modifier.blur` بيتجاهل نفسه تلقائيًا على أندرويد أقل من 12
  (API 31) من غير أي كراش — يعني الكرات المموّهة بتبان على أندرويد 12+ وبتفضل
  خلفية متدرجة عادية (من غير ضبابية) على الإصدارات الأقدم، والتطبيق شغال في الحالتين.

### رقم الإصدار

`versionCode` 24 → 25، و`versionName` إلى `4.9.5-Glass-UI-Redesign`
(في `app/build.gradle.kts`).

## بعد الدمج

- اعمل commit وادفع، وشغّل workflow «Build YAS SOFTWARE APK» للتأكد من نجاح الـ CI.
- لسه محتاج Android Studio / Gradle فعلي عشان تتأكد من التجميع الكامل — المراجعة دي
  اتعملت بقراءة الكود ومطابقة الأقواس يدويًا (مفيش بيئة أندرويد في المكان ده لتشغيل
  Gradle فعليًا).
