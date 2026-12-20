# CHANGES — 2026-12-21 — X135G (MTK) إصلاح فشل رفع DA stage 2

## المشكلة من اللوج

```
[21:55:32] Chipset ID : MT6789/MT8781 (Helio G99) (1208) | Mode: Preloader
[21:55:32] DAA: True -- Device is protected!
[21:55:32] DA file: MTK_DA_v6_2026-05-22 16:53:11 (XML mode: true)
[21:55:32] Uploading DA stage 1 ... [OK] / Jumping To: OK
[21:55:33] [DA] CMD:START received and acked -- the XML DA session is alive.
[21:55:33] [DA] SET-RUNTIME-PARAMETER accepted (initialize_dram=NO).
[21:55:33] Uploading DA stage 2 to...
[21:55:55] booting device to da: FAIL -- MTK USB write failed at offset 0
```

الجلسة XML مع DA1 شغالة تمام (CMD:START + SET-RUNTIME-PARAMETER اتصنفوا)، والفشل بيقع
عند أول كتابة كبيرة في نقل الـ stage 2 (BOOT-TO) — والجهاز بيقف عن قراءة الـ OUT
endpoint لمدة 22 ثانية (محاولتي bulkTransfer بـ 10 ثواني لكل واحدة) وبعدين يفشل.

## السبب الجذري (تأكيد بالأرقام من ملف الجهاز نفسه)

ملف `X135G_DA.bin` (v6) فيه المدخل الوحيد للـ G99 (hwcode 0x1208):

| Region | m_buf | m_len | m_start_addr | m_sig_len |
|--------|-------|-------|--------------|-----------|
| [1] DA1 | 0xBC | 0x68988 | 0x200000 | 0x100 |
| [2] DA2 | 0x68A44 | 0x5FE28 | 0x40000000 | 0x100 |

- **mtkclient** (`Library/DA/xmlflash/xml_lib.py` → `upload_da1`) بيعمل:
  `self.daconfig.da2 = da2[:-da2sig_len]` — يعني بيرفع DA2 **بدون** بلوك التوقيع.
- **TSM** (اللوج الشغال على نفس الجهاز): `Download 2nd DA(5fd28)` — و 0x5FE28 − 0x100 = **0x5FD28** بالظبط.
- الأداة القديمة كانت بترسل الـ DA2 **كامل بالتوقيع** (0x5FE28) → DA1 المتوقع عنده
  0x5FD28 بيحجم عن قراءة الباقي ويقفل الـ endpoint → "MTK USB write failed at offset 0".

DA1 بيتصرف صح لأن SEND_DA بيتنقل فيه **بالصورة الكاملة مع sig_len** (والـ preloader هو
اللي بيتحقق منه) — لكن DA2 في بروتوكول الـ XML BOOT-TO لازم تكون **مجردة من بلوك
التوقيع** (التحقق بيتعمل عند DA1 نفسه من توقيعه المدمج all-in-one).

## التعديلات (نقل حرفي من سورس mtkclient)

1. **`protocol/MtkDaFile.kt`**
   - `Region.imageLen` = m_len − m_sig_len.
   - دالة جديدة `extractDa2Image()` بترجع صورة DA2 المجردة من التوقيع (مطابقة لـ
     `da2[:-sig_len]` عند mtkclient) مع تحقق حدود، و `extractDa2()` القديمة فضلت
     موجودة للفحص/النسخ الاحتياطي.

2. **`ui/EdlViewModel.kt`** (مسار X135G Connect)
   - الرفع بقى بـ `extractDa2Image()` + سطر لوج بيوضح: الحجم الكامل، حجم التوقيع
     المجرود، والحجم الفعلي المرفوع (المفروض يظهر 0x5FD28 — نفس رقم TSM).
   - إضافة `checkLifecycle()` (mtkclient `check_lifecycle` في نهاية upload_da)
     — قراءة فقط، مش فتالة.
   - رسالة فشل مفصلة لو حصل أي خطأ في مرحلة stage 2.

3. **`protocol/MtkDaXml.kt`** (تطابق حرفي مع xml_cmd.py / xml_lib.py)
   - `cmdBootTo`: الـ `source_file` بقى بصيغة mtkclient الحرفية
     `MEM://0x7fe83c09a04c:0x<len>` (بلغة mtkclient: الـ DA بيقرا الطول من الـ URI
     الراجع، فلازم نفس الصيغة تلف وترد زي ما هي).
   - `CAN-HIGHER-USB-SPEED` → `MEM://0x7fe8463ed240:0x40`، `GET-HW-INFO` /
     `GET-SYS-PROPERTY` → `MEM://0x7fe83c138700:0x200000`،
     `READ-PARTITION-TABLE` → `MEM://0x7fe83c538720:0x200000`،
     `EMMC-CONTROL` → `MEM://0x7fe83c338710:0x200000` (قيم mtkclient الحرفية).
   - أمر `EMMC-CONTROL` + دالة `checkLifecycle()` جديد.
   - لوغات مفصلة داخل `bootTo()` و `upload()` (الطول، packet_length، وقبول الـ DA).

4. **`usb/MtkUsbTransport.kt`** (تطابق مع `Library/Connection/usblib.py` → `write()`)
   - الكتابة بقت على شكل حزم **wMaxPacketSize (512 بايت)** بدل chunk واحد 16KB —
     نفس الـ packetization اللي libusb بيطلعها على الـ PC.
   - كل حزمة ليها 3 محاولات (زي mtkclient: i == 3 → فشل)، بينها clear-halt
     (مطلوب على أندرويد لأن الـ STALL مش بيتصلح لوحده)، والمحاولات بعد الأولى بـ
     timeout قصير (2 ثانية) عشان نهاية ميتة متاخدش 30 ثانية.
   - رسالة الخطأ بتوضح offset وعدد المحاولات وحجم الحزمة.

5. **`docs/mtkclient-reference/`** — أجزاء سورس mtkclient المستخدمة في النقل حرفياً
   (xmlflash + xflash + daconfig + mtk_preloader + usblib + Port + sla_keys + LICENSE)
   جنب الكود للمراجعة والمقارنة، وترخيص GPLv3 محفوظ.

6. **الإصدار**: versionCode 15 / versionName `4.4-X135G-MTK-Parity`.

## إزاي تتأكد بعد البناء

شغّل Connect في وضع Preloader (زي ما هو)، المفروض تظهر في اللوج:

```
DA2: full region 392232 bytes (0x5FE28), signature block 256 bytes stripped -> uploading 392076 bytes (0x5FD28) [mtkclient da2[:-sig_len] parity]
Uploading DA stage 2 (392076 bytes) to 0x40000000...
[DA] BOOT-TO: at/jmp 0x40000000, 392076 bytes (0x5fd28)
[DA] BOOT-TO accepted -- DA asks for MEM://0x7fe83c09a04c:0x5fd28 (packet_length 0x...)
[DA] Upload: 392076 bytes (0x5fd28) in 0x...-byte packets
booting device to da: OK
```

لو ظهر أي فشل تاني، انسخ اللوج كامل — السطور الجديدة بتحدد آخر خطوة نجحت بالظبط
(BOOT-TO / قبول الطول / رقم الحزمة) فالتشخيص هيبقى مباشر.

---

# الجولة 2 — 2026-12-21 (مساءً) — فشل نقل stage 2 عند offset 1024

## لوج الجولة الأولى بعد الإصلاح

```
[23:10:30] DA2: full region 392744 bytes, signature block 256 bytes stripped -> uploading 392488 bytes
[23:10:31] [DA] BOOT-TO accepted -- DA asks for MEM://... (packet_length ...)
[23:10:31] [DA] Upload: 392488 bytes in ...-byte packets
[23:10:47] booting device to da: FAIL -- MTK USB write failed at offset 1024
```

التقدم: 392488 = 0x5FD28 بالظبط (نفس رقم TSM) — إصلاح التوقيع شغال 100%. الفشل اتنقل
من offset 0 لـ **offset 1024**: أول حزمتين (512×2) عدوا والـ DA وقف عن القراءة بعدهم
بالظبط. 1024 = 0x400 = حجم الـ frame الحقيقي اللي الـ DA بيقراه في المرة الواحدة.

## السبب الجذري

في بروتوكول XML DA v6، نقل البيانات ماشي بـ **frames متفق عليها**:

```
ack_value(length) -> OK -> [ack_value(0) -> OK -> frame(packet_length بايت) -> OK] × N -> CMD:END -> CMD:START
```

الـ DA بيقرأ **بالظبط** packet_length بايت لكل frame وبعدها بيستنى ack جديد. الأداة
كانت بتبعت frames أكبر من اللي الـ DA بيقبله فعلاً (0x1000 بدل 0x400)، فالـ DA قرأ
1024 بايت وقال "frame خلص" وبعت OK واستنى ack — والأداة فضلت تكتب في الـ frame
الواحد → البافر اتملى → STALL عند 1024 بالظبط → 3 محاولات (~16 ثانية) → فشل.

## التعديلات (الجولة 2)

1. **`protocol/MtkDaXml.kt`**
   - `upload()`: **إعادة مزامنة ذكية عند الـ stall** — لو الكتابة فشلت بعد N بايت:
     probe سريع (3 ثواني) على الـ IN:
     - رد "OK" وصل → الـ DA قفل frame بحجم N → **نتعلم الحجم الحقيقي ونكمل بيه**
       (البايتات الباقية بتتلقط في الـ frames اللي بعدها — الستريم محسوب بالموقع).
     - صمت → الـ DA لسه جوه الـ frame → نكمل كتابة الباقي من نفس النقطة.
     - الاتنين بيرجعوا للحوار الطبيعي بدون إعادة إرسال أي حاجة اتاكلت.
   - fallback الـ `packet_length` بقى **0x400** بدل 0x1000 (دليل الجهاز ده).
   - `xsendData()` بيبلغ بعد البايتات المتباعدة فعلاً (`MtkUsbWriteException.bytesSent`).
   - `bootTo()` بينفضخ رد DOWNLOAD-FILE كامل بالحقول (info/checksum/packet_length/source_file).
   - `getResponse/xread/patientReadFully` بياخدوا deadline اختياري (للـ probe).

2. **`usb/MtkUsbTransport.kt`**
   - استثناء جديد `MtkUsbWriteException(bytesSent)` بيشيل عدد البايتات المتباعدة فعلاً —
     الـ stall بقت معلومة تشخيصية مش مجرد فشل.

3. **`ui/LogSanitizer.kt`**
   - الـ hex القصيرة (0x400 / 0x5FD28 / 0x40000000...) بقت **ظاهرة** في اللوج — كانت
     بتتغطي كلها وده كان بيخفي الـ packet_length وأرقام التشخيص. البتغطية فضلت بس
     للـ hex الطويلة (16+ خانة = الـ IDs الفريدة زي MEID).

4. **الإصدار**: versionCode 16 / versionName `4.5-X135G-DA2-Frame-Resync`.

## اللوج المتوقع بعد الجولة 2

```
[DA] DOWNLOAD-FILE answer: info=2nd-DA checksum=CHK_NO packet_length=0x... source_file=MEM://0x7fe83c09a04c:0x5fd28
[DA] Upload: 392488 bytes (0x5fd28) in 0x...-byte packets
```

ولو حصل stall (نادراً — بيتصلح أوتوماتيك):

```
[DA] Frame stall at byte 1024 of a 0x1000 frame -- probing DA state...
[DA] DA closed a 0x400-byte frame (announced 0x1000) -- resyncing to the learned frame size.
booting device to da: OK
```

كويس إنك تبعت اللوج كامل بعد التجربة — سطر `packet_length=` هيقولنا الرقم الحقيقي.
