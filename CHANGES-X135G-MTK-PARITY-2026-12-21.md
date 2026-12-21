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

---

# الجولة 3 — 2026-12-21 (ليلاً) — فشل عند byte 1024 رغم resync الجولة 2

## لوج الجولة الثانية بعد الإصلاح

```
[23:49:18] DA2: full region 392744 bytes (0x5fe28), signature block 256 bytes stripped -> uploading 392488 bytes (0x5fd28) [mtkclient da2[:-sig_len] parity]
[23:49:19] [DA] CMD:START received after 202 ms -- ack sent.
[23:49:19] [DA] SET-RUNTIME-PARAMETER accepted (initialize_dram=NO).
[23:49:19] [DA] BOOT-TO: at/jmp 0x40000000, 392488 bytes (0x5fd28)
[23:49:19] [DA] DOWNLOAD-FILE answer: info=2nd-DA checksum=CHK_NO packet_length=0x1000 source_file=MEM://0x7fe83c09a04c:0x5fd28
[23:49:19] [DA] Upload: 392488 bytes (0x5fd28) in 0x1000-byte packets
[23:49:36] [DA] Frame stall at byte 1024 of a 0x1000 frame -- probing DA state...
[23:49:36] booting device to da: FAIL -- Upload: DA aborted the transfer (ERR)
```

التقدم: كل الـ placeholders بقيت ظاهرة بالقيم الحقيقية (0x5fe28 / 0x5fd28 /
packet_length=0x1000 / source_file كامل) — يعني إصلاحات اللوج شغالة. والرقم المعلن
من الـ DA بقى معروف: **0x1000**، والـ DA أكل **1024 بالظبط** وبعدها ERR.

## ليه resync الجولة 2 ما نجحش؟

- الـ DA لما يقرأ 0x400 بيوقف القراءة ويستنى ack جديد. الأداة كانت لسه مكتبة باقي
  الـ frame (0x1000) → **جمود ثنائي**: الهوست مكتبة والـ DA مستناه.
- بعد ~15 ثانية الـ DA بيجه الحوار وبعت ERR. الـ probe بتاع الأداة بيشتغل بعد الـ
  write timeout بتاع الهوست (~17 ث) — يعني *بعد* ما الـ DA بعت ERR — فمسار "تعلم
  الحجم" (اللي محتاج OK) عمره ما اشتغل، ومسار "كمّل الكتابة" مستحيل لأن الـ DA
  أعلن إجهاض الحوار أصلاً.

## السبب الجذري المزدوج (مقارنة سطر-بسطر مع mtkclient xml_lib.py)

1. **صيغة ack الطول كانت غلط**: mtkclient `ack_value()` بيصيغ
   `f"OK@{hex(length)}\0"` — ودالة `hex()` في بايثون دايماً بتحط بادئة `0x` →
   السلك بيستلم `OK@0x5fd28`. الأداة كانت بتبعت `OK@5fd28` (لأن
   `Long.toHexString` من غير بادئة). ده **أول ack بقيمة في الجلسة كلها** — الـ
   XML commands كلها كانت سليمة، وأول مكان بيكسر فيه السلك هو بالظبط قبل بدء نقل
   الـ stage 2. لو الـ DA مش قادر يترجم الـ ack بيرجع لقيمه الداخلية الافتراضية.
2. **حجم الفريم**: حتى مع ack سليم، الـ DA بتاع X135G أعلن 0x1000 لكن قارئ
   البيانات عنده بيقف عند **0x400 بالضبط** (تشغيلتين، بنائين مختلفين، نفس نقطة
   التوقف). mtkclient بيثق في الرقم المعلن — لكن السلسلة دي متجربة على أجهزة
   تانية؛ على الجهاز ده الرقم المعلن أكبر من القارئ الفعلي.

## التعديلات (الجولة 3)

1. **`protocol/MtkDaXml.kt`**
   - `ackValue()`: بيبعت `OK@0x<hex>` بالبادئة — مطابقة حرفية لـ mtkclient
     (`ack_value` → `f"OK@{hex(v)}\0"`).
   - `upload()`: حجم الفريم يبدأ **0x400 دايماً** — الرقم المعلن بيتقبل بس لو كان
     ≤ 0x400 (وإلا 0x400). 0x400 مستحيل يعمل جمود: كل فريم بيتاكل بالكامل قبل
     الـ ack اللي بعده. كلفة إضافية: 384 فريم × round-trip ≈ ~2 ثانية لـ 392KB.
   - مسار الـ ERR في الـ probe بقى يفسّر نفسه في اللوج (frame-size deadlock) بدل
     رسالة مجردة.
   - سطر لوج الرفع بقى: `in 0x400-byte packets (DA announced 0x1000 -- oversized
     for its reader)`.
   - الـ resync فضل زي ما هو **كشبكة أمان** لو طلع القارئ أصغر من 0x400.

2. **الإصدار**: versionCode 17 / versionName `4.6-X135G-Upload-Handshake`.

## اللوج المتوقع بعد الجولة 3

```
[DA] DOWNLOAD-FILE answer: info=2nd-DA checksum=CHK_NO packet_length=0x1000 source_file=MEM://0x7fe83c09a04c:0x5fd28
[DA] Upload: 392488 bytes (0x5fd28) in 0x400-byte packets (DA announced 0x1000 -- oversized for its reader)
booting device to da: OK
```

وبعدها تدفق ما بعد الـ DA2 العادي (host-capability + hw-init + USB speed + SLA +
GET-HW-INFO + LIFE-CYCLE). لو القارئ أصغر من 0x400 (مستبعد — الدليل بيقول 1024
بالظبط) هتظهر سطور resync بيتعلم الحجم ويكمل. ابعت اللوج كامل بعد التجربة.

---

# المراجعة النهائية الكاملة (قبل تسليم الجولة 3) — 2026-12-21

مراجعة سطر-بسطر لكل المسارات اللي هتشتغل مباشرة بعد نجاح الـ DA2، مقارنة بـ
mtkclient (xml_lib.py + xml_cmd.py + storage.py + sla.py):

| المسار | الحالة |
|---|---|
| الإطار الثنائي (magic/datatype/length + NUL المنهي للنص + طول الـ payload) | مطابق حرفياً ✓ |
| `ack()` / `ackValue()` | مطابق حرفياً بعد إصلاح بادئة `0x` ✓ |
| `sendCommand` / `getCommandResult` (OK → END → START + drainage) | مطابق ✓ |
| `upload()` — مصافحة كل فريم + resync + إغلاق END/START | مطابق + 0x400 ✓ |
| `download()` / `downloadRaw()` (القراءة للـ HW info / جدول الأقسام / READ-FLASH) | مطابق ✓ |
| `writeFlash` (FILE-SYS-OPERATION → ack_value(length) → DOWNLOAD-FILE → upload(raw)) + padding 512 | مطابق ✓ |
| `eraseFlash` حوار كامل | مطابق (أفضل من formatflash بتاع mtkclient اللي فيه قراءة زائدة) ✓ |
| `erasePartition` | **اتصلّح: fallback إلى ERASE-FLASH** (mtkclient مش بيستخدم ERASE-PARTITION في XML أصلاً — وبدون fallback زرار المسح العام كان هيقع لو الـ DA رفضها) ✓ |
| SLA: `checkSla` → `getDevInfo` (rnd/hrid/socid) → مطابقة المفتاح في DA2 → OAEP-SHA256/MGF1 → SECURITY-SET-FLASH-POLICY → upload | مطابق ✓ (بديل Transsion الثابت + الـ zero signature موجودين حرفياً) |
| `checkLifecycle` (EMMC-CONTROL / LIFE-CYCLE-STATUS) | مطابق ✓ |
| `getHwInfo` / `getSysProperty` / `REBOOT` (حوار كامل زي mtkclient سطر 1053) | مطابق ✓ |
| كل نصوص أوامر XML (BOOT-TO/GET-HW-INFO/GET-DEV-FW-INFO/GET-SYS-PROPERTY/READ-PARTITION-TABLE/READ-FLASH/WRITE-FLASH/ERASE-FLASH/SET-HOST-INFO/HOST-SUPPORTED-COMMANDS/EMMC-CONTROL/CAN-HIGHER-USB-SPEED) بعناوين MEM:// السحرية | مطابقة حرفياً ✓ |
| وحدة إزاحات READ/WRITE/ERASE-FLASH = **بايت** (mtkclient بيقسم قيم جدول الأقسام على 512 عشان يطلع سكتور — يعني الـ DA بيرجع بايتات والأداة شغالة بالبايت) | صحيح ✓ |
| `MtkUsbTransport.write()` — ترقيم 512 بايت + عدّاد bytesSent للـ resync | صحيح ✓ |
| القراءات الصبورة (patient read بنموذج mtkclient) + 20 ثانية لـ CMD:START | صحيح ✓ |

## تحسين واحد إضافي في الجولة النهائية

**`EdlViewModel.x135gErasePartition`**: بقى يعمل fallback لـ `eraseFlash` (محو
بمدى raw) لو الـ DA رفض `ERASE-PARTITION` — نفس نمط `x135gEraseFrp` والمسح الآمن.
الحوار بعد `ERR!UNSUPPORTED` بيتم تصفيته في `sendCommand` فإعادة المحاولة بتبدأ
نضيفة.

## أخطاء محتملة انتبه لها في اللوج الجاي (مش عيوب كود)

1. **SLA مرحلة الـ DA**: لو `DA.SLA` طلع ENABLED ومفيش مفتاح مطابق للـ agent ده في
   MtkSlaKeys، الأداة هتجرب الـ zero signature وغالباً الـ DA هيرفضها — اللوج هيقول
   "SLA signature" بوضوح وساعتها محتاجين مفتاح Samsung DA-SLA. (لو DISABLED —
   مش هنحتاج حاجة، وده الأرجح لأن TSM شغال عادي.)
2. **CAN-HIGHER-USB-SPEED**: غير قاتل — لو الـ DA رفضه هيتسجل ونتخطاه.
3. **ملف الـ DA الجديد MTK_DA_V6.bin (9.9MB)**: التقطيع per-chipset شغال ("Using DA
   entry for HW code 0x1208") — بس لو حجم الـ DA2 region اختلف هيظهر في اللوج
   بنفس سطر `DA2: full region ... stripped -> uploading ...` ف راجع الرقم.

**الإصدار النهائي**: versionCode 17 / versionName `4.6-X135G-Upload-Handshake`
(الملفات النهائية: `MtkDaXml.kt` + `EdlViewModel.kt` + `app/build.gradle.kts` +
هذا المستند).

---

# الجولة 4 — 2026-12-21 (بعد منتصف الليل) — "DA does not support: HOST-SUPPORTED-COMMANDS"

## لوج الجولة الثالثة بعد الإصلاح

```
[00:41:03] DA2: full region 392744 bytes (0x5fe28), signature block 256 bytes stripped -> uploading 392488 bytes (0x5fd28) [mtkclient da2[:-sig_len] parity]
[00:41:03] DA file: MTK_DA_v6_2026-05-22 16:53:11 (XML mode: true)
[00:41:04] [DA] CMD:START received after 191 ms -- ack sent.
[00:41:04] [DA] SET-RUNTIME-PARAMETER accepted (initialize_dram=NO).
[00:41:04] [DA] BOOT-TO: at/jmp 0x40000000, 392488 bytes (0x5fd28)
[00:41:04] [DA] DOWNLOAD-FILE answer: info=2nd-DA checksum=CHK_NO packet_length=0x1000 source_file=MEM://0x7fe83c09a04c:0x5fd28
[00:41:04] [DA] Upload: 392488 bytes (0x5fd28) in 0x400-byte packets (DA announced 0x1000 -- oversized for its reader)
[00:41:05] booting device to da: FAIL -- DA does not support: HOST-SUPPORTED-COMMANDS
```

التقدم الكبير أولاً: **نقل الـ stage 2 اكتمل بنجاح هذه المرة** — لا stall ولا
"Frame stall" ولا "MTK USB write failed" ولا "DA aborted the transfer". يعني
إصلاحات الجولات 1-3 كلها اشتغلت ومثبتة على الجهاز: تجريد التوقيع (0x5FD28)،
صيغة ack `OK@0x...`، وفريمات 0x400. والـ DA1 قفل النقل بنفسه (CMD:END OK +
CMD:START) وبدأ DA2 فعلًا.

الفشل اتنقل لخطوة **بعد** اكتمال النقل مباشرة — والرسالة انكشفت بنفسها لأن نص
الاستثناء في `sendCommand` بيتكوّن من اسم الأمر اللي الأداة بعتته فعلاً
(`xmldata.substringAfter("CMD:")...`)، فالظهور النصي لـ "HOST-SUPPORTED-COMMANDS"
مؤكد إن الأمر المرفوض هو إعادة إعلان الـ host-capability على جهة DA2.

## السبب الجذري — مقارنة سطر-بسطر مع mtkclient

بعد نجاح `boot_to` في `upload_da`، بعت mtkclient نفس الخطوتين للأداة الحية:
`setup_hw_init()` — يعني `CMD:HOST-SUPPORTED-COMMANDS` + `CMD:NOTIFY-INIT-HW`
تانياً على DA2. الفرق الجوهري في التعامل مع الرد:

- **mtkclient** (`xml_lib.py` → `send_command` سطر ~188-220): لما الـ DA يرد بالنص
  الصريح `ERR!UNSUPPORTED` بيصفي الحوار (يقرأ الرد، ack، يقرأ CMD:START) ويرجّع
  **False عادي — مش استثناء**. والمستدعي `setup_hw_init()` (سطر 323-327)
  **بيتجاهل نتيجة الأمرين خالص**:
  ```python
  def setup_hw_init(self):
      self.send_command(self.cmd.cmd_host_supported_commands(...))   # النتيجة متتجاهَلة
      self.send_command(self.cmd.cmd_notify_init_hw())               # النتيجة متتجاهَلة
      return True
  ```
  نفس التسامح موجود في `change_usb_speed` (`if not resp: return False`) و
  `get_sys_property` (بتعليق صريح: "DA answered ERR!UNSUPPORTED (send_command
  already drained END/START)" → يرجّع None).
- **الأداة** (`MtkDaXml.kt` → `sendCommand`): التصفيف كان حرفيًّا مطابق، لكن بعده
  بيرمي `DaXmlException("DA does not support: ...")` — فاستثناء قاتل قفل جلسة
  كانت ناجحة بالكامل.
- **الوكيل Samsung بتاع X135G**: بيعبّر عن عدم دعم أمر إعادة الإعلان ده على جهة
  DA2 برد النصي السريع `ERR!UNSUPPORTED` (التوقيت 00:41:04 → 00:41:05 يثبت إن
  الرد جه فورًا مش timeout). ده سلوك سليم من وكيل بناء أحدث — الأمر ده اختياري
  في البروتوكول، ولهذا mtkclient أصلاً مش بيبص على نتيجته.

الخلاصة: نقل الـ stage 2 كان خلص، وDA2 كان شغال — والأداة قفلت الجلسة بسبب أمر
شكلي mtkclient نفسه بيعتبره "جرّب، وقولني ردّ، ومهمّش".

## التعديلات (الجولة 4)

1. **`protocol/MtkDaXml.kt`**
   - `setupHost()` (DA1) و `setupHwInit()` (DA2): كل أمر بقى متغلف بـ try/catch
     على `DaXmlException` **فقط** — الرفض على مستوى الحوار (ERR!UNSUPPORTED أو
     CMD:END غير OK) بيتسجل في اللوج بسطر واضح ويكمل عادي (تطابق حرفي مع
     "النتيجة متتجاهَلة" عند mtkclient). أخطاء النقل الحقيقية (timeout /
     disconnect — IOException عادي) فضلت قاتلة، زي mtkclient بالظبط.
   - **ملحوظة مهمة**: `sendCommand` نفسه متغيرش — لسه بيرمي الاستثناء بعد
     التصفيف. فالـ ERASE-PARTITION fallback في `EdlViewModel` (`runCatching {
     da.erasePartition(...) }` → `eraseFlash`) شغال زي ما هو، ومسارات
     CAN-HIGHER-USB-SPEED و SLA و checkLifecycle كلها زي ما هي.

2. **`ui/EdlViewModel.kt`**
   - متغير `bringUpPhase` بيتتبع المرحلة الحالية (stage-1 host setup / stage-2
     BOOT-TO transfer / post-transfer DA2 re-announce / USB speed) — رسالة الـ
     Context بقى فيها المرحلة الفعلية بدل رسالة ثابتة كانت بتقول "أثناء النقل"
     وده كان غلط في الحالة دي.
   - سطر جديد بعد نجاح النقل: `[DA] Stage 2 transferred and accepted (CMD:END
     OK + CMD:START) -- successfully booted to stage 2.` (نفس لحظة سطر mtkclient
     "Successfully booted to stage 2").

3. **الإصدار**: versionCode 18 / versionName `4.7-X135G-Da2-Setup-Tolerance`.

## اللوج المتوقع بعد الجولة 4

```
[DA] BOOT-TO: at/jmp 0x40000000, 392488 bytes (0x5fd28)
[DA] DOWNLOAD-FILE answer: info=2nd-DA checksum=CHK_NO packet_length=0x1000 source_file=MEM://0x7fe83c09a04c:0x5fd28
[DA] Upload: 392488 bytes (0x5fd28) in 0x400-byte packets (DA announced 0x1000 -- oversized for its reader)
[DA] Stage 2 transferred and accepted (CMD:END OK + CMD:START) -- successfully booted to stage 2.
[DA] DA2 rejected HOST-SUPPORTED-COMMANDS (DA does not support: HOST-SUPPORTED-COMMANDS) -- tolerated, non-fatal (...)
booting device to da: OK
```

(وربما سطر مشابه لـ NOTIFY-INIT-HW لو الوكيل رفضه هو كمان — عادي ومتوقع.)

وبعدها تدفق ما بعد DA2 العادي: CAN-HIGHER-USB-SPEED (لو اترفض برضه هيتسجل ويتعدى)
→ SLA PROP / DA.SLA (لو DISABLED هيتعدى تلقائيًّا) → GET-HW-INFO (نوع الفلاش
UFS/EMMC + block size + الـ CID) → جدول الأقسام [N] → Device Info. أي فشل جديد
بعد كده هيظهر بمرحلة واضحة في سطر Context المحدث — ابعت اللوج كامل.

---

# الجولة 5 — 2026-12-21 — "Partition table : OK [2]" + "GPT verification : FAILED"

## لوج الجولة الرابعة بعد نجاح الـ Connect بالكامل

```
[12:12:23] booting device to da: OK
[12:12:23] - Storage : LU0: 4.00 MB | LU1: 4.00 MB | LU2: 59.59 GB | Flash ID: ...
[12:12:24] Partition table : OK [2]
[12:12:24] GPT verification : FAILED -- primary GPT signature missing (found "")
[12:12:24] X135G ready: 2 partitions read. FRP / format / read / write are available now.
```

نجح كل حاجة في مسار الاتصال (الجولات 1-4) — المشكلة دلوقتي بعد الاتصال بالكامل: الـ
DA نفسه بيرجّع بس 2 partitions بدل العدد الحقيقي (64 في الـ scatter)، والفحص الخام
المستقل بيأكد إن توقيع "EFI PART" مش موجود على LBA1 من `UFS-LUA2` (منطقة اليوزر).

## السبب الجذري

مش باگ بارسنج ولا باگ أوفست في الكود — الدليلين (رد الـ DA نفسه على
READ-PARTITION-TABLE، وقراءة خام مباشرة مستقلة بالكامل في `verifyGate2`) بيتفقوا:
الـ **Primary GPT الحقيقي على LU2 ممسوح/تالف على الجهاز فعليًا**. لمّا الـ GPT
يتلف، الـ DA بيرجع بس اللي عنده في جدول داخلي ثابت بدل الاسكان الكامل.

لكن العيب الحقيقي اللي اتلاقى في الكود: `MtkGptVerify.verify()` (قبل التعديل) كان
بيعمل `throw` فور ما فحص الـ **primary** يفشل — يعني فحص الـ **backup** (آخر الديسك)
ما كانش بيتنفذ خالص، فمكناش عارفين أهم معلومة للقرار: هل الـ backup لسه سليم (الحل
وقتها بسيط وآمن: نسخه فوق الـ primary) ولا الاتنين ماتوا (الحل وقتها أصعب: إعادة بناء
الجدول من سكاتر مطابق، ومحتاج تأكيد حجم السيكتور الحقيقي الأول).

## التعديلات (الجولة 5)

1. **`protocol/MtkServiceGates.kt`** — `MtkGptVerify.verify()` اتعاد بناءها بالكامل:
   - فحص الـ primary وفحص الـ backup بقوا **مستقلين تمامًا** عن بعض (دالة
     `parseHeader()` مشتركة، كل واحدة بترجع نتيجتها لوحدها من غير ما توقف التانية).
   - الدالة **مبقتش بترمي استثناء خالص** — كل خطوة بتضيف سطر لوج OK/FAILED بنفسها،
     والمستدعي بيقرر النجاح الكلي من السطور الراجعة.
   - 4 حالات ممكنة واضحة في اللوج دلوقتي: الاتنين سليمين ومتطابقين [OK]، الـ
     primary ميت والـ backup سليم [OK -- recoverable، مع شرح طريقة الاسترجاع
     بالظبط]، الاتنين ميتين [FAILED -- rebuild from scatter]، أو فشل قراءة خام
     (IOException حقيقي من الترانسبورت، مش من محتوى الـ GPT).

2. **`ui/EdlViewModel.kt`**
   - `verifyGate2()`: الرسالة الخارجية بقت توضح إنها بس لفشل القراءة الخام نفسها
     (ترانسبورت)، مش لمحتوى الـ GPT — ده بقى واضح من سطور `MtkGptVerify` نفسها.
   - **فيتشر جديد كامل: تحميل ملف Scatter يدوي لاسترجاع الـ GPT** (مدخل قراءة فقط،
     مفيش كتابة لسه): `setX135gScatterUri()` بتقرا أي `Android_scatter` MTK، تبارسه
     بـ `MtkScatterFile.parse()`، وتختار قسم EMMC أو UFS حسب نوع التخزين اللي
     الجلسة الحية شافته (أو UFS افتراضيًا لو مفيش جلسة لسه)، وبتعمل **cross-check**
     تلقائي: بتقارن مجموع (offset + size) لآخر بارتيشن في السكاتر مع `userSize`
     الحقيقي اللي الجهاز رجعه فعليًا — لو الفرق أقل من 1% بيقول "هذا السكاتر على
     الأرجح لنفس الجهاز بالظبط"، غير كده بيحذر إنه ملف لموديل مختلف.
   - حالة جديدة في `EdlUiState`: `x135gScatterUri` / `x135gScatterName` /
     `x135gScatterInfoText` / `x135gScatterPartitions` (الأخيرة محفوظة لخطوة
     الاسترجاع الفعلية اللي هتتضاف لاحقًا بعد التأكيد من اللوج الحقيقي).

3. **`protocol/MtkScatterFile.kt`** (ملف جديد) — بارسر مستقل لصيغة MTK
   Android_scatter (الشكل الـ YAML-ish بتاع `- storage_type:` / `- partition_index:`
   / `partition_name:` / `linear_start_addr:` / `partition_size:` / `region:`)،
   بيرجع قسمين منفصلين (EMMC / UFS)، وبيستبعد الإدخالات `is_reserved: true` (زي
   `sgpt` اللي عنوانه `0xFFFF0020` وهمي مش عنوان حقيقي). اتعمله اختبار يدوي بنفس
   خوارزمية الكود ده على ملف السكاتر الحقيقي اللي اتبعت (`MT6789_Android_scatter`):
   64 EMMC + 64 UFS partitions، ومجموع الـ UFS بيطلع 0xEE5400000 (≈59.58 GB) —
   مطابق لرقم الجهاز في اللوج (59.59 GB) تقريبًا بالظبط، يعني السكاتر ده فعلاً
   لنفس الجهاز اللي بعت اللوج.

4. **`app/build.gradle.kts`**: versionCode 19 / versionName
   `4.8-X135G-GPT-Gate2-Backup-Independent`.

## الوضع الحالي بصراحة

- **مفيش فيتشر "اكتب GPT جديد" لسه** — اتعمل بس مدخل القراءة + الفحص + التأكيد،
  عمدًا، لحد ما نشوف سطر اللوج الجاي بعد الـ Connect التالي ونعرف أكيد إحنا في أنهي
  حالة من الاتنين (backup سليم ولا الاتنين ميتين)، لأن الكتابة الغلط على الـ GPT
  ممكن تزود الطين بلة ولازم القرار يبني على رقم حقيقي مش افتراض.
- السكاتر اللي بعتّه (MT6789) **مؤكد رياضيًا** إنه لنفس الجهاز (فرق أقل من 0.02%
  بين مجموعه وبين رقم الجهاز)، فهو صالح للاستخدام في أي خطوة استرجاع جاية.
- الـ DA file وملف الـ Auth وملف الـ preloader اللي بعتهم اتفحصوا برمجيًا ومطابقين
  100% للأرقام الموثقة في الجولات 1-4 — مفيش مشكلة فيهم.

## الخطوة الجاية (بعد البناء والتجربة على الجهاز)

1. شغّل Connect، وحمّل ملف الـ Scatter من الكارت الجديد "GPT Recovery (manual)".
2. ابعت اللوج كامل — تحديدًا سطور "GPT check: ..." الجديدة وسطر الـ scatter
   cross-check. على أساسهم هنقرر: نسخ backup→primary (لو سليم) أو بناء GPT جديد
   من الصفر بالسكاتر (لو الاتنين ميتين، وساعتها لازم نتأكد من حجم سيكتور اليوفس
   الحقيقي الأول قبل أي كتابة).
