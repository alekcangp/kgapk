# Крутая горка · kgsport

Приложение с интерактивной картой лыжных трасс «Крутая горка» (Омск) для **Android TV** и **смартфонов**.

Веб-интерфейс работает внутри системного Android WebView, оболочка собрана на Capacitor.

---

## Возможности

- Работает на Android TV и смартфонах, один APK.
- Карта трасс с офлайн-кэшем тайлов.
- Скачивание треков в GPX в папку «Загрузки».
- Автозапуск приложения после включения телевизора.

---

## Установка

**Android TV**

1. Включите установку из неизвестных источников для файлового менеджера.
2. Скопируйте APK на ТВ (флешка, сеть или `adb install`).
3. Установите и запустите.

**Смартфон**

1. Скачайте APK из раздела [Releases](https://github.com/alekcangp/kgapk/releases).
2. Разрешите установку из неизвестных источников при запросе.
3. Установите и запустите.

```bash
adb install -r kgsport.apk
```

---

## Сборка

Нужны JDK 17 и Android SDK 34.

```bash
cd android
./gradlew assembleRelease --console=plain
```

Готовый файл: `android/app/build/outputs/apk/release/app-release.apk`
(без `android/keystore.properties` — `app-release-unsigned.apk`, ставить нельзя).
В релиз на GitHub ассет загружается под именем `kgsport.apk`.

Для подписи используется `android/keystore.properties` — файл не хранится в репозитории.

---

## Структура проекта

```
kgapk/
├── android/               # Android-проект (Gradle), оболочка WebView
├── www/                   # Собранные веб-ассеты (webDir, попадают в APK)
├── package.json           # Capacitor CLI для `npx cap sync`
└── capacitor.config.json
```

Исходники веб-интерфейса живут в отдельном репозитории
[`alekcangp/kgsport`](https://github.com/alekcangp/kgsport): там выполняется
`npm run build`, а готовый `dist` копируется сюда в `www`.
