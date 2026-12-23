# Manga FOX V5.1.0 — @N5CR4

مشروع Android مكتوب بـ Kotlin لترجمة صفحات المانجا والمانهوا، مع OCR ومعالجة محلية وإدارة نصوص الفقاعات وملفات الصفحات.

## محركات الترجمة

- **OCR محلي متعدد المحركات:** يفحص اللغة من صورة مصغّرة، ثم يشغّل محركات ML Kit ذات القرائن الفعلية معاً عند اكتشاف صفحة مختلطة، ويحتفظ أيضاً بالنصوص القصيرة ذات الحرف الواحد. يحدد لغة النصوص المكتوبة بالأحرف اللاتينية قبل استخدام مترجم ML Kit المناسب بدلاً من افتراض أنها إنجليزية.
- **Qwen محلي:** محرك GGUF يعمل على الجهاز عبر llama.cpp. يتضمن أوضاعاً سريعة ومتوازنة ودقيقة، ويعود التطبيق إلى مسار ML Kit عند تعذر تشغيله.
- **API سحابي مجاني اختياري:** Qwen3.8 27B عبر OpenRouter (`qwen/qwen3.8-27b:free`) أو الراوتر المجاني `openrouter/free` الذي يختار نموذجاً مجانياً متاحاً. لا يقبل مسار التطبيق معرفات مدفوعة ولا يحوّل إليها تلقائياً.
- **ذاكرة المصطلحات والشخصيات:** تُستخدم لتوحيد الأسماء والألقاب ونبرة الشخصيات، مع إعطاء الأولوية للمدخلات المرتبطة بنص الصفحة.
- **السياق المتتابع:** تُمرّر آخر الفقاعات وترجماتها العربية إلى الدفعة التالية، كما تُحفظ عينة من سياق الصفحة السابقة.

## إعداد الترجمة السحابية المجانية

1. افتح إعدادات التطبيق ثم إعدادات اللغة والترجمة.
2. اختر مزود **OpenRouter · نماذج مجانية فقط**.
3. اختر `qwen/qwen3.8-27b:free` للبدء مع Qwen، أو `openrouter/free` لترك اختيار نموذج مجاني متاح للراوتر.
4. أنشئ مفتاحاً مجانياً من OpenRouter، ثم أدخله عبر **إعداد مفتاح API أو استبداله**.
5. استخدم **اختبار اتصال API المحفوظ** ثم فعّل الترجمة السياقية السحابية.

المسار يقبل فقط معرف Qwen المجاني المحدد أو `openrouter/free` الذي يوجّه إلى نماذج مجانية. صفحة Qwen تعرض سعراً قدره 0$؛ وتحدد OpenRouter للنماذج `:free` حدّاً يصل إلى 20 طلباً في الدقيقة و50 طلباً يومياً للحساب المجاني، وقد تتغير الحدود والتوافر. استخدم Qwen المحلي للفصول الطويلة حتى لا تعتمد على حصة سحابية محدودة. مفاتيح API تحفظ مشفرة محلياً باستخدام Android Keystore وAES/GCM.

**الخصوصية:** عند تشغيل المحرك السحابي، يرسل التطبيق نصوص OCR المستخرجة والقاموس وبيانات الشخصيات إلى OpenRouter، ولا يرسل صور الصفحات في مسار الترجمة النصية. اتركه معطلاً إذا كنت تريد المعالجة المحلية فقط. لا تضع المفتاح داخل ملفات المشروع أو Git أو سجلات البناء.

## البناء

المتطلبات المستخدمة في إعداد المشروع:

- JDK 17
- Android SDK Platform 34 وBuild Tools 34.0.0
- Gradle Wrapper 8.14
- Android NDK/CMake حسب إعدادات البيئة المستعملة لبناء المكتبة الأصلية

لبناء نسخة Debug محلياً:

```bash
./gradlew --no-daemon :app:assembleDebug -x lint -x test
```

يوجد سير عمل GitHub Actions في `.github/workflows/build-android.yml` يمكن تشغيله يدوياً من تبويب Actions بعد رفع المشروع إلى مستودعك.

## ملفات أساسية

- `app/src/main/java/com/manga/fox/MainActivity.kt` — واجهة التطبيق ومسار OCR والترجمة والتخزين.
- `app/src/main/java/com/manga/fox/MangaFoxBubbleMask.kt` — القناع الهندسي المستخرج من بكسلات الفقاعة ويُستخدم في الإزالة والرسم.
- `app/src/main/java/com/manga/fox/MangaFoxHeroArtView.kt` — الرسم المتجهي الأصلي لهوية V5.
- `app/src/main/java/com/manga/fox/MangaFoxLocalLlm.kt` — تحميل Qwen المحلي وترجمة السياق.
- `app/src/main/AndroidManifest.xml` — صلاحيات التطبيق وخدمة العدسة.
- `app/build.gradle` — إعدادات Android والمكتبات.

## واجهة Manga FOX V5

- رأس رئيسي تحريري يحمل رسم ثعلب متجهي أصلي، مع رف أغلفة أفقي من الأعمال المحفوظة.
- شريط تنقل سفلي: الرئيسية، الترجمة، مكتبتي، الاستوديو، والمزيد.
- لوحة رئيسية تعرض رف الأغلفة، متابعة القراءة، الإحصائيات، الاختصارات، وحالة الأذونات.
- تظل صفحات الجودة والمعجم والأرشيف والثيمات والإعدادات متاحة من قائمة «المزيد».
- الثيم الافتراضي أسود/بنفسجي، مع استمرار دعم الثيمات المدمجة والمستوردة.
- استوديو العدسة يتيح 12 لوناً، معاينة مباشرة، تخصيص الرمز والحجم والشفافية، والاختيار بين اللون وصورة الخلفية.
- أيقونة التطبيق تستخدم رسماً متجهياً لقناع الثعلب متناسقاً مع اللون البنفسجي.

## سجل التعديلات

راجع [CHANGELOG_N5CR4_V5.1_TranslationRecovery.md](CHANGELOG_N5CR4_V5.1_TranslationRecovery.md) لإصلاحات V5.1.0، و[CHANGELOG_N5CR4.md](CHANGELOG_N5CR4.md) لتفاصيل الإصدارات السابقة.

---

**تطوير وحقوق المشروع: @N5CR4**


## إصلاحات V4

راجع [CHANGELOG_N5CR4_V4_BubbleRender.md](CHANGELOG_N5CR4_V4_BubbleRender.md) لتفاصيل إصلاح حدود تنضيد الفقاعة وإزالة النص وإعادة بنائه. لم يتم تأكيد بناء APK بسبب تعذر الوصول إلى خادم Gradle من بيئة العمل.


## V4 Bubble Render Reliability · @N5CR4
- Speech-balloon interior is used as the actual Arabic text layout region after verified OCR-to-balloon association.
- Local multi-pass glyph inpainting replaces the prior flat-patch erasure behavior.
- OCR candidates with overlapping geometry and near-identical recognition are deduplicated more reliably.
- OpenRouter supports the pinned Qwen3.8 27B free endpoint or the free-only `openrouter/free` router. Paid model IDs are rejected by this provider path.
- See `CHANGELOG_N5CR4_V4_BubbleRender.md` and `FREE_TRANSLATION_SOURCES_N5CR4_AR.md` for limits and validation notes.

- قائمة اختبار قبول نتائج PDF: `QA_ACCEPTANCE_GG_PDF_N5CR4_AR.md`.

- مصادر الترجمة المجانية وحدودها: `FREE_TRANSLATION_SOURCES_N5CR4_AR.md`.
- حالات الفشل والقبول على ملف `gg.pdf`: `QA_ACCEPTANCE_GG_PDF_N5CR4_AR.md`.


## محرك الفقاعات V5

- `MangaFoxBubbleMask.kt` يستخرج قناعاً بكسلياً من منطقة الفقاعة بدلاً من تخمين حدودها من مستطيل OCR.
- محو النص والرسم العربي يستخدمان القناع نفسه؛ وعند فشل الثقة لا تُلمس المنطقة.
- `MangaFoxHeroArtView.kt` رسم متجهي أصلي لهوية الصفحة الرئيسية.
- راجع `CHANGELOG_N5CR4_V5_PixelBubbleStudio.md` و`QA_ACCEPTANCE_GG_PDF_N5CR4_AR.md`.
- تم اختبار القناع على أشكال اصطناعية فقط؛ بناء APK واختبار PDF على هاتف لم يتما بعد بسبب تعذر تنزيل Gradle من البيئة الحالية.

## التحقق وحالة البناء V5

راجع `BUILD_AND_TEST_STATUS_N5CR4_V5_AR.md` لمعرفة الاختبارات التي اجتازت والفحوص التي لم يمكن إجراؤها.


## إصلاحات الترجمة V5.1.0

- دعم إعادة توجيه OpenRouter المجاني `openrouter/free` دون رفضه في حارس التنفيذ.
- تحسين تمييز اليابانية والصينية في الصفحات التي تحتوي على كانجي مشترك.
- تقسيم فقاعات CJK الطويلة مع مراعاة علامات الترقيم.
- تقسيم MyMemory وفق حد بايتات UTF-8 بدلاً من إهمال الفقاعات الطويلة.
- راجع `CHANGELOG_N5CR4_V5.1_TranslationRecovery.md` لسجل الإصلاحات والتحقق.
