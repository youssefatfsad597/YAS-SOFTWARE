# YAS SOFTWARE — تغييرات v4.2 (QR Provisioning + إصلاحات الشرح)
تاريخ: 2026-11-25
الإصدار: versionCode 13 · versionName 4.2-YAS-QR-Provisioning

## 1) تدفق جديد كامل: رمز التفعيل الرسمي (YAS Enable ADB) قبل Remove Knox — T505N و T509
- زرار **Remove Knox** في تبويب T505N وزرار **T509 Remove Knox** دلوقتي بيفتحوا شاشة جديدة (ProvisioningSheet) بدل مربع حوار التأكيد العادي.
- الشاشة الجديدة بتعرض:
  - **رمز الـ QR الرسمي** (الملف المرفق YAS-Provisioning-QR) من `res/drawable-nodpi/yas_provisioning_qr.png` على خلفية بيضاء نظيفة عشان أي ماسح يقراه.
  - **خطوات التابلت كاملة بالترتيب** (نص جديد `TABLET_QR_STEPS` مشترك بين الشاشة ودليل الاتصال):
    1. بعد الفورمات: على شاشة الترحيب تدوس على أي حتة فاضية كذا مرة ورا بعض (حوالي 6 ضغطات) لحد ما تفتح شاشة المسح (QR scanner).
    2. تمسح رمز YAS — بيثبّت تطبيق **YAS Enable ADB** كمالك للجهاز (Device Owner).
    3. توصل الواي-فاي وتكمل — التطبيق يتّنصب وشاشة الإعداد بتتخطى.
    4. تفعيل USB Debugging (Build number ×7 ثم Developer options).
    5. توصل التابلت بالكابل وتوافق على Allow USB debugging.
  - زرار **Enable ADB — تنفيذ Remove Knox**: أول ما يتنضغط، **الشاشة بتقفل على طول** والعملية بتبدأ فورًا.
- زرار Enable ADB بيشغّل سكربت Remove Knox مع **انتظار اتصال الجهاز لحد 30 ثانية** (جديد في الـ ViewModel — `runAdbScriptWait`): بيقعد يعيد محاولة اتصال ADB كل ثانيتين لحد ما الجهاز يظهر أو يخلص الـ 30 ثانية برسالة خطأ واضحة.

## 2) حماية من قفل الحماية "Tablet locked (8133) — Device Services was uninstalled without authorisation"
- توثيق سبب القفل: حزمة **Device Services = com.samsung.android.kgclient (عميل Knox Guard)** — تعطيلها هو المشغّل الموثّق للقفل (اتأكدنا من رسالة القفل نفسها ومن حل الإصلاح الموثق على XDA).
- **حماية ديناميكية جديدة** في `runAdbScriptImpl` قبل تنفيذ أي سكربت:
  - الأداة بتقرا `dumpsys device_policy` وتستخرج **مالك الجهاز (Device Owner) وكل باكدج مسؤول نشط**.
  - أي أمر تعطيل (`pm disable-user / uninstall / hide / suspend`) موجّه لواحد منهم بيتخطى تلقائيًا مع رسالة واضحة في اللوج: "تم تخطي تعطيل '<pkg>' — باكدج مالك/مسؤول نشط (تعطيله بيفتعل قفل 8133)".
  - `com.samsung.android.kgclient` محمي دايمًا (مصفوفة `PROTECTED_ANTI_TAMPER_PKGS`) حتى لو اتوسعت القوايم مستقبلًا.
- الحماية بتشتغل مع كل سكربتات الأزرار (X216B و T505N و T509) لأنها في طبقة `runAdbScript` نفسها.
- تنبيهات الحوارات والـ Hint بتاع الزرارين اتحدثت: بدل "ممكن يشتغل القفل وفكّه يرجع للشركة" بقت بتشرح إن التطبيق مبقفش Device Services وأصلًا وبيتخطى المسؤولين النشطين.
- سؤال جديد في الأسئلة الشائعة بشرح **إصلاح القفل لو حصل من أداة تانية**:
  1. `pm install-existing --user 0 com.samsung.android.kgclient`
  2. `pm enable --user 0 com.samsung.android.kgclient`
  3. إعادة تشغيل — أو إعادة تفليش الفيرموير الأصلي بأودين لو ADB مش شغال.

## 3) إصلاح شرح X135G (Galaxy Tab A11 / SM-X135G) — من غير BROM خالص
- الجهاز ده **مفيهوش وضع BROM للأدوات وبيشغل Preloader من غير الضغط على أي زرار** — كل النصوص اتصححت:
  - شارة الاتصال: "MTK BROM/Preloader" → **"MTK Preloader"**.
  - زرار الاتصال: "Connect (BROM / Preloader)" → **"Connect (Preloader)"**.
  - عنوان الجهاز والـ Inspector والـ Overlay: كلها "MTK Preloader".
  - الـ Hint الكامل: "اقفل الجهاز تمامًا وأوصل الكابل — بيدخل Preloader لوحده من غير الضغط على أي زرار خالص" (اتشالت جملة "امسك Vol+/Vol- للدخول BROM").
  - قسم الشرح الكامل والسؤال الشائع بتاع X135G: اتشالوا خطوات BROM والأزرار وخلاص بقى خطوتين (اقفل → وصّل → Connect (Preloader)).
  - حوار "preloader الجهاز غير متاح": اتنضف من كلمة BROM (الرسالة نفسها بتفضل توضح إن الحل هو التوصيل العادي من غير أزرار).

## 4) رسمة دليل الاتصال الجديدة (مت حركة بالكامل)
- استبدال الرسمة الثابتة (`DeviceGlyph`) برسمة متحركة (`DeviceDiagram`):
  - **أنيميشن ضغط لكل زرار على حدة**: أزرار Vol+ و Vol- بتولع وبتنزل (مع توهج) واحدة ورا التانية بتوقيت مختلف — بتوضح بالظبط أنهي أزرار بتتضغط وأنهي توقيت.
  - **تدفق بيانات متحرك على الكابل** من موبايل YAS للتابلت (3 نقاط بتتحرك).
  - **موبايل المضيف** اترسم كجهاز فعلي في نهاية الكابل.
  - **شرائح توضيحية (labels)**: "Vol+" / "Vol-" على الأزرار لما تكون مطلوبة، و"بدون أزرار — أوصّل الكابل على طول" لوضع Preloader بتاع X135G، و"من غير أزرار — Force BROM من التطبيق" لوضع Unisoc بتاع T509.
  - كابل EDL المعدل لسه بيورّي السلكين الأخضر/الأسود مربوطين.
- دليل الاتصال لكل تبويب اتحدّث: تبويب X135G بقى "MTK PRELOADER" من غير BROM ولا أزرار.

## 5) خطوات التابلت اتضافت لدليل الاتصال نفسه
- `GuideData` بقى فيه `tabletSteps` + `usesProvisioningQr`.
- تبويبات **T505N** و **T509** في دليل الاتصال بيعرضوا قسم جديد: **"خطوات التابلت بعد الفورمات (تفعيل YAS كمالك للجهاز + ADB)"** — نفس خطوات الـ QR بالترتيب + إشارة إن زرار Remove Knox بيعرض الشاشة دي بالكامل مع زرار Enable ADB.

## 6) الملفات المتغيرة
| الملف | التغيير |
| --- | --- |
| `app/src/main/java/com/edl/flasher/ui/EdlMainScreen.kt` | شاشة الـ QR الجديدة، الرسمة المتحركة، خطوات التابلت، كل إصلاحات نصوص X135G والشرح والأسئلة الشائعة |
| `app/src/main/java/com/edl/flasher/ui/EdlViewModel.kt` | `runAdbScriptWait` (انتظار 30 ثانية) + حماية 8133 الديناميكية |
| `app/src/main/java/com/edl/flasher/MainActivity.kt` | توصيل `onAdbScriptWait` |
| `app/src/main/res/drawable-nodpi/yas_provisioning_qr.png` | رمز الـ QR الرسمي الجديد (ملف جديد) |
| `app/build.gradle.kts` | versionCode 13 / versionName 4.2-YAS-QR-Provisioning |

## ملاحظة تشغيل سريعة (T505N مثال)
1. Format من التبويب (Download Mode) وسيب الجهاز يقلع.
2. دوس Remove Knox → تظهر شاشة الـ QR.
3. على التابلت: 6 ضغطات على مكان فاضي → امسح الرمز → وايفاي → كمّل.
4. فعّل USB Debugging ووصّل التابلت بالكابل ووافق على Allow.
5. دوس Enable ADB → الشاشة تقفل → العملية تشتغل مع انتظار حتى 30 ثانية → تعطيل Knox + تخطي الإعداد + reboot.
