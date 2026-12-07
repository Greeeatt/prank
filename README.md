# TV Viewer 1.0.3 hotfix

## Исправление ошибки на Android TV

На скриншоте пользователя зафиксирован crash в цепочке:

- PhoneWindow.getInsetsController()
- ViewerActivity.onCreate()

Причина: запрос WindowInsetsController выполнялся в prepareWindow() до setContentView(). На части прошивок Android TV Window/DecorView в этот момент ещё не подготовлены, поэтому внутренний вызов падал с NullPointerException.

Исправление:
- базовые параметры окна устанавливаются отдельно;
- Canvas View сначала передаётся в setContentView();
- immersive mode включается через decorView.post() после прикрепления;
- onResume и onWindowFocusChanged повторяют безопасный вызов;
- используется View.getWindowInsetsController(), который может вернуть null до прикрепления View;
- если controller недоступен или прошивка выбрасывает RuntimeException, применяется совместимый systemUiVisibility fallback;
- исключение полноэкранного режима больше не может завершить Activity.

Официальная документация Android указывает, что View.getWindowInsetsController() возвращает null, если View не прикреплён к окну: https://developer.android.com/reference/android/view/View#getWindowInsetsController()

## APK

Только TV Viewer APK пересобирается и публикуется этим hotfix workflow. Контроллер смартфона 1.0.2 менять не требуется.

Файл: tvviewer/build/outputs/apk/release/tvviewer-release.apk

Сборка: gradle --no-daemon clean :tvviewer:assembleRelease

Функциональное тестирование на телевизоре не выполнялось.
