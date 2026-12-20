# vPod

[English](README.md) · **Русский**

**vPod** — Android-приложение для мониторинга и управления standalone-хостами VMware ESXi (5.0–9.x) напрямую, без vCenter Server. Приложение работает с хостом через vSphere SOAP API (HTTPS, порт 443), а для части операций с хостом — через SSH. Все данные остаются на устройстве.

## Зачем vPod?

На момент создания vPod нам не удалось найти поддерживаемое открытое Android-приложение, которое даёт полноценный мониторинг и управление standalone-хостом ESXi без vCenter:

- **VMware vSphere Mobile Client** рассчитан и протестирован на vCenter Server 6.0 и новее; это не консоль отдельного хоста ESXi.
- **VMware vSphere Mobile Watchlist** (более старое приложение) умел подключаться к отдельному хосту ESXi, но был снят с публикации, ограничен наблюдением за списком и не является открытым.
- Другие сторонние Android-инструменты решают только узкие задачи и не дают полноценной консоли standalone ESXi.

vPod создан, чтобы закрыть этот пробел: он подключается напрямую к хосту ESXi, не требует vCenter, агента, облачного сервиса и учётной записи. Если вы знаете поддерживаемое открытое приложение для этого сценария — создайте issue.

## О VMware ESXi

Standalone-хост ESXi — это отдельный гипервизор, которым управляют без vCenter Server. Его API управления — vSphere Web Services API: SOAP 1.1 поверх HTTPS на порту 443, пространство имён `urn:vim25`, endpoint `/sdk/vimService`. vPod использует это API для инвентаря, метрик производительности, событий, задач, датчиков и операций управления, а SSH — для резервного получения лицензии и операций с хостом, таких как команды `esxcli`.

```text
┌───────────────────┐      ┌────────────────┐      ┌──────────────────────────┐
│   Устройство      │      │      vPod      │      │  Standalone-хост ESXi    │
│   Android         │ ───► │ Kotlin + Go    │ ───► │ HTTPS 443 SOAP /sdk      │
│ UI, Room, алерты  │ ◄─── │ govmomi + SSH  │ ◄─── │ ВМ, хранилища, события   │
└───────────────────┘      └────────────────┘      └──────────────────────────┘
```

Приложение общается только с теми хостами ESXi, которые вы добавили. Серверной части и телеметрии нет.

## О приложении

vPod — нативное Android-приложение (Kotlin, Jetpack Compose Material 3, Room, WorkManager) с Go-ядром на [govmomi](https://github.com/vmware/govmomi), упакованным в Android AAR через `gomobile`. Данные хранятся локально в Room (`vpod.db`); пароли — только в EncryptedSharedPreferences с ключом в Android Keystore. Приложение работает офлайн с кешированными данными и умеет опрашивать хосты в фоне. Интерфейс только на английском языке. Минимальная версия Android — 8.0 (API 26).

<p align="center">
  <img src="docs/screenshots/screenshot-1.jpg" height="420" alt="Интерфейс vPod, экран 1">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-2.jpg" height="420" alt="Интерфейс vPod, экран 2">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-3.jpg" height="420" alt="Интерфейс vPod, экран 3">
</p>

<p align="center">
  <img src="docs/screenshots/screenshot-4.jpg" height="420" alt="Интерфейс vPod, экран 4">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-5.jpg" height="420" alt="Интерфейс vPod, экран 5">&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/screenshot-6.jpg" height="420" alt="Интерфейс vPod, экран 6">
</p>

## Основные возможности

- **Прямое подключение к standalone ESXi.** Добавление одного или нескольких хостов ESXi 5.0–9.x по адресу, логину и паролю; vCenter не нужен. Адрес можно вводить как `https://host/`, `http://host/`, `host` или `host:port` — он нормализуется к HTTPS на порту 443.
- **Контроль TLS.** Строгая проверка, TOFU-пин сертификата (SHA-256) и профиль legacy TLS для старых хостов; глобального режима «доверять всем» нет. Отпечаток сертификата показывается перед первым подключением.
- **Зашифрованные учётные данные.** Пароли хранятся только в EncryptedSharedPreferences + Android Keystore, если включена галочка «Save password», и не попадают в базу, логи или резервные копии.
- **Хосты и дашборды.** Карточки хостов со статусом online/устарели/ошибка, версией и сборкой ESXi, CPU/RAM/аптаймом/свободным местом и числом ВМ; дашборд хоста с плитками обзора, кольцевыми индикаторами, спарклайнами, списком ВМ с поиском и фильтрами состояния, хранилищами, экспортом JSON/CSV и журналом вызовов.
- **Фоновый мониторинг и история.** Опрос в foreground-сервисе для открытого экрана хоста, опрос через WorkManager раз в 15 минут, хранение в Room с агрегатами raw/5m/1h, настраиваемый ретеншен, предохранитель БД 300 МБ, backoff и офлайн-режим с кешем.
- **Графики.** История CPU, памяти, сети, дисков и задержки дисков за 1 час, 24 часа, 7 дней и 30 дней с обнаружением разрывов, выбором точки и перетаскиванием для просмотра.
- **ВМ, события и датчики.** Карточка ВМ с потреблением ресурсов и спарклайнами, события и задачи с фильтрацией и поиском, датчики оборудования со статусом и единицами, алерты с локальными пороговыми правилами и уведомлениями.
- **Операции управления.** Питание ВМ (вкл/выкл/пауза/сброс/завершение гостя/перезагрузка гостя), снапшоты (создать/вернуть/удалить), настройка CPU и памяти, добавление диска, удаление устройства, скриншот консоли и логи ВМ; режим обслуживания хоста, перезагрузка и выключение, службы, vSwitch/порт-группы/DNS, NTP, локальные учётные записи, пересканирование хранилищ, SNMP, SSH и логи хоста. Разрушающие операции требуют подтверждения (самые опасные — двойного), каждая операция пишется в журнал аудита, а глобальный переключатель «только чтение» блокирует управляющие вызовы.
- **Проверка обновлений.** About → Update проверяет GitHub-релизы проекта (`MrKsey/vpod`), показывает заметки к релизу и открывает страницу релиза. Автоматическую проверку можно включить в том же разделе.
- **Интерфейс только на английском и темы.** Системная, светлая и тёмная темы, динамические цвета Material You на Android 12+, раскладка для планшетов.

## Установка

1. Скачайте APK из раздела [последних релизов](https://github.com/MrKsey/vpod/releases/latest).
2. Выберите сборку для архитектуры устройства:
   - `arm64-v8a` — большинство современных Android-устройств (64-битный ARM);
   - `armeabi-v7a` — устройства с 32-битной ARM-архитектурой.
3. Установите APK. При необходимости разрешите установку приложений из выбранного источника в настройках Android.
4. Запустите vPod, нажмите **Add host**, введите адрес хоста (например, `192.168.1.10` или `https://192.168.1.10/`), логин и пароль, проверьте сертификат, проверьте подключение и сохраните хост.
5. Откройте дашборд хоста и нажмите **Collect**; при необходимости включите фоновый мониторинг или «Save password», чтобы приложение опрашивало хост в фоне.

Обновления устанавливаются поверх существующего приложения без удаления: все релизы подписаны одним ключом и имеют возрастающий `versionCode`. Хосты, настройки и собранная история сохраняются. Проверить обновления также можно в **About → Update**.

## Сборка из исходного кода

Сборка выполняется в Linux (или в Git Bash на Windows). Необходимы Go 1.26+, JDK 17, Android SDK с platform 37.1 и build-tools 37.0.0, Android NDK 27.0.12077973 и `gomobile`/`gobind` версии `golang.org/x/mobile`, зафиксированной в `vspherecore/go.mod`.

Настройте переменные окружения, указав фактические пути:

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.0.12077973"
export JAVA_HOME="/usr/lib/jvm/java-17-openjdk-amd64"
export PATH="$JAVA_HOME/bin:$(go env GOPATH)/bin:$PATH"
```

### 1. Сборка Go-ядра (arm + arm64)

```bash
go install golang.org/x/mobile/cmd/gomobile@v0.0.0-20261210021432-8278c22f72ca
go install golang.org/x/mobile/cmd/gobind@v0.0.0-20261210021432-8278c22f72ca
scripts/build-aar.sh
```

Скрипт собирает `android/app/libs/vspherecore.aar` с нативными библиотеками `armeabi-v7a` и `arm64-v8a` и проверяет выравнивание 64-битной библиотеки на 16 КБ.

### 2. Сборка APK

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleRelease --console=plain
```

Готовые APK-файлы находятся в `android/app/build/outputs/apk/release/`:

```text
vpod-<version>-arm64-v8a.apk
vpod-<version>-armeabi-v7a.apk
```

Параметры подписи release-сборки берутся из `~/.gradle/gradle.properties` (`vpod.keystore`, `vpod.keystore.password`, `vpod.key.alias`, `vpod.key.password`, `vpod.cert.sha256`) или из переменных окружения (`VPOD_KEYSTORE_PATH`, `VPOD_KEYSTORE_PASSWORD`, `VPOD_KEY_ALIAS`, `VPOD_KEY_PASSWORD`, `VPOD_CERT_SHA256`); в репозитории они не хранятся. Без keystore release-сборка использует debug-подпись — такие APK публиковать нельзя. Release-workflow восстанавливает keystore из секретов GitHub и сверяет SHA-256 сертификата перед публикацией.

Версия задаётся в одном месте — `android/version.properties`: `versionName` в формате semver (`MAJOR.MINOR.PATCH`), `versionCode = major*1000000 + minor*1000 + patch`. Для APK по ABI используется слот архитектуры (`base*10 + 1` для `armeabi-v7a`, `base*10 + 2` для `arm64-v8a`), чтобы каждую архитектуру можно было обновлять независимо.

### 3. Тесты

```bash
cd vspherecore
go test ./...

cd ../android
./gradlew :app:testDebugUnitTest --console=plain          # JVM-тесты
./gradlew :app:connectedDebugAndroidTest --console=plain  # instrumented-тесты, нужен подключённый телефон
```

### 4. Релизы

1. Обновите `android/version.properties` (`versionName` и `versionCode`).
2. Добавьте в `CHANGELOG.md` раздел `## [version] — дата` (каждый пункт — одной строкой).
3. Закоммитьте и запушьте `main`.
4. Создайте и запушьте тег `vX.Y.Z`, совпадающий с `versionName`.
5. Workflow `Release` собирает подписанные APK для обеих архитектур, проверяет SHA-256 сертификата, создаёт `SHA256SUMS.txt` и публикует GitHub-релиз с разделом changelog в качестве описания.

Workflow `CI` запускает Go-тесты, собирает AAR и APK и загружает их как артефакты. Он не запускается при изменениях только документации (`README.md`, `README.ru.md`, `CHANGELOG.md`, `LICENSE`, `docs/**`, `.gitattributes`, `.gitignore`) и локальных вспомогательных скриптов, не влияющих на бинарник приложения.

## Безопасность

- Пароли хранятся только в EncryptedSharedPreferences (AES-256) с ключом в Android Keystore; `allowBackup=false`, пароли не пишутся в Room, журнал аудита или logcat.
- TLS: для каждого хоста профили strict, TOFU-пин и legacy; глобального «принимать все» нет. При смене сертификата возвращается `TLS_PIN_MISMATCH` с обоими отпечатками. Все соединения идут только по HTTPS: адрес `http://` принимается в интерфейсе, но приводится к `https://`, так как API ESXi работает только по HTTPS, а конфигурация network security запрещает cleartext для платформенного стека.
- Операции управления проверяют возможности хоста, требуют подтверждения и записываются в журнал аудита; глобальный переключатель «только чтение» их блокирует.
- Нет аналитики, телеметрии и облачной серверной части: приложение подключается только к добавленным хостам и к GitHub при проверке обновлений.

vPod не связан с VMware, Inc. или Broadcom Inc. VMware ESXi — товарный знак Broadcom Inc.

## Донаты

Поддержать проект можно донатом на любой из кошельков ниже.

<table>
  <tr>
    <td align="center">
      <img src="docs/screenshots/donate/bitcoin.jpg" width="220" alt="QR-код Bitcoin"><br>
      <b>Bitcoin</b><br>
      <code>bc1qdf9wryj6tnyyr7ed4dkfv03nn0dxjf27xshfcr</code>
    </td>
    <td align="center">
      <img src="docs/screenshots/donate/ethereum.jpg" width="220" alt="QR-код Ethereum"><br>
      <b>Ethereum</b><br>
      <code>0xE22FAB5337A5506D9e7Ef9D4914De4d963Fbbf88</code>
    </td>
  </tr>
  <tr>
    <td align="center">
      <img src="docs/screenshots/donate/solana.jpg" width="220" alt="QR-код Solana"><br>
      <b>Solana</b><br>
      <code>7XcNM2M9rndFbJdjRtyycxkQXq8dPXEP87toiQX4EZfx</code>
    </td>
    <td align="center">
      <img src="docs/screenshots/donate/tron.jpg" width="220" alt="QR-код Tron"><br>
      <b>Tron</b><br>
      <code>TCYpTxSmdPNp4fmRwtPGk3HHBf77FypeA</code>
    </td>
  </tr>
</table>

## Лицензия

Проект распространяется под лицензией [GPL-3.0](LICENSE).
