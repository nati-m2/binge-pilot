# תרגומים: איך מוסיפים שפה

שפת הממשק נבחרת בתוך האפליקציה (הגדרות → שפה), בלי קשר לשפת המערכת. ברירת המחדל היא English.
השפות הנתמכות כרגע: English, עברית, Español, Français, Deutsch, Português (ברזילאית), Русский, العربية.

## איפה נמצא הטקסט
| קובץ | תוכן |
|---|---|
| `app/src/main/res/values/strings.xml` | אנגלית. **המקור:** כל מחרוזת חדשה נכתבת קודם כאן. |
| `app/src/main/res/values-iw/strings.xml` | עברית (Android שומר את השם הישן `iw`). |
| `values-es`, `values-fr`, `values-de`, `values-pt`, `values-ru`, `values-ar` | ספרדית, צרפתית, גרמנית, פורטוגזית, רוסית, ערבית. |
| `mobile/src/main/res/values*/strings_mobile.xml` | אפליקציית הטלפון: הטקסטים שלה בלבד (`m_…`), וגרסת טלפון לטקסט של הטלוויזיה באותו שם. כל השאר נלקח מ-`app/`. |
| `app/src/main/kotlin/app/bingepilot/data/Languages.kt` | הרשימה היחידה של השפות: קוד, תג BCP-47 ושם בשפה עצמה. |

כותרות שמגיעות מהשרת לא מתורגמות. הן מוצגות עם `TextDirection.Content`, כך שהכיוון נקבע לפי הטקסט עצמו.

## הוספת שפה (למשל ספרדית, `es`)
1. להעתיק את `values/strings.xml` ל-`values-es/strings.xml` ולתרגם.
   - לא מעתיקים מחרוזות עם `translatable="false"` (למשל `app_name`).
   - לשמור על placeholders כמו `%s`, `%1$d` ועל הסדר שלהם.
2. להוסיף שורה ב-`Languages.all`:
   ```kotlin
   Language("es", "es", "Español"),
   ```
3. להוסיף את הקוד ל-`resourceConfigurations` ב-`app/build.gradle.kts` וב-`mobile/build.gradle.kts`. בלי זה R8 מוחק את התרגום מה-APK.
4. לבנות, לבחור את השפה בהגדרות ולעבור על כל המסכים: טקסט ארוך שנחתך בכפתורים ובכרטיסים.

שפה מימין לשמאל (ערבית `ar`, פרסית `fa`) עובדת בלי קוד נוסף: הכיוון נגזר מה-Locale. סרגל הזמן בנגן נשאר LTR תמיד.

## בדיקה מהירה שלא חסרות מחרוזות
Android Lint מדווח `MissingTranslation` על כל מפתח שקיים באנגלית וחסר בשפה אחרת:
```powershell
.\gradlew :app:lintDebug :mobile:lintDebug
```
