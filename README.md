# Android TV Update Remote 1.0.2 + TV Viewer 1.0.2

Содержит два APK: контроллер смартфона и автономный TV Viewer.

## Новый механизм запуска (1.0.2)

TV Viewer объявляет стандартный intent-filter для Android web-view ссылок: ACTION_VIEW + DEFAULT + BROWSABLE и зарезервированный host tvviewer.invalid. Контроллер отправляет стандартный web-style Intent с HTTP/HTTPS URI и целевым пакетом TV Viewer. Это запускает собственную нативную Activity, не запуская Chrome или другой браузер и не подменяя системный пакет браузера.

TV Viewer продолжает рисовать экран напрямую средствами Android Canvas. WebView, браузер, HTML engine и сетевые разрешения не требуются.

Если пользователь отключил именно TV Viewer через ADB TV, контроллер определяет это через pm list packages -d и включает только собственный пакет TV Viewer. Остальные настройки и пакеты телевизора не меняются.

После ACTION_VIEW контроллер ждёт foreground Activity и проверяет, что процесс TV Viewer жив. Если запуск отклонён или Activity не вышла на передний план, статус содержит диагностику package state, текущего Activity/window focus и подходящие записи AndroidRuntime/ActivityTaskManager из logcat. В таком случае состояние «активен» не выставляется.

## TV Viewer

- Android Canvas, без WebView/браузера/интернета.
- Нет LAUNCHER или LEANBACK_LAUNCHER.
- Обычный пакет виден в Settings → Apps как TV Viewer.
- Запуск по ACTION_VIEW/BROWSABLE URI через авторизованный ADB.
- Прогресс сохраняется в SharedPreferences на ТВ.
- Back закрывает просмотрщик; Home не блокируется.
- Полноэкранный режим и удержание экрана включённым.

## Установка

1. Установите tvviewer-release.apk на ТВ поверх прошлой версии (подпись та же).
2. Установите app-debug.apk на телефон поверх прошлой версии.
3. Подключите телефон и ТВ к одной сети, включите классический ADB TCP/IP.
4. Нажмите FIND SERVER AUTOMATICALLY, подтвердите RSA-авторизацию при запросе.
5. Нажмите СТАРТ ПРАНКА.
6. Если запуск не удался, скопируйте полный текст статуса из приложения: он теперь должен включать точную причину отказа или краткий Android diagnostic output.

## Сборка

Java 17, Gradle 8.9, Android SDK 35. Только Gradle assembleDebug и assembleRelease; функциональные тесты не запускаются.
