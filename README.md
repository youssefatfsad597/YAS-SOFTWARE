# الملفات المعدلة فقط — YAS SOFTWARE (حالة 2026-11-17)

الحزمة دي فيها **الملفات المعدلة فقط** بنفس شجرة المسارات بتاعة المستودع.
انسخ كل ملف مكانه في الريبو (أو ارفعه يدويًا من واجهة GitHub فوق الملف القديم)
من جذر المشروع، مثلًا:

- `.github/workflows/main.yml`  ←  `.github/workflows/main.yml` في الريبو
- `app/src/main/java/com/edl/flasher/ui/EdlViewModel.kt`  ←  نفس المسار في الريبو
- ... وهكذا

## قايمة الملفات (10 ملفات)

| الملف | نوعه | ليه اتغير |
| --- | --- | --- |
| `.github/workflows/main.yml` | تعديل | setup-java v4→v5 و setup-gradle v3→v4 + خطوة NDK متينة على صور runner جديدة |
| `.github/workflows/release.yml` | تعديل | نفس تعديلات main.yml على مسار الإصدار الموقّع |
| `.github/workflows/generate-keystore.yml` | تعديل | setup-java v4→v5 |
| `.github/workflows/print-cert-fingerprint.yml` | تعديل | setup-java v4→v5 |
| `app/src/main/java/com/edl/flasher/ui/EdlViewModel.kt` | تعديل | إصلاح استيراد MtkPartition + إصلاح فرع إعادة فتح منفذ Unisoc + **جديد: SLA Bypass و Preloader يدوي في تدفق X135G** |
| `app/src/main/java/com/edl/flasher/protocol/SprdFdlProtocol.kt` | تعديل | إضافة باراميتر reopen الاختياري لدالتي uploadFdl1 |
| `app/src/main/java/com/edl/flasher/protocol/MtkDaFile.kt` | تعديل | حماية محلل DA من BufferUnderflowException |
| `app/src/main/java/com/edl/flasher/protocol/MtkPreloaderFile.kt` | **ملف جديد** | محلل ملف preloader بنفس قواعد mtkclient (magic 0x014D4D4D، عنوان التحميل = base@0x1C + jump@0x30، والجسم يبدأ من jump offset؛ غير كده يتعامل معاه كـ shellcode عند 0x201000) |
| `app/src/main/java/com/edl/flasher/ui/EdlMainScreen.kt` | تعديل | إصلاح أخطاء التجميع المتسلسلة + **جديد: صف اختيار Preloader وزرار SLA BYPASS وبادج BYPASS وتحديث نص الشرح في تاب X135G** |
| `app/src/main/java/com/edl/flasher/MainActivity.kt` | تعديل | **جديد: مُنتقي ملفات الـ preloader وتوصيل زرار SLA BYPASS بالـ ViewModel** |

## الميزات الجديدة في تاب X135G

1. **SLA BYPASS (زرار تشغيل/إيقاف):** لما يبقى ON، الاتصال بيجرب يرفع الملفات على طول
   من غير التحدي الاستباقي لمفاتيح SLA (0xE3)؛ ولو الجهاز رفض بـ 0x1D0D، دالة sendDa
   نفسها بتجرب قاعدة المفاتيح المدمجة كاملة تلقائيًا (نفس ترتيب mtkclient الكسول).
2. **Preloader File (اختياري):** لو الجهاز مقفول بـ SLA/DAA، اختار ملف preloader الجهاز
   (من الفيرموير مثلًا). الأداة بتقلعه أولًا (SEND_DA بـ sig_len 0x100 زي mtkclient +
   JUMP_DA)، بتستنى منفذ الـ USB الجديد لحد 15 ثانية، بتعمل handshake تاني مع الـ
   preloader الشغال، وبعدها بتكمل رفع الـ DA العادي من خلاله — ده مسار
   "Auth Bypass (SLA/DAA)" المعروف.
3. **DA File / Auth File:** كانوا موجودين — ولا حد فيهم اتغير غير ظهورهم مع الصف الجديد
   في نفس الكارت.

## بعد النسخ

- اعمل commit وادفع، وشغّل workflow «Build YAS SOFTWARE APK» يدويًا للتأكد.
- تم التحقق: كومبايل نضيف للفلايفورين (online و offline) وبناء APK كامل ناجح.
