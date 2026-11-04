# Сборка APK в Windows без Android Studio

Нужно: JDK 17, Android SDK (командные инструменты). Gradle ставить не нужно: в проекте есть `gradlew.bat`.

## 1. JDK 17
Установите Temurin 17 (https://adoptium.net) и проверьте: `java -version` (должно быть 17.x).
Если команда не находится, задайте переменную `JAVA_HOME` на папку JDK.

## 2. Android SDK
1. Скачайте «Command line tools only» для Windows: https://developer.android.com/studio#command-line-tools-only
2. Распакуйте так, чтобы получилось `C:\Android\cmdline-tools\latest\bin\sdkmanager.bat`
   (содержимое архива кладётся в папку `latest`).
3. В PowerShell:
   ```
   $env:ANDROID_HOME = "C:\Android"
   & "C:\Android\cmdline-tools\latest\bin\sdkmanager.bat" --licenses
   & "C:\Android\cmdline-tools\latest\bin\sdkmanager.bat" "platform-tools" "platforms;android-36" "build-tools;36.0.0"
   ```

## 3. Путь к SDK
В корне проекта создайте файл `local.properties`:
```
sdk.dir=C\:\\Android
```

## 4. Сборка
В папке проекта:
```
.\gradlew.bat assembleDebug      # отладочный APK, подписывается автоматически
.\gradlew.bat assembleRelease    # релизный, сжатый (R8)
```
Первый запуск скачает Gradle и зависимости (нужен интернет).
Результат: `app\build\outputs\apk\debug\app-debug.apk` и `app\build\outputs\apk\release\`.

## 5. Подпись релиза
Без ключа `assembleRelease` даёт неподписанный APK (`app-release-unsigned.apk`), он не установится.
1. Создайте ключ один раз, в корне проекта (если `keytool` не найден, он лежит в `bin` папки JDK):
   ```
   keytool -genkeypair -v -keystore revda.jks -alias revda -keyalg RSA -keysize 2048 -validity 10000
   ```
   Задайте пароль и ответьте на вопросы (имя, организация — любые).
2. Рядом с `revda.jks` создайте файл `keystore.properties`:
   ```
   storeFile=revda.jks
   storePassword=ВАШ_ПАРОЛЬ
   keyAlias=revda
   keyPassword=ВАШ_ПАРОЛЬ
   ```
   Путь `storeFile` считается от корня проекта. Если ключ лежит в другом месте, пишите путь с прямыми слэшами: `storeFile=C:/keys/revda.jks`.
3. `.\gradlew.bat assembleRelease` — получится подписанный `app\build\outputs\apk\release\app-release.apk`.

Ключ и пароли храните в надёжном месте и никому не передавайте: без них приложение не обновить поверх установленного.
Файлы `revda.jks` и `keystore.properties` не должны попадать в git (они уже в `.gitignore`).

## 6. Установка на телефон
Включите «Отладку по USB» и выполните: `C:\Android\platform-tools\adb install app\build\outputs\apk\release\app-release.apk`
(или просто скопируйте APK на телефон и откройте).
