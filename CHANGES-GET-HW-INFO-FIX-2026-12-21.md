# CHANGES — متابعة 2026-12-21 — إصلاح "GET-HW-INFO: unexpected response"

## خبر كويس الأول

اللوج اللي بعتهه (الساعة 01:34) بيثبت إن **كل إصلاحات الجولات الأربعة السابقة
شغالة 100% على جهازك فعليًا**:

```
[01:34:22] [DA] Upload: 392488 bytes (0x5fd28) in 0x400-byte packets (DA announced 0x1000 -- oversized for its reader)
[01:34:24] [DA] Stage 2 transferred and accepted (CMD:END OK + CMD:START) -- successfully booted to stage 2.
[01:34:24] [DA] DA2 rejected HOST-SUPPORTED-COMMANDS ... -- tolerated, non-fatal
[01:34:24] booting device to da: OK
```

رفع stage 2 كامل، DA2 اشتغل، والـ"booting device to da" بقى OK. الفشل بقى
بعد كده خالص، في أول أمر بعد نجاح الإقلاع: **GET-HW-INFO**.

## السبب الجذري (باگ تاني في `MtkDaXml.kt`، مش في جهازك)

```
[01:34:24] ERROR: X135G: Connect (MTK BROM/Preloader) failed. GET-HW-INFO: unexpected response
```

دالة `getHwInfo()` كانت بتاخد **قيمة الرجوع بتاعة `sendCommand(..., noack = true)`
نفسها** وتتعامل معاها كأنها رد الـ DA (`CmdUp`):

```kotlin
val r = sendCommand(cmdGetHwInfo(), noack = true)
if (r !is CmdUp) throw DaXmlException("GET-HW-INFO: unexpected response")
```

بس `sendCommand(..., noack = true)` بترجع `true` (Boolean عادي) فور ما تقرا
"OK" بس — **من غير ما تقرا فريم الرد الحقيقي (`CMD:UPLOAD-FILE`) خالص**. قراءة
الفريم ده لازم تتعمل بنداء منفصل لـ `getCommandResult()` بعدها.

كل الأماكن التانية اللي بتستخدم `noack = true` (`getDevInfo`,
`readPartitionTable`, `readFlashTo`, `writeFlash`, `checkLifecycle`,
`getSysProperty`) كانت بتعمل الحاجة الصح: بتتجاهل رجوع `sendCommand` وتنادي
`getCommandResult()` بعدها لوحدها. `getHwInfo` كانت الاستثناء الوحيد.

النتيجة: `r` كانت دايمًا `true` (Boolean)، و`r !is CmdUp` دايمًا بيطلع صح، يعني
**GET-HW-INFO كانت هتفشل بالشكل ده على أي جهاز وفي كل مرة**، مش حاجة خاصة
بجهازك -- وده اللي فسّر ليه ظهر فجأة دلوقتي: لأنه أول مرة الكود بيوصل للمرحلة
دي أصلًا بعد نجاح الإصلاحات السابقة.

## الإصلاح

```kotlin
fun getHwInfo(): StorageInfo {
    sendCommand(cmdGetHwInfo(), noack = true)
    val r = getCommandResult()
    if (r !is CmdUp) throw DaXmlException("GET-HW-INFO: unexpected response")
    ...
```

## اللوج المتوقع بعد الإصلاح

```
[DA] booting device to da: OK
Storage : ... | Flash ID: ...
Partition table : OK [N]
GPT check: ...
SLA PROP : ...
Reading Device Info : OK [...]
X135G ready: N partitions read. FRP / format / read / write are available now.
```

لو ظهر فشل جديد بعد كده (مثلاً في `readPartitionTable` أو `GPT check`)، ابعت
اللوج كامل زي ما بتعمل -- نفس أسلوب التشخيص.
