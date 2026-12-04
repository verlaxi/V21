# V21

Исходный код клиентов V21 для Android и Windows.

## Android

1. Откройте каталог android в Android Studio. Требуются Android SDK 35 и JDK 17 или новее.
2. Соберите AndroidLibXrayLite с совместимой версией Xray-core и положите libv2ray.aar в android/app/libs/. В существовавшем AAR обнаружена ревизия Xray-core 676eaf66f8f0. Точная ревизия обёртки пока не установлена.
3. В каталоге android выполните .\gradlew.bat assembleDebug.

Ручной импорт профилей и подписок доступен из приложения. Публичная копия использует адрес подписки, введённый пользователем.

## Windows x64

Требуется MinGW-w64. Выполните в каталоге windows:

    windres v21-client.rc -O coff -o v21-client.o
    gcc -O2 -shared -static-libgcc -o top_core.dll top_core.c -lwinhttp -lws2_32 -liphlpapi
    gcc -O2 -mwindows -static-libgcc -o V21.exe top_app.c v21-client.o -lws2_32 -lshell32 -ldwmapi -lgdi32 -lole32 -ladvapi32

Для запуска положите xray.exe, geoip.dat, geosite.dat и wintun.dll в windows/core/. Используйте Windows-сборку Xray-core v26.10.31 и x64-сборку Wintun. Интерфейс запускается через Microsoft Edge.

## Сторонние компоненты

- Xray-core для Android — [ревизия 676eaf66f8f0](https://github.com/XTLS/Xray-core/tree/676eaf66f8f0)
- Xray-core для Windows — [релиз v26.10.31](https://github.com/XTLS/Xray-core/releases/tag/v26.10.31)
- Связующая библиотека Android — [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)
- Windows-драйвер — [Wintun](https://www.wintun.net/)

В каталоге licenses находятся MPL 2.0 для Xray, LGPL 3.0 для AndroidLibXrayLite и условия готовой сборки Wintun. Перед публикацией APK требуется точная ревизия обёртки, соответствующие исходники и выполнение условий LGPL для распространения связанной сборки. Собственный код V21 опубликован по Mozilla Public License 2.0. См. [LICENSE](LICENSE).

Сборки Android и Windows, ключи подписи, личные профили, резервные копии и серверные данные хранятся отдельно.
