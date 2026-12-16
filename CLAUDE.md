# Binge Pilot: הקשר לפרויקט

## מה זה
השם הוא **Binge Pilot** בכל מקום: ה-`applicationId` וה-packages הם `app.bingepilot`, והתיקייה היא `binge-pilot`. עד 2026-12-09 הקוד נקרא `playlon` (`app.playlon`), ושינוי ה-`applicationId` התקין אפליקציה חדשה. אין לשנות אותו שוב, כי זה מוחק את הכניסה וההגדרות.
לקוח Plex קל ל-Android TV, ל-**NVIDIA Shield 2019 עם 2GB RAM** (Android 11, 4K). שואב השראה ממראה PM4K, אבל בלי Kodi. מנוע הניגון היחיד הוא **Media3** עם FFmpeg של NextLib (AV1, 10 ביט, DTS/TrueHD). ‏libVLC הוסר ב-2026-12-09; קובץ שהמכשיר לא מנגן עובר להמרה בשרת (`fallbackToServer`).
הסיבה לאפליקציה: האפליקציות הקיימות צורכות יותר מדי זיכרון, וממשק Plex מלא בתוכן שלא שייך למשתמש.

## עקרונות שהוחלטו (לא לשנות בלי לשאול)
- **רק התוכן שלך:** בלי Discover, בלי סרטים חינמיים או Live TV של Plex, ובלי המלצות של שירותי סטרימינג.
- **Watchlist נשאר.** זה החריג היחיד. פריט שלא נמצא בשרת מוצג "לא בספרייה", בלי קישורים לשירותי סטרימינג.
- **צפייה ברשת הביתית בלבד:** רק חיבורים מקומיים, בלי relay.
- **שפה:** ברירת המחדל היא English (LTR), ויש תמיכה בעברית (RTL). מ-2026-12-12 גם ספרדית, צרפתית, גרמנית, פורטוגזית, רוסית וערבית (RTL), לבקשת המשתמש. הבחירה נעשית בתוך האפליקציה, בלי קשר לשפת המערכת. כותרות מהשרת משתמשות ב-`TextDirection.Content`. סרגל הזמן בנגן תמיד LTR.
- **שמע:** Sonos Amp דרך HDMI ARC.
  - Dolby (AC3, EAC3) עובר passthrough.
  - סטריאו בקודקים אחרים מפוענח ל-PCM במכשיר.
  - סראונד בקודק שהמגבר לא מקבל: השרת ממיר רק את השמע ל-**AC3 5.1**, והווידאו עובר direct stream.
  - הגדרת "רמקולים" (`Prefs.speakers`, `surroundVia`): בסטריאו 2.0, או בסראונד עם "פענוח במכשיר", השרת לא ממיר שמע אף פעם (`AudioPolicy.route(allowServer=false)`). למשתמש יש 2 רמקולים בלבד על ה-Amp.
- **Live TV:** בעתיד, ורק מכתובות או M3U שהמשתמש מוסיף.
- **תפריט הקשר (כמו ב-PM4K):** סימון נצפה/לא נצפה (פרק ועונה), הגדרות ניגון, רענון מידע, מחיקה (באדום ועם אישור), מעבר לסדרה, מעבר לספרייה.
- **תקציב זיכרון:**
  - יעד PSS: עד 120MB בדפדוף ועד 160MB בניגון (בערך 180MB ב-4K).
  - חריגה מותרת (הוחלט 2026-12-12): בזמן תרגום מכונה של opus בניגון, עד 100MB נוספים לדקות התרגום בלבד.
  - מטמון התמונות ב-Coil מוגבל ל-24MB, כ-hardware bitmap (רק ב-GPU; RGB_565 החזיק כל תמונה פעמיים, ראו SPEC סעיף 5), והשרת מקטין את התמונות (פוסטר 300×450, רקע 960×540; מטושטש במסך הבית, חד ומעומעם בדפי סדרה ופרק לבקשת המשתמש, כמו PM4K).
  - בלי largeHeap ובלי DI framework. R8 פעיל, ורק `armeabi-v7a` (ה-Shield מריץ אפליקציות 32 ביט בלבד).
- **הערות קוד:** קצרות ובאנגלית. **התשובות למשתמש בעברית.**

## סטאק
Kotlin 2.2.21, AGP 8.13.0, Gradle 8.14.3, minSdk 30, compileSdk/targetSdk 36. FFmpeg ל-Media3 דרך NextLib (`nextlib-media3ext`, הגרסה צמודה ל-Media3).
Compose for TV (`androidx.tv:tv-material` 1.0.0, compose-bom 2025.06.00), OkHttp 4.12, kotlinx.serialization 1.9, Coil 3.3, Media3 1.11.1.
ה-DI ידני (`AppContainer`), והניווט הוא back stack פשוט (`ui/Nav.kt`). בכל מעבר מסך `AppNav` מנקה את הפוקוס: בלי זה, הבקשה הראשונה לפוקוס במסך החדש קיבלה פוקוס אבל ה-Surface לא צויר כממוקד (נמצא ב-Shield, 2026-12-15).
גרסאות הפלאגינים מוגדרות ב-`settings.gradle.kts` (pluginManagement), והספריות ב-`gradle/libs.versions.toml`.

## מבנה
- **`core/`:** Kotlin JVM טהור, בלי Android ובלי שרת מסוים. מודל ניטרלי (`Item`, `Library`, `MediaVersion`, `Track`, `Marker`) וממשק `MediaServer` (דפדוף, פעולות, תמונות, `stream()` שמחזיר `StreamSource`, דיווח התקדמות, `PersonalList` ל-Watchlist/מועדפים, `Features`). גם `AudioPolicy` כאן. **המסכים והנגן מדברים רק עם `MediaServer`;** שרת חדש = מימוש חדש. הארכיטקטורה ב-SPEC שלב 3.
- **`plex/`:** Kotlin JVM טהור, מממש את `core` (`PlexMediaServer`). נבדק בלי Android: `gradlew -PplexOnly :core:test :plex:test`.
  - `PlexAccount`: PIN בלי strong, user, resources.
  - `PlexWatchlist`: ה-Watchlist מ-plex.tv (עם טוקן החשבון, עמודים של 100 לכל היותר).
  - `PlexGdm`: גילוי שרתים ברשת הביתית (UDP 32414).
  - `ConnectionPicker`: בודק במקביל רק חיבורים מקומיים מול `/identity`, וגם `http://IP:port`.
  - `PlexServer`: דפדוף, פעולות, timeline, כתובות לתמונות, ל-direct play ול-HLS דרך השרת (`transcodeUrl`: המרת שמע ל-AC3 ו/או וידאו).
  - `Models`.
- **`jellyfin/`** (ברנץ `jellyfin`, 2026-12-15): Kotlin JVM טהור, מממש את `core` (`JellyfinMediaServer`), בלי ה-SDK הרשמי. שלב 1 מ-`docs/JELLYFIN.md`: כניסה (Quick Connect או סיסמה), גילוי (UDP 7359), דפדוף, direct play, דיווח התקדמות, מועדפים (במקום Watchlist), מוזיקת נושא, Media Segments. כתוביות רק דרך פלאגין בשרת (נבדק פעם אחת לחיבור; בלעדיו, או בלי הרשאה, חלון הכתוביות אומר זאת, `Features.subtitleIssue`). עדיין לא: המרה בשרת, תמונות דילוג.
  - `JellyfinAuth` (בלי טוקן), `JellyfinApi` (נקודות הקצה של 10.9 ומעלה; הטוקן בכותרת `Authorization: MediaBrowser`, ובכתובות לנגנים גם `ApiKey=`), `JellyfinDiscovery`, `Models`.
  - בדיקות: `gradlew -PplexOnly :jellyfin:test`; מול שרת אמיתי: `-PjfUrl=http://host:8096 -PjfUser=... -PjfPass=... --tests "*RealServerTest*"` (קריאה, דיווח שנעצר ב-0, ומועדף שנוסף ומוסר).
- **`app/`:**
  - `BingePilotApp`: הגדרות Coil, ניקוי המטמון ב-onTrimMemory.
  - `AppContainer`: מחזיק `MediaServer` אחד (שרת אחד בכל רגע). הקובץ היחיד, חוץ ממסכי הכניסה, שמכיר את Plex ואת Jellyfin. סוג השרת השמור ב-`Prefs.serverKind` (`plex` כברירת מחדל, `jellyfin`); ב-Jellyfin הטוקן ב-`tokens.serverToken` והמשתמש ב-`Prefs.jellyfinUser`, ו-`connectJellyfin()` בודק אותם מול `/Users/Me`.
  - **פרופילים מתוך חיבורים (2026-12-15, ברנץ `jellyfin`, לבקשת המשתמש: "אנחנו לא מחליפים שרתים, אנחנו מחליפים פרופילים"):** היחידה שמחליפים היא `Profile` (חבר Plex Home או משתמש Jellyfin), גם בממשק וגם בקוד. כל חיבור לשרת (`data/Connection`: שרת Plex עם טוקן החשבון, או שרת Jellyfin עם משתמש אחד) נשמר ברשימה ב-`TokenStore.connections` (מוצפן בטלוויזיה; המפתח בקובץ עדיין `logins`), ו-`AppContainer.profiles()` לוקח ממנו את הפרופילים. החיבור הפעיל נשאר בשדות הישנים (`prefs.server*`, `prefs.profileName/profileThumb`, `tokens.*`), ו-`use()` שומר אותו ברשימה. ‏`switchTo(profile)` היא הדרך היחידה להחליף מי צופה: מתחברת לשרת של הפרופיל אם צריך, ובחבר Plex Home גם מחליפה משתמש (`switchHomeMember`, פרטית); נכשל: חוזר למצב הקודם. אין "התחבר לשרת". ‏`ensureProfile()` משלים שם ותמונה של פרופיל Plex מ-plex.tv. התנתקות: `removeActiveConnection` (החיבור הפעיל; אם נשארו אחרים, נפתח מסך הפרופילים) ו-`removeConnection`. כניסה חדשה ל-Plex נשמרת ב-`pendingAccount` עד שבוחרים שרת. הוחלט: מחליפים ולא ממזגים (שרת אחד פעיל), רק משתמשים שכבר נכנסו במכשיר, בלי PIN מקומי ל-Jellyfin.
  - **בממשק:** בכותרת של הבית כפתור הפרופיל (תמונה ושם) פותח את "מי צופה" (`Screen.Profiles(fromMenu = true)`); אין כפתור שרת. הגדרות › חיבורים (`ui/screens/ServerManager.kt`) מנהל רק חיבורים: הרשימה ("בשימוש" ליד הפעיל), "התנתק" עם אישור, "הוספת שרת" (Welcome), "החלפת פרופיל", וכניסה אוטומטית לפרופיל האחרון.
  - **ספריות לכל פרופיל (2026-12-15, לבקשת המשתמש):** אילו ספריות מוצגות ובאיזה סדר שייך לפרופיל, לא לשרת: המפתח `AppContainer.libraryScope()` = `<serverId>/<profileId>` (ב-Plex ה-uuid מ-plex.tv, `prefs.profileId`, נשמר גם ב-`Connection.profileId`; ב-Jellyfin מזהה המשתמש). פרופיל שעוד לא בחר מתחיל ממה שנבחר בשרת לפני כן (המפתח הישן `<serverId>`), אלא אם הבחירה הזאת מסתירה את כל הספריות שלו (חבר Plex Home שיש לו רק "My Movies" ראה בית ריק, 2026-12-16); אז מוצגות כולן. קריאה וכתיבה רק דרך `chosenLibraries()`, `libraryOrder()`, `saveLibraries()`. העריכה ב-`LibrariesScreen.kt` (`LibraryEdit`, `libraryItems`): באשף אחרי חיבור חדש, ובהגדרות › ספריות (נשמר בכל שינוי).
  - `data/`: Prefs, TokenStore (Keystore AES-GCM), Languages (הרשימה היחידה של שפות הממשק; הוראות ב-`docs/TRANSLATIONS.md`), Locales (attachBaseContext + recreate), WatchlistRepo.
  - `media/ThemeMusic`: מוזיקת נושא בדף סדרה (MediaPlayer של המערכת), נעצרת ביציאה מסדרה/פרק.
  - `ui/`: Theme (`Accents`: ערכות צבע מבטא, טורקיז `#2EC4B6` (ברירת מחדל וצבע המותג, גם באייקון וב-banner מ-2026-12-12), כתום `#F28C28` או כחול `#2F7CF6`, נבחר מ-`Prefs.accent` ב"צבע מבטא" בהגדרות › ממשק. בקוד משתמשים ב-`Pal.Accent`/`Pal.OnAccent`, לא בצבע קבוע), Nav, Components, Controls (כפתורים ודיאלוגים משותפים), ContextMenu, TrackDialog, Sounds (צלילי ניווט).
  - `ui/screens/`: Boot (השרת האחרון; אם לא עונה ויש שמורים אחרים: מסך הפרופילים; בלי כלום: Welcome), Welcome (הכניסה, ניטרלית: סימן האפליקציה ואז Plex או Jellyfin כעיגולים כמו בפרופילים; בהפעלה ראשונה אנימציית פתיחה פעם אחת לתהליך ובחירת שפה; גם "הוספת שרת" מהפרופילים, בלי האנימציה. רקע `AmbientLight` גם ב-Login וב-Jellyfin), Login (Plex בלבד, עם "חזרה"), Profiles ("מי צופה": כל הפרופילים מכל השרתים, עם שם השרת מתחת כשיש יותר מאחד, ו"הוספת שרת"), Servers, Jellyfin (בחירת שרת, ואז קוד Quick Connect או שם משתמש וסיסמה), Libraries (אשף אחרי חיבור חדש: בחירה וסדר של ספריות, של הפרופיל), Home (כותרת, אריחי ספריות, להמשך צפייה, נוסף לאחרונה), Watchlist, Library (רשת בעמודים), Show, Detail, Person (שחקן), Settings (שפה, שמע, רמקולים, ניגון, ספריות (של הפרופיל), חיבורים, אבחון; כתוביות בשלוש קבוצות: מראה, שפות, אוטומטי (SubPilot)).
  - `player/`: `PlaybackEngine` (ממשק מנוע: open/play/seek/tracks/events) ו-`Media3Engine` (נוצר לכל פריט ומשתחרר ביציאה; FFmpeg אחרי מפענחי Android; `softwareVideo` מצייר דרך `VideoDecoderGLSurfaceView`; קובצי `.ts` בניגון ישיר עוברים דרך `TsFixDataSource` + `core/TsContinuity`, שמתקנים את מוני הרציפות (CC) בתפרי HLS: בלי זה `TsExtractor` זורק את תחילת ה-keyframe ונראים ריבועים לכ-3 שניות; נמצא 2026-12-14 ב-Slime S1E5, ‏Kodi ניגן נקי). `PlayerActivity` מדבר רק עם `MediaServer` ו-`PlaybackEngine`, ומחזיק את מחזור החיים, המקשים והחלונות הכלליים. הכתוביות בקבצים נפרדים (פוצלו 2026-12-14), והם חולקים מצב דרך `PlayerSession` (הפריט, המנוע, `SubState`): `PlayerTracks` (פסקולים וכתוביות של השרת מול המנוע), `SubSync` (סנכרון, השהיה, הטבעת), `PilotRunner` (הרצות SubPilot והכנת הפרק הבא), `SubWindow` (חלון הכתוביות והורדות). בכל אחד יש מאפיינים פרטיים בשמות הישנים (`item`, `engine`...), כך שהקוד הועבר כמו שהוא. קובץ חדש בנגן צריך להיכנס גם לרשימה של `sharedSources` בדסקטופ. בנוסף: מיפוי פסקולים וכתוביות לפי שפה וקודק (`TrackMatcher`), דיווח התקדמות כל 10 שניות, ונפילה להמרה בשרת בשגיאה. `PlayerScreen` (OSD וסטטיסטיקה), `DisplayMode` (התאמת תדר רענון).
  - `diag/Caps.kt`: קידודי HDMI, `isDirectPlaybackSupported`, HDR, זיכרון PSS.
- **אייקון ו-banner:** נוצרים מ-`docs/mockups/icon-concept.jpg` עם `scripts/make_icons.py` (adaptive icon: `drawable/ic_launcher.xml` + `drawable-nodpi/ic_launcher_fg.png`; ‏`drawable-xhdpi/banner.png`).
- **`install.bat` + `scripts/install.ps1`:** בנייה, שמירה ב-`dist\` עם חותמת זמן, `adb connect 192.168.0.16:5555`, ‏`install -r -d`, הפעלה.
  - אפשרויות: `-Release`, `-NoBuild`, `-List`, `-Apk <file>`, `-Logcat`, `-Mem`, `-Device`.
  - ה-versionCode נקבע לפי הזמן ומועבר כ-`-PversionCode`.

## מקשים בנגן
OK: מציג את הפקדים כשהם מוסתרים; OK נוסף (על Play) עוצר. ←/→: ‎±10 שניות. ⏪/⏩: ‎-30/+60 שניות. אין קפיצה לפי chapters בהחזקה (הוסר לבקשת המשתמש); קטעים: על פס הזמן מופיעה מעליו שורת תמונות של הקטעים; ↑ נכנס אליה (←/→ מסמנים, OK קופץ, ↓ חוזר). ↑: שמע ואפשרויות (פסקולים, השהיית כתוביות, מחיקה ואיפוס של נתוני כתוביות, טיימר, מצב לילה, סטטיסטיקה). ↓: מציג את הפקדים. כפתור הכתוביות (האחרון בפקדים) פותח ישר את חלון הכתוביות, עם דפים ב-‹ ›: דף SubPilot (אוטומטי: מה על המסך, ומה הוא ינסה לפי הסדר ומה קרה לכל אחת), ואחריו דף ידני לכל שפה מההגדרות (על המסך, בנגן, הורדות, כיבוי); בדף האנגלית "לתרגם" ליד כל תוצאה. ראו `docs/SUBTITLES.md` סעיף 11. Menu/Info: סטטיסטיקה. Back: הסתרת OSD או יציאה.
ברשימות: לחיצה ארוכה על OK או מקש Menu פותחת את תפריט ההקשר. בשורות כרטיסים (בית, פרקים, עונות): מעבר מהכרטיס האחרון לראשון ובחזרה: הלחיצה הראשונה בקצה רק מקפיצה את השורה קצת (כדי שירגישו שזה הסוף), והשנייה גוללת לאט לתחילת השורה (`Prefs.wrapRows`, "מעגליות בשורות" בהגדרות › כללי; `ui/RowWrap.kt`). הכרטיס המסומן תמיד נשאר רחוק מקצה השורה (`CardRowSpace`), כדי שהמסגרת שלו לא תיחתך; כשהוא מסומן, שם ארוך גולל במקום "…".

## מצב נוכחי (2026-12-11)
- **האפליקציה נבנית ורצה על ה-Shield ועל טלוויזיה נוספת בחדר השינה** (CHiQ, Android 14, ‏`192.168.0.116`, ADB אלחוטי; הפורט משתנה). גרסאות debug נשמרות ב-`dist\`. זיכרון ב-release: בית 125MB, דף פרק 151MB, ניגון 1080p ‏180–200MB, ‏4K HDR ‏310MB, בלי דליפות (הוחלט להשאיר).
- **קיים בקוד:** כניסה, בחירת שרת (גם לפי כתובת), התנתקות מהכותרת, אשף ספריות, בית, ספרייה (מיון וסינון), סדרה, פרק, דף שחקן, Watchlist, מוזיקת נושא, תפריט הקשר, הגדרות (כולל רמקולים), נגן עם markers, chapters, פרק הבא/קודם, פקדי OSD וחלון פסקול/כתוביות, חיפוש והורדת כתוביות דרך השרת, כפתור כתוביות שפותח חלון אחד (SubPilot, כיבוי, הכתוביות שיש לנגן והורדות, דף לכל שפה; השהיה ומחיקת נתונים בחלון האפשרויות), סנכרון כתוביות אוטומטי מול כתובית טקסט שבקובץ (`core/RefSync`, זמנים מהאינדקס של MKV דרך `core/MkvCues`; בלי כזו: לפי כתוביות באנגלית שהורדו, ‏`core/RefPick` עם כתובית תמונה באנגלית בקובץ כשופטת; בהגדרה "סנכרון חכם" (`Prefs.smartSync`) זה קורה לבד, עם טבעת התקדמות בפינה, בתחילת ניגון ואחרי הורדה, בלי לשמור כלום בשרת. הסנכרון לפי דיבור הוסר), כתוביות אוטומטיות (`player/SubPilot`: ייחוס מהקובץ או אנגלית מאומתת, כתובית אנושית שעוברת בדיקה, אחרת תרגום מכונה; הפרק הבא מוכן 4 דקות לפני הסוף; זיכרון לכל סדרה; בלי תרגום אוטומטי לספרייה, סדרה או עונה, `Prefs.mtOff`), תרגום AI על המכשיר לשפות הממשק (opus-mt דרך ONNX Runtime בלבד; ML Kit הוסר ב-2026-12-12 לבקשת המשתמש, כי המשפטים שלו לא היו הגיוניים בלי אנגלית: `data/MachineTranslator`, `data/OpusMt`, `data/OpusModels` (גדלים ו-SHA-256, נוצר מ-`models/gen_kotlin.py`), `core/SentencePiece`, `core/SubText`, `core/MtBuffer` (מ-2026-12-14 התרגום בנגן מתמלא כמו באפר, מהמקום שבו צופים, ומוצג תוך כדי; הטבעת הסגולה היא שורות מוכנות מתוך כל השורות; ראו `docs/SUBTITLES.md`); שורה בחלון הכתוביות, טבעת סגולה, המודלים בשורה אחת בהגדרות › כתוביות; הטלמטריה של ONNX Runtime כבויה), שפות כתוביות (`Prefs.subLangs`, ברירת המחדל ראשונה), מראה כתוביות (גופן מערכת, צבע, מסגרת), גילוי שרתים ב-GDM, כותרים דומים, חיפוש, קפיצה לפי אות בספרייה, טיימר שינה ומצב לילה, שורת Play Next במסך הבית של Android TV (`data/WatchNext.kt`), פרופילים של Plex Home (בחלון השרת).
- **נבדק בטלוויזיה:** ההזרמה דרך השרת (DTS ← AC3 5.1, הווידאו copy), HDR10 4K, ‏Dolby Vision p7, דילוגים והמשך צפייה, כתוביות מעל ה-OSD, מיפוי הפסקולים והכתוביות (`TrackMatcher`), השמע בסטריאו ובפענוח במכשיר, ומעבר בין פרופילים. Dolby Vision ב-American Pie לא נכנס למצב DV בטלוויזיה של המשתמש, וזו בעיה של הטלוויזיה (בטלוויזיה אחרת זה עובד).
- **חסר:** הרשימה הפתוחה ב-`docs/SPEC.md`. מה שעתידי (Jellyfin, Live TV, Heebo, 64 ביט, שיפורי סנכרון כתוביות) ב-`docs/SPEC2.md`.

## חתימה, עדכונים ו-release
- **מפתח חתימה קבוע** (נוצר 2026-12-11): `/srv/dev/keys/binge-pilot-release.jks` ב-VM, alias ‏`bingepilot`, הסיסמה ב-`binge-pilot-release-key.txt` שלידו ובשורות `bp.*` ב-`~/.gradle/gradle.properties`. בלי המפתח ה-build נחתם במפתח debug ולא יותקן מעל גרסה שפורסמה. אין להחליף מפתח: זה מחייב הסרה (התנתקות ואיפוס הגדרות) בכל טלוויזיה. במחשב Windows צריך להעתיק את המפתח ואת שורות `bp.*`.
- **עדכון באפליקציה:** `data/Updater.kt` + `ui/UpdateDialog.kt`. בדיקה ב-`releases/latest` של הריפו הציבורי (בלי טוקן) פעם אחת בהפעלה (רק ב-release), וכפתור "בדיקת עדכונים" בהגדרות › אבחון. ה-versionCode נקרא מהשם `binge-pilot-<version>-<code>.apk`. ההתקנה דרך `PackageInstaller`; ב-Android 12+ בלי שאלה, ב-Shield (Android 11) עם אישור. "אחר כך" מדלג על אותה גרסה (`Prefs.updateSkipped`).
- **חשבון OpenSubtitles של המשתמש (הוחלט ונבנה 2026-12-15, לבקשת המשתמש, "כמו בקודי"):** הגדרות › כתוביות › הורדות, שם משתמש וסיסמה לכל מכשיר. כשמחוברים, ההורדות ממנו קודם בכל שרת (`core/DeviceSubtitles` סביב השרת, `core/OpenSubtitles`), ורק בלי תוצאה או כשנגמרה המכסה, דרך השרת. נשמר ב-`TokenStore` (מוצפן). פרטים ב-`docs/SUBTITLES.md` וב-`docs/JELLYFIN.md`.
- **מפתח OpenSubtitles (הוחלט 2026-12-13):** מפתח API של האפליקציה (לא של משתמש), לחיפוש כתוביות לפי מזהה IMDb בלבד, בלי הורדות. ב-VM בשורה `bp.osApiKey` ב-`~/.gradle/gradle.properties`, וב-GitHub בסוד `OS_API_KEY`. לא בגיט ולא להדפיס. ראו `docs/SUBTITLES.md` סעיף 4.
- **דוחות אבחון (ברנץ `crash-reports`, 2026-12-14):** רק ידנית, לבקשת המשתמש ("מי שרוצה תיקון ישלח ידנית"): כפתור גלוי "שליחת דוח" בהגדרות › אבחון (בלי 7 הלחיצות). **אין שליחה אוטומטית.** הדוח (`core/BugReport`) נשלח ב-POST (`core/ReportPost`) לכתובת `REPORT_URL`: ‏Google Apps Script שמעביר אותו כמייל עם קובץ `.txt` (`scripts/report-webapp.gs`). הכתובת ב-`bp.reportUrl` ב-`~/.gradle/gradle.properties` ובסוד `REPORT_URL` ב-GitHub; בלעדיה הכפתור מוסתר, בטלוויזיה ובמחשב. אין שמירה לקובץ (הוסרה לבקשת המשתמש): שליחה שנכשלה מציגה שגיאה, והנתונים נשמרים לניסיון הבא.
  - מה בדוח: המכשיר והזיכרון, ההגדרות, קריסות מאז הדוח הקודם (בטלוויזיה מ-`ApplicationExitInfo`: קריסה, native, ‏ANR, זיכרון, רק כשהאפליקציה בחזית; ה-stack מ-`UncaughtExceptionHandler`), **בעיות ניגון מקובצות לפי פורמט** (`core/PlaybackIssues`: מכולה, קודק, פרופיל, ביטים, HDR/DV, שמע, וקוד השגיאה של Media3 מ-`PlaybackEngine.lastError`; נרשם במעבר לשרת וב"לא ניתן לנגן"), מה האפליקציה עשתה לפני ההפעלה האחרונה (`core/Crumbs`), והלוג (`logcat` של האפליקציה; שורות חוזרות מקופלות ל-`[×N]` ב-`BugReport.dedupe`, ורעש ה-GPU של ה-Shield מסונן). אחרי שליחה מוצלחת הקריסות ובעיות הניגון מתאפסים.
- **release:** תגית `v<version>` ← GitHub Actions (`.github/workflows/release.yml`) בונה, חותם ומפרסם כ-Latest (לא Pre-release, כי `latest` מתעלם מהן). הערות הגרסה מ-`docs/release-notes/v<version>.md`. סודות ב-GitHub: `BP_KEYSTORE_B64`, ‏`BP_KEY_PASS`.

## שלבים הבאים
1. כתוביות (SPEC סעיף 1): טבעת צהובה לסנכרון שנבחר בניחוש, והגדרת "עקשנות הסנכרון" (כמה כתוביות באנגלית לנסות; היום קבוע `RefPick.MAX_TRIES = 3`).
2. ספסל הבדיקות לסנכרון (`docs/SYNC_BENCH.md`).

## רישיון (הוחלט 2026-12-13)
GPL 3 (`LICENSE`) לשתי האפליקציות, על שם **natilab**, עם דרישת קרדיט ל-SubPilot לפי סעיף 7(b) (`NOTICE`). ספרייה חדשה חייבת להתאים ל-GPL 3.

## קישורים
- **רשימת העבודה הפתוחה (פיצ'רים, באגים, Media3, זיכרון, פורמטים):** `docs/SPEC.md`. לעדכן אותה כשמשהו נסגר.
- **בדיקות אוטומטיות על הטלוויזיה:** `docs/TESTPLAN.md` (שלבים, תנאי הצלחה, כללי בטיחות) עם `scripts/tv.sh` (פקודות ADB). בגרסת debug ‏`MainActivity` מקבל `--es test_play <id> --el test_offset <ms>` ו-`--es test_prefs "k=v,..."` (עם `testQuiet=true` השרת לא מקבל דיווח התקדמות או סימון "נצפה", דרך `core/QuietServer`; לבדיקות, כי שתי הטלוויזיות מדווחות לאותו שרת), ו-`--es screen settings`, ו-`--es test_opus_dl <lang>` (מתקין מודל opus מ-`files/opus/<lang>-*`, עם בדיקת ה-checksum), ו-`--es test_mt store` (מתרגם כל אנגלית ששמורה ב-`store/entext` ב-opus, כמו SubPilot; `--es test_mt_lang <lang>` לשפה אחרת, וכותב `<id>.en.srt` ו-`<id>.mt-he.srt` ל-`Android/data/app.bingepilot/files`; זמן לכל קובץ ב-logcat, תגית `BP-MT`), ו-`--es test_judge <id>` (השופט לפי שמע על `files/judge/*.srt`, בלי הורדות; ראו `docs/SUBTITLES.md` סעיף 13).
- **כתוביות, התנהגות ומנוע במסמך אחד (איך נבחרת כתובית, מה מוצג ונשמר, RefSync, ‏RefPick, ‏MkvCues, ‏SubMatch, SubPilot, תרגום מכונה, קבועים ומדידות, כללים שאסור לשבור):** `docs/SUBTITLES.md`. לקרוא לפני כל שינוי בכתוביות, ולעדכן באותו commit (גם כשמשנים אלגוריתם או קבוע).
- **ספסל בדיקות לסנכרון הכתוביות (מהמחשב, בלי הטלוויזיה):** `docs/SYNC_BENCH.md`.
- **מודלי opus-mt:** `models/` (סקריפטי בנייה ובדיקה, רישיונות, `SHA256SUMS`; הסבר ב-`models/README.md`). הקבצים עצמם לא בגיט: נכסים של ה-release ‏`opus-mt-1` (רגיל וציבורי, אבל לא מסומן Latest, כי ה-Updater מחפש שם APK), והמקור המקורי נשמר ב-`<work>/src`. קבצים חדשים הולכים ל-release חדש, לא מעל הישנים.
- **עתידי:** `docs/SPEC2.md`. פריט עובר משם ל-SPEC כשמחליטים להתחיל אותו.
- המפרט המלא (Claude Docs): https://claude.ai/artifact/2fK2j89wtsSZd8RrFiEzLa
- הדמיות המסכים: https://claude.ai/artifact/GUFZV7f9w4ZWYh7iQYh82m
  - בית, סדרה, פרק, ספרייה, נגן. ההדמיות בעברית RTL, ב-1920×1080, בצבע מבטא #F28C28.

## דסקטופ ל-Windows (ברנץ `desktop`, התחיל 2026-12-12)
- **מטרה:** Binge Pilot ל-Windows בלבד בשלב זה, עם מקלדת, עכבר או שלט (כמו בטלוויזיה). ההחלטה מ-SPEC2 סעיף 9 ("נדחה") בוטלה לבקשת המשתמש. **לא לפגוע בהתנהגות של אפליקציית הטלוויזיה**; העבודה בברנץ `desktop` בלבד, עד שהמשתמש יגיד למזג.
- **מבנה:** `desktop/` (Compose Desktop 1.9.3) משתמש ב-`core/` וב-`plex/` כמו שהם. נכלל ב-build רק עם `-Pdesktop`, כך שה-build של Android לא משתנה.
- **הממשק הוא הקוד של הטלוויזיה עצמו** (2026-12-12, לבקשת המשתמש "תדייק את ה-UI"; קודם היו מסכים מצוירים מחדש, והם הוסרו). המשימה `sharedSources` ב-`desktop/build.gradle.kts` מעתיקה ל-build את `ui/**`, ‏`PlayerActivity`, ‏`PlayerScreen`, ‏`SubPilot`, ‏`AppContainer`, ‏`Prefs` ועוד, עם כמה שורות משוכתבות (`rewrites`; ה-build נכשל אם שורה כזו השתנתה ב-`app/`, ואז מעדכנים אותה שם). **שינוי במסך או בנגן ב-`app/` משנה את שתי האפליקציות**, ואין לצייר מסך נפרד לדסקטופ.
  - תחליפים ל-Android: ‏`desktop/src/main/kotlin/android/` ו-`androidx/` (Context, Activity, KeyEvent, ‏tv-material, ‏stringResource...). קריאה חדשה ל-Android בקוד המשותף צריכה תחליף שם. ‏`R` נוצר מ-`strings.xml`.
  - מקבילות באותו שם: `TokenStore`, ‏`Updater`, ‏`WatchNext` (ריק), ‏`Caps`, ‏`ThemeMusic`, ‏`DeviceFrames`, ‏`DisplayMode` (ריק), ‏`Sounds`.
  - של הדסקטופ בלבד: `desktop/Main.kt`, ‏`MainActivity.kt` (המסך תמיד 960×540 dp כמו בטלוויזיה, לפי גודל החלון), ‏`PlayerHost.kt` (mpv ב-Canvas של Windows, והפקדים בחלון שקוף מעליו), ‏`Keys.kt` (חצים, Esc, גלילה), ‏`player/MpvPlayback.kt` (‏`PlaybackEngine` מעל mpv), ‏`player/PlayerMouse.kt` (קליקים בנגן).
  - ההגדרות והטוקנים ב-`%APPDATA%\BingePilot\settings.properties` (הכניסה ל-OpenSubtitles מוצפנת ב-DPAPI; טוקני השרת עדיין לא), דרך `SavedPrefs`. ברירות מחדל שונות במחשב: סראונד מפוענח במכשיר, בלי המרת AV1, בלי צלילי ניווט.
- **הרצה:** `gradlew -Pdesktop :desktop:run`; חבילה: `gradlew -Pdesktop :desktop:packageMsi`. ‏`-PbpArgs="-Dbp.configDir=<dir> -Dbp.shot=<png> -Dbp.shotAfter=<ms> [-Dbp.shotLoop=true]"` לבדיקות: תיקיית הגדרות נפרדת וצילום חלון.
- **אייקון:** `desktop/icon.ico` (התקנה ו-exe) ו-`desktop/src/main/resources/icon/` (החלון), נוצרים מ-`docs/mockups/icon-concept.jpg` עם `scripts/make_desktop_icon.py`.
- **אשף התקנה:** `scripts/make-installer.ps1 -Version <v>` אורז את האפליקציה (עם Java ו-libmpv בפנים) ובונה `dist\BingePilot-Setup-<v>.exe` עם Inno Setup 7 לפי `desktop/installer/binge-pilot.iss` (כהה, שמונה שפות, התקנה למשתמש בלבד). התמונות מ-`scripts/make_installer_art.py`. אין לשנות את ה-`AppId`. **רישיונות:** `desktop/installer/licenses/` מותקן לתיקיית `licenses`, ויש שורה על כך במסך הפתיחה (libmpv שלנו הוא GPL 3). ספרייה חדשה בדסקטופ, או libmpv חדש: לעדכן את `THIRD-PARTY.txt`.
- **מסך מלא:** `FullScreen.kt`, חלון בלי מסגרת על כל המסך. לא להשתמש ב-`WindowPlacement.Fullscreen` של Compose: הוא ממזער את החלון כשהמיקוד עובר, ונסגר כשנפתח חלון נוסף. לשנות רק את סיביות המסגרת בסגנון הנוכחי, ולא להחזיר סגנון שמור: הוא כולל גם "חלון נעול" (`WS_DISABLED`). חלון הפקדים של הנגן אינו modal, מאותה סיבה.
- **libmpv:** `scripts/get-mpv.ps1` מוריד את `libmpv-2.dll` (גרסה קבועה, SHA-256) ל-`desktop/mpv/windows-x64` (לא בגיט), מה-release ‏`libmpv-<build>` בריפו שלנו, כי המקור מוחק גרסאות אחרי כחודשיים. גרסה חדשה: קודם `.github/workflows/libmpv.yml` (יוצר release, לא Latest), ואחר כך הסקריפט; משם הוא נכנס גם לחבילת ה-msi.
- **מקשים בנגן, בנוסף לשלט:** Space עצירה, F/F11 מסך מלא, N/P פרק הבא/קודם, Shift+חצים ‎-30/+60, ‏+/- או גלגלת עוצמה (נשמרת בין הפעלות, `pcVolume`; 70% בפעם הראשונה), I סטטיסטיקה, Esc חזרה.
- **מקשים במסכים:** חצים, Enter, ‏Esc או Backspace חזרה, F11 מסך מלא (וגם כפתור למעלה). תפריט ההקשר: קליק ימני, M או החזקת Enter.
- **בדיקות:** `:desktop:test`: ‏`BrowseTest` (המסכים, צילומים ב-`desktop/build/shots`) ו-`PlayerTest` (mpv אמיתי מול שרת מדומה, פותח חלונות לרגע).
- **בדיקה מול השרת האמיתי:** `gradlew -Pdesktop -PbpReal=true :desktop:test --tests "*RealServerTest*"`, לקריאה בלבד (`ReadOnly` חוסם דיווח, סימונים, הורדות והמרות; בלי חלון ובלי קול; עותק זמני של ההגדרות). **להריץ אחרי כל שינוי במסכים או בנגן**, לבקשת המשתמש (2026-12-12), ולהסתכל על `build/shots/real-*`.
- **אישר המשתמש מול השרת שלו (2026-12-12, בגרסה הקודמת של הממשק):** ניגון וכתוביות. הממשק החדש נבדק רק מול שרת מדומה.
- **CI:** `.github/workflows/windows.yml`, בכל push ל-`master` או `desktop` שנוגע בקוד: בדיקות (בלי `PlayerTest`, שפותח חלונות; ב-`MpvEngineTest` נבדק שם גם ה-`vulkan-1.dll` שבחבילה, כי למחשב אין אחד), אשף, התקנה והסרה לניסיון, והקובץ נשמר 14 יום. תגית `v<version>` מוסיפה את האשף ל-release, ליד ה-APK. הגרסה חייבת להיות מספרים בלבד.
- **עדכון באפליקציה:** `desktop/.../data/Updater.kt`, עם אותו חלון ואותו כפתור כמו בטלוויזיה. מחפש `BingePilot-Setup-<v>.exe` ב-`releases/latest`, בודק SHA-256 מול GitHub, ומריץ את האשף עם `/SILENT /RELAUNCH=1`. פועל רק בהתקנה מהאשף (`unins000.exe` ליד ה-exe). הגרסה חייבת להיות X.Y.Z.
- **כניסה בדפדפן:** כפתור במסך הכניסה, ב-Windows בלבד (`BrowserSignIn.kt`, נכנס דרך `rewrites`), שפותח את הכתובת שמאחורי קוד ה-QR.
- **Vulkan:** ‏libmpv לא נטען בלי `vulkan-1.dll`. משתמשים בזה של Windows, ורק אם הוא חסר בזה שבחבילה (`mpv/windows-x64/vulkan`, גם הוא מ-`get-mpv.ps1`).
- **למעקב:** החלון נפתח פעם אחת רובו מחוץ למסך (2026-12-12); לא שוחזר בשלוש פתיחות נוספות, וייתכן שנגרר ביד.

## סביבה
Windows, הפרויקט ב-`D:\AppsProject\binge-pilot`. ה-Shield ב-`192.168.0.16`, עם ADB ברשת.
