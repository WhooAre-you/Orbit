package app.orbit

import android.content.Context
import java.util.Locale

/**
 * In-app language: English (default) or Arabic, chosen in Tools and
 * persisted in prefs ("lang" = "en" | "ar"). UI strings are written in
 * English at the call site and passed through [t]; Arabic translations
 * live in one map so coverage is easy to audit. User data (app names,
 * file names, group/category/subject names, schedule titles) is never
 * translated — only fixed UI text, plus the two default category names.
 */
object L {
    var ar: Boolean = false
        private set

    fun init(ctx: Context) {
        ar = ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE)
            .getString("lang", "en") == "ar"
    }

    fun set(ctx: Context, arabic: Boolean) {
        ar = arabic
        ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE).edit()
            .putString("lang", if (arabic) "ar" else "en").apply()
    }

    /** Locale for dates/times; Western digits in both languages. */
    fun locale(): Locale =
        if (ar) Locale.Builder().setLanguage("ar").setRegion("EG")
            .setExtension('u', "nu-latn").build()
        else Locale.getDefault()

    // Bidi-isolate an embedded name so Latin file/app names do not
    // reorder or break the surrounding Arabic line.
    fun iso(s: String): String = if (ar) "\u2066$s\u2069" else s

    fun t(s: String): String {
        if (!ar) return s
        MAP[s]?.let { return it }
        for ((re, tpl) in TEMPLATES) {
            val m = re.matchEntire(s) ?: continue
            var out = tpl
            for (i in 1 until m.groupValues.size)
                out = out.replace("{$i}", iso(m.groupValues[i]))
            return out
        }
        return s
    }

    private val TEMPLATES: List<Pair<Regex, String>> = listOf(
        Regex("""Open (.+) files""") to "افتح ملفات {1}",
        Regex("""Added to (.+)""") to "اتضافت إلى {1}",
        Regex("""(.+) is now the priority category""") to "{1} بقى تصنيف الأولوية",
        Regex("""(.+) is coming in a later version""") to "{1} جاي في نسخة جاية",
        Regex("""Add page after (\d+)""") to "ضيف صفحة بعد صفحة {1}",
        Regex("""⌕ {2}Search (\d+) apps""") to "⌕  ابحث في {1} تطبيق",
        Regex("""(\d+) files?""") to "{1} ملف",
        Regex("""Orbit (.+) update""") to "تحديث Orbit {1}",
        Regex("""Downloading Orbit (.+)""") to "بينزّل Orbit {1}",
        Regex("""Orbit (.+) ready""") to "Orbit {1} جاهز",
        Regex("""Orbit (.+) is available\. Allow Orbit to install updates so it can download and install it for you\.""")
            to "Orbit {1} متاح. اسمح لـ Orbit يثبّت التحديثات عشان ينزّله ويثبّتهولك.",
        Regex("""in (\d+)d (\d+)h""") to "بعد {1} يوم و{2} ساعة",
        Regex("""in (\d+)h (\d+)m""") to "بعد {1} ساعة و{2} دقيقة",
        Regex("""in (\d+)m""") to "بعد {1} دقيقة"
    )

    private val MAP: Map<String, String> = mapOf(
        // Nav / chrome
        "⌂\nHome" to "⌂\nالرئيسية",
        "⚙\nTools" to "⚙\nأدوات",
        "▤\nFiles" to "▤\nملفات",
        "▦\nAll" to "▦\nالكل",
        "Home" to "الرئيسية", "Tools" to "أدوات", "Study" to "دراسة",
        "All" to "الكل", "All apps" to "كل التطبيقات",
        "Good morning" to "صباح الخير",
        "Good afternoon" to "نهارك سعيد",
        "Good evening" to "مساء الخير",
        "⌕  Search apps and tools" to "⌕  ابحث في التطبيقات والأدوات",
        "Search apps" to "ابحث في التطبيقات",
        "Search everything" to "ابحث في كل حاجة",
        // Home
        "Nearest thing" to "أقرب حاجة",
        "Nearest thing card" to "كارت أقرب حاجة",
        "Nothing scheduled" to "مفيش مواعيد",
        "Nothing scheduled yet" to "لسه مفيش مواعيد",
        "Your nearest thing will live here" to "أقرب حاجة عندك هتظهر هنا",
        "＋  Add schedule" to "＋  ضيف ميعاد",
        "Open subject files" to "افتح ملفات المادة",
        "Daily apps" to "تطبيقاتك اليومية",
        "My tools" to "أدواتي",
        "Edit" to "عدّل", "Done" to "خلاص",
        "Nothing here yet. Tap Edit to add apps." to "لسه فاضي. دوس عدّل عشان تضيف تطبيقات.",
        "Use ◀ ▶ to reorder, ✕ to remove. Long-press a group chip to rename or delete it."
            to "استخدم ◀ ▶ للترتيب و✕ للحذف. اضغط مطولاً على مجموعة عشان تعيد تسميتها أو تحذفها.",
        "Long-press an app to edit this section."
            to "اضغط مطولاً على تطبيق عشان تعدّل القسم ده.",
        "+ Group" to "+ مجموعة", "Group filters" to "فلاتر المجموعات",
        "New group" to "مجموعة جديدة",
        "Group name, e.g. AI or Social" to "اسم المجموعة، زي AI أو Social",
        "Group name" to "اسم المجموعة",
        "Rename group" to "غيّر اسم المجموعة",
        "Delete group" to "احذف المجموعة",
        "+ Add app" to "+ ضيف تطبيق",
        "Pick from installed apps" to "اختار من التطبيقات المثبتة",
        "Add app" to "ضيف تطبيق",
        "App not found" to "التطبيق مش موجود",
        "Pin to Home" to "ثبّت في الرئيسية",
        "Remove from Home" to "شيل من الرئيسية",
        "Pinned to Home" to "اتثبّت في الرئيسية",
        "Removed from Home" to "اتشال من الرئيسية",
        "Add to group…" to "ضيف لمجموعة…",
        "Add to group" to "ضيف لمجموعة",
        "+ New group" to "+ مجموعة جديدة",
        "Tap to open. Long-press to pin or add to a group."
            to "دوس للفتح. اضغط مطولاً للتثبيت أو الإضافة لمجموعة.",
        // Schedule
        "Schedule" to "المواعيد",
        "Upcoming" to "اللي جاي", "Past" to "اللي فات",
        "Exams" to "امتحانات", "Other" to "حاجات تانية",
        "+ Category" to "+ تصنيف",
        "New category" to "تصنيف جديد",
        "Category name" to "اسم التصنيف",
        "Rename category" to "غيّر اسم التصنيف",
        "Delete category" to "احذف التصنيف",
        "★ Make priority on Home" to "★ خلّيه الأولوية في الرئيسية",
        "Long-press a category to rename, delete, or make it the ★ priority shown first on Home."
            to "اضغط مطولاً على تصنيف عشان تعيد تسميته أو تحذفه أو تخلّيه ★ الأولوية اللي بتظهر الأول في الرئيسية.",
        "+ Add item" to "+ ضيف ميعاد",
        "Title, date and time — stored on this phone"
            to "العنوان والتاريخ والوقت — محفوظة على التليفون ده",
        "Your nearest things" to "أقرب حاجات عندك",
        "Add item" to "ضيف ميعاد", "Edit item" to "عدّل الميعاد",
        "Title" to "العنوان", "DATE" to "التاريخ", "TIME" to "الوقت",
        "+ New" to "+ جديد",
        "★  Make this category the priority" to "★  خلّي التصنيف ده الأولوية",
        "No linked subject" to "من غير مادة مرتبطة",
        "Linked subject" to "المادة المرتبطة",
        "now" to "دلوقتي", "day" to "يوم", "days" to "أيام",
        "hour" to "ساعة", "hours" to "ساعات", "min" to "دقيقة",
        // Tools
        "Customize" to "تخصيص",
        "Appearance" to "المظهر",
        "Background and accent colors" to "ألوان الخلفية والأكسنت",
        "Home layout" to "ترتيب الرئيسية",
        "Reorder or hide home sections" to "رتّب أو اخفي أقسام الرئيسية",
        "PDF tools" to "أدوات PDF",
        "Open PDF" to "افتح PDF",
        "Open file" to "افتح ملف",
        "Recent" to "الأخيرة",
        "Page" to "صفحة",
        "Home" to "الرئيسية",
        "View, highlight, add or delete pages" to "اعرض وعلّم وضيف أو احذف صفحات",
        "Images to PDF" to "صور إلى PDF",
        "Pick images, get one PDF" to "اختار صور وخد PDF واحد",
        "Merge PDFs" to "ادمج PDF",
        "Pick PDFs in order, get one PDF" to "اختار ملفات PDF بالترتيب وخد ملف واحد",
        "Pick PDFs in order · text stays searchable"
            to "اختار بالترتيب · النص يفضل قابل للبحث",
        "Pages are copied as-is: text stays selectable and searchable in the result. If a file cannot be opened that way, Orbit will ask before merging it as images instead. The original files stay unchanged."
            to "الصفحات بتتنسخ زي ما هي: النص يفضل يتحدد ويتفتش عليه في الناتج. لو ملف معرفش يتفتح كده، Orbit هيسأل قبل ما يدمجه كصور. الملفات الأصلية زي ما هي.",
        "Orbit could not copy these pages with their text"
            to "Orbit معرفش ينسخ الصفحات دي بنصها",
        "Merge as images instead? Text will not be selectable or searchable in the result."
            to "ادمج كصور بدل كده؟ النص مش هيتحدد ولا هيتفتش عليه في الناتج.",
        "Merge as images" to "ادمج كصور",
        "Coming later" to "جاي بعدين",
        "Scheduled tool" to "أداة مجدولة",
        "Runs once a day on its own" to "بتشتغل مرة كل يوم لوحدها",
        "Expenses" to "المصروفات",
        "Light money and expense tracking" to "متابعة خفيفة للفلوس والمصروفات",
        "Trim & compress" to "قص وضغط",
        "Video and audio, to save space" to "فيديو وصوت، عشان توفّر مساحة",
        "My files" to "ملفاتي",
        "Cloud drive and course materials" to "الدرايف ومواد الكلية",
        "Screen recording" to "تسجيل الشاشة",
        "Later phase" to "مرحلة جاية",
        "Check for updates" to "دوّر على تحديثات",
        "Open, highlight, merge" to "افتح وعلّم وادمج",
        "Subject folders" to "فولدرات المواد",
        "Your folders" to "فولدراتك",
        "Language" to "اللغة",
        "App language" to "لغة البرنامج",
        // Appearance / layout
        "Background" to "الخلفية", "Accent" to "الأكسنت",
        "True black" to "أسود حقيقي", "Charcoal" to "فحمي",
        "Navy" to "كحلي", "Deep purple" to "بنفسجي غامق",
        "Forest" to "أخضر غامق", "White" to "أبيض",
        "Silver" to "فضي", "Blue" to "أزرق", "Teal" to "تركوازي",
        "Green" to "أخضر", "Orange" to "برتقالي", "Pink" to "وردي",
        "Gold" to "دهبي",
        "Custom background, e.g. #101820" to "خلفية مخصصة، زي #101820",
        "Custom accent, e.g. #7C3AED" to "أكسنت مخصص، زي #7C3AED",
        "Apply" to "طبّق",
        "Enter a hex color like #101820" to "دخّل لون هيكس زي #101820",
        "Reset colors" to "رجّع الألوان",
        "Back to white/silver on true black" to "رجوع للأبيض والفضي على الأسود",
        "Reorder sections with ↑ ↓, or hide ones you don't use. Nothing is fixed."
            to "رتّب الأقسام بـ ↑ ↓ أو اخفي اللي مش بتستخدمه. مفيش حاجة ثابتة.",
        "Show" to "اظهر",
        // Study / files
        "Link each subject to its folder on the phone. Files open inside Orbit: PDF, images and video. Word/PowerPoint open in your file viewer app."
            to "اربط كل مادة بفولدرها على التليفون. الملفات بتفتح جوه Orbit: PDF وصور وفيديو. وWord/PowerPoint بيفتحوا في برنامج عرض الملفات عندك.",
        "No subjects yet." to "لسه مفيش مواد.",
        "Tap to open its folder · long-press to rename or remove"
            to "دوس عشان تفتح الفولدر · اضغط مطولاً لإعادة التسمية أو الحذف",
        "+ Add subject" to "+ ضيف مادة",
        "Name it, then pick its folder" to "سمّيها وبعدين اختار فولدرها",
        "Add subject" to "ضيف مادة", "Subject name" to "اسم المادة",
        "Subject" to "مادة",
        "Old study list" to "قايمة الدراسة القديمة",
        "From v0.1" to "من v0.1",
        "Rename" to "غيّر الاسم",
        "Rename subject" to "غيّر اسم المادة",
        "Remove subject" to "احذف المادة",
        "↻ Refresh" to "↻ حدّث",
        "No supported files here" to "مفيش ملفات مدعومة هنا",
        "Supported: PDF, Word, PowerPoint, images, video."
            to "المدعوم: PDF وWord وPowerPoint وصور وفيديو.",
        "Folder" to "فولدر",
        "PDF · opens in Orbit" to "PDF · بيفتح في Orbit",
        "Image · opens in Orbit" to "صورة · بتفتح في Orbit",
        "Video · plays in Orbit" to "فيديو · بيشتغل في Orbit",
        "Opens in your file viewer" to "بيفتح في برنامج عرض الملفات",
        "Could not read that folder" to "مقدرتش أقرا الفولدر ده",
        "No app can open this file" to "مفيش برنامج يقدر يفتح الملف ده",
        "Could not load image" to "مقدرتش أحمّل الصورة",
        "Could not play this video" to "مقدرتش أشغّل الفيديو ده",
        "Tap the video for play/pause and seek controls."
            to "دوس على الفيديو للتشغيل والإيقاف والتقديم.",
        "− Zoom" to "− صغّر", "+ Zoom" to "+ كبّر",
        // PDF viewer
        "Mark" to "علّم", "Highlight" to "تعليم", "Highlight ON" to "التعليم شغال",
        "Nothing to undo" to "مفيش حاجة تتراجع",
        "Undo" to "تراجع", "New" to "جديد", "Delete" to "احذف",
        "Pics" to "صور",
        "Images" to "صور", "Merge" to "ادمج", "More" to "المزيد",
        "Blank page" to "صفحة فاضية", "Image page" to "صفحة صورة",
        "Save copy with highlights" to "احفظ نسخة بالتعليمات",
        "Clear highlights on this page" to "امسح تعليمات الصفحة دي",
        "Pinch or double-tap to zoom · scroll for pages · edits save as a new PDF, original untouched."
            to "قرّب صوابعك أو دوس مرتين للتكبير · مرّر للصفحات · التعديلات بتتحفظ PDF جديد والأصلي زي ما هو.",
        "Could not open this PDF" to "مقدرتش أفتح الـPDF ده",
        "This PDF has only one page" to "الـPDF ده صفحة واحدة بس",
        "Saving PDF…" to "بيحفظ الـPDF…",
        "PDF saved" to "الـPDF اتحفظ",
        "Saving failed" to "الحفظ فشل",
        // Dialogs / common
        "Save" to "احفظ", "Cancel" to "إلغاء", "OK" to "تمام",
        // Updates
        "No APK in the latest release" to "مفيش APK في آخر إصدار",
        "Orbit is up to date" to "Orbit محدّث لآخر نسخة",
        "Up to date" to "محدّث لآخر نسخة",
        "available" to "متاح",
        "Checking…" to "بيفحص…",
        "Update check failed" to "فحص التحديث فشل",
        "Update available" to "في تحديث متاح",
        "Allow" to "اسمح", "Later" to "بعدين",
        "Downloading…" to "بينزّل…",
        "Update download failed" to "تنزيل التحديث فشل",
        "The update is downloaded. Install it now?"
            to "التحديث نزل. تثبّته دلوقتي؟",
        "Install" to "ثبّت",
        "Back to subject" to "ارجع للمادة",
        "Close" to "اقفل",
        "Search in document" to "ابحث في المستند",
        "Search" to "ابحث",
        "Searching…" to "بدوّر…",
        "No results" to "مفيش نتائج",
        "This file has no text layer" to "الملف ده مفيهوش نص قابل للبحث",
        "Hide" to "اخفي",
        "Full screen" to "ملء الشاشة",
        "Page" to "صفحة",
        "Preview stopped, tap Preview to retry" to "المعاينة وقفت، دوس معاينة عشان تجرب تاني",
        "Block type" to "نوع البلوك",
        "Add block" to "ضيف بلوك",
        "blocks" to "بلوكات",
        "Free blocks: question, step or note" to "بلوكات حرة: سؤال أو خطوة أو ملاحظة",
        "Empty note. Tap + to add a block." to "ملاحظة فاضية. دوس + عشان تضيف بلوك.",
        "Write the question…" to "اكتب السؤال…",
        "Write…" to "اكتب…",
        "Delete block" to "امسح البلوك",
        "Duplicate block" to "انسخ البلوك",
        "Copy block" to "انسخ نص البلوك",
        "Block deleted" to "البلوك اتمسح",
        "Block converted" to "البلوك اتحوّل",
        "Drag to reorder" to "اسحب عشان ترتّب",
        "Insert" to "حط",
        "Edit A and B, then Calculate on a matrix. Results appear as new blocks with exact fractions." to "عدّل A وB وبعدين احسب على مصفوفة. النتائج بتظهر كبلوكات جديدة بكسور دقيقة.",
        "Solution sheets: questions, steps, matrices" to "بلوكات حرة: سؤال، خطوة، ملاحظة، مصفوفة",
        "Calculator" to "الحاسبة",
        "Normal and matrix calculator" to "حاسبة عادية ومصفوفات",
        "Matrix calculator" to "حاسبة المصفوفات",
        "Determinant, inverse, transpose and more" to "محدد ومعكوس ومنقولة وحاجات تانية",
        "Edit A and B, then Calculate on a matrix. Results appear as new steps with exact fractions." to "عدّل A وB وبعدين احسب على مصفوفة. النتائج بتظهر كخطوات جديدة بكسور دقيقة.",
        "Error" to "غلط",
        "Code" to "كود",
        "HTML editor" to "محرر HTML",
        "Write HTML, preview below" to "اكتب HTML والمعاينة تحت",
        "C++ editor" to "محرر C++",
        "Write and save C++ files" to "اكتب واحفظ ملفات C++",
        "New file" to "ملف جديد",
        "Starts with a page skeleton" to "بيبدأ بهيكل صفحة",
        "Saved on the phone, no compiler" to "بيتحفظ على التليفون، من غير مترجم",
        "File name" to "اسم الملف",
        "No files yet." to "لسه مفيش ملفات.",
        "File deleted" to "الملف اتمسح",
        "Save" to "احفظ",
        "Saved" to "اتحفظ",
        "Preview" to "معاينة",
        "Notes" to "ملاحظات",
        "Note" to "ملاحظة",
        "Apps" to "تطبيقات",
        "Files" to "ملفات",
        "This video cannot be played in Orbit (unsupported codec or damaged file)." to "الفيديو ده مش بيشتغل في Orbit (كودك غير مدعوم أو ملف تالف).",
        "Open in external player" to "افتح في مشغل خارجي",
        "Start note" to "ابدأ ملاحظة",
        "Open a file, or start a note." to "افتح ملف، أو ابدأ ملاحظة.",
        "Training" to "تدريب",
        "MCQ file, one question at a time" to "ملف أسئلة اختيار من متعدد، سؤال بسؤال",
        "Pick MCQ file" to "اختر ملف الأسئلة",
        "Copy solution" to "انسخ الحل",
        "Save steps as block" to "احفظ الخطوات كبلوك",
        "Solution" to "الحل",
        "Copied" to "اتنسخ",
        "Solve selection" to "حل التحديد",
        "Copy selection" to "انسخ التحديد",
        "No text found in the selection" to "مفيش نص في التحديد",
        "Correct" to "صح",
        "Wrong" to "غلط",
        "Next" to "التالي",
        "Score" to "النتيجة",
        "No questions found in this file" to "مفيش أسئلة في الملف ده",
        "New note" to "ملاحظة جديدة",
        "Solution sheets: questions, steps, matrices" to "ورق حل: أسئلة وخطوات ومصفوفات",
        "No notes yet." to "لسه مفيش ملاحظات.",
        "Note" to "ملاحظة",
        "questions" to "أسئلة",
        "Link subject" to "اربط بمادة",
        "Note deleted" to "الملاحظة اتمسحت",
        "Undo" to "تراجع",
        "Notes and highlights moved with the pages" to "الملاحظات والتحديد اتنقلوا مع الصفحات",
        "Question" to "سؤال",
        "Step" to "خطوة",
        "Matrix" to "مصفوفة",
        "Row" to "صف",
        "Column" to "عمود",
        "Write the step…" to "اكتب الخطوة…",
        "Delete step" to "امسح الخطوة",
        "Duplicate step" to "كرر الخطوة",
        "Copy step" to "انسخ الخطوة",
        "Convert to matrix" to "حوّل لمصفوفة",
        "Convert to text" to "حوّل لنص",
        "Calculate" to "احسب",
        "Step deleted" to "الخطوة اتمسحت",
        "Step converted" to "الخطوة اتحوّلت",
        "Copied" to "اتنسخ",
        "Delete question" to "امسح السؤال",
        "Question deleted" to "السؤال اتمسح",
        "Converter" to "المحوّل",
        "Calculator" to "الحاسبة",
        "Number, e.g. 25 or -25" to "رقم، زي 25 أو -25",
        "Not a valid number in this base" to "الرقم ده مش صالح في النظام ده",
        "Pin as step" to "ثبّتها كخطوة",
        "Add a matrix step first" to "ضيف خطوة مصفوفة الأول",
        "Add another matrix step first" to "ضيف خطوة مصفوفة تانية الأول",
        "Matrix has a value that is not a number" to "في قيمة في المصفوفة مش رقم",
        "Not a number" to "مش رقم",
        "Multiply by" to "اضرب في",
        "inverse" to "المعكوس",
        "transpose" to "المنقولة",
        "scalar ×" to "ضرب في عدد",
        "add" to "جمع",
        "subtract" to "طرح",
        "multiply" to "ضرب",
        "Determinant needs a square matrix" to "المحدد محتاج مصفوفة مربعة",
        "Inverse needs a square matrix" to "المعكوس محتاج مصفوفة مربعة",
        "No inverse: determinant is zero (singular matrix)" to "مفيش معكوس: المحدد بصفر",
        "Add/subtract needs the same size" to "الجمع والطرح محتاجين نفس المقاس",
        "Multiply needs columns of A = rows of B" to "الضرب محتاج أعمدة الأولى = صفوف التانية",
"System" to "نظام معادلات",
"System of equations" to "نظام معادلات",
"Solve unknowns x1, x2, x3 with exact fractions" to "حل المجاهيل x1 وx2 وx3 بكسور دقيقة",
"Unknowns" to "المجاهيل",
"Unknown" to "مجهول",
"Equation" to "معادلة",
"last column is b" to "آخر عمود هو b",
"Solve" to "حل",
"Type equations" to "اكتب المعادلات",
"Augmented matrix [A|b]:" to "المصفوفة الموسعة [A|b]:",
"Reduced form:" to "الصورة المختصرة:",
"No solution" to "لا يوجد حل",
"Unique solution:" to "حل وحيد:",
"Infinite solutions" to "عدد لا نهائي من الحلول",
"free variable" to "متغير حر",
"free" to "حر",
"Empty system" to "نظام فارغ",
"Numbers only, fractions are fine." to "أرقام بس، والكسور تنفع.",
"Could not read those equations" to "مش قادر أقرأ المعادلات دي",
"History" to "السجل",
"Edit PDF" to "تعديل PDF", "Draw" to "رسم",
"Text" to "نص", "Selection" to "تحديد", "Pen" to "قلم",
"Marker" to "قلم تحديد", "Eraser" to "ممحاة",
"Fit width" to "ملء العرض", "Fit page" to "ملء الصفحة", "Continuous scroll" to "تمرير متواصل",
"Previous page" to "الصفحة السابقة", "Next page" to "الصفحة التالية", "Go to page" to "الذهاب لصفحة", "Go" to "اذهب", "Full screen" to "ملء الشاشة",
"Write freely…" to "اكتب بحرية…", "Title" to "العنوان",
"Add text" to "ضيف نص", "Clear drawing" to "امسح الرسم",
"Open page: write, draw, insert blocks" to "صفحة مفتوحة: اكتب وارسم وحط بلوكات",
"Save annotated copy" to "احفظ نسخة بالتعليمات",
"Clear page annotations" to "امسح تعليمات الصفحة",

"Grid is [A|b]: coefficients, last column b. Or type equations and they fill the grid." to "الشبكة [A|b]: المعاملات وآخر عمود b. أو اكتب المعادلات وهي تملى الشبكة.",
"Shared file" to "ملف مشترك", "shared files" to "ملفات مشتركة",
"Tap to open" to "دوس للفتح",
"Searching files and PDFs…" to "بدور في الملفات والـPDF…",
"Page" to "صفحة",
    )
}
