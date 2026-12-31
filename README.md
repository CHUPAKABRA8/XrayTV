# XrayTV

Нативный, быстрый и лёгкий Android TV клиент на базе **Xray-core v26.12.22** (`AndroidLibXrayLite`), спроектированный под пульты D-pad и приставки с ограниченным объёмом ОЗУ (протестирован на Xiaomi Mi Box S 3rd Gen, Android 14 `armeabi-v7a`).

## Основные возможности

- **Нативный Xray TUN + 2 процесса:** отдельный `:vpn`-процесс (`~34 MB PSS`) и лёгкий UI без Flutter/Compose (холодный старт `~560 ms`, `DiffUtil` + 1-секундный HUD без сброса D-pad фокуса).
- **Протоколы (схема Xray-core v26):** `VLESS` (Reality / TLS / WS / gRPC / XHTTP / HTTPUpgrade), `VMess`, `Trojan`, `Shadowsocks`, `SOCKS`, `WireGuard`, `Hysteria 2` (включая `obfs=salamander`), сырой Xray JSON.
- **Подписки с HWID и автообновлением:** автоматическая передача `x-hwid`, `x-device-os`, `x-ver-os`, `x-device-model` (или ручной HWID), настраиваемый таймер автообновления (отключено / по заголовку сервера / 1 ч / 6 ч / 12 ч / 24 ч / 3 дн. / 7 дн. / вручную), сохранение выбранного сервера, закреплённых (`★`) и пингов при обновлении, счётчик трафика и оставшихся дней.
- **Веб-панель строго по запросу:** выключена по умолчанию, запускается кнопкой в `Настройки -> Подписки и QR` (QR-код + LAN URL `:8899`) и автоматически останавливается при выходе; поддерживает импорт подписок/JSON, правила, приложения, экспорт/импорт бэкапа и живые логи.
- **Полный ручной ввод на ТВ:** все подписки, ссылки, правила маршрутизации, DNS, HWID, TLS-фрагментация и источники Geo-баз редактируются прямо с пульта (с поддержкой буфера обмена).
- **Проверка задержки:** `Via Proxy (GET)`, `Via Proxy (HEAD)`, `TCP` со стриминговым прогрессом, отменой и проверкой Exit IP через активный туннель.
- **Маршрутизация Xray без утечек DNS:**
  - Виртуальный TUN DNS (`10.10.0.2`) + блокировка DoT-проб `:853`, `dns-remote` через `proxy`, `dns-domestic` с `skipFallback: true` только для прямых правил и хоста VPN-сервера, поддержка DoH и `FakeDNS`.
  - Прозрачная маршрутизация без скрытых правил: выбор маршрута по умолчанию (`По умолчанию: VPN` или `По умолчанию: Напрямую`) + переключатель `Обход LAN` + пользовательские правила (`domain:`, `full:`, `keyword:`, `regexp:`, `geosite:`, `geoip:`, CIDR, порты, сеть) с шаблонами, тестером доменов и живыми логами `GoLog`.
  - Split-tunneling по приложениям (с иконками, поиском, сбросом выбора и переключением системных приложений).
- **Надёжность на ТВ:** `Kill Switch`, `NetworkCallback`, автовосстановление туннеля после сна (`Wake Recovery`), автоподключение при загрузке (`BootReceiver`), сериализация переключений через `Mutex`.

## Сборка локально

Требования: **JDK 17**, **Android SDK** (`compileSdk 35`, `build-tools 35.0.0`), **Gradle 8.11.1**.

1. Загрузите бинарные зависимости (`libv2ray.aar`, `geoip.dat`, `geosite.dat`):
   - Windows (PowerShell):
     ```powershell
     .\scripts\fetch-deps.ps1
     ```
   - Linux / macOS:
     ```bash
     bash scripts/fetch-deps.sh
     ```
2. Соберите релизные APK:
   ```bash
   gradle assembleRelease --no-daemon
   ```
   Готовые APK (`armeabi-v7a`, `arm64-v8a`, `universal`) появятся в `app/build/outputs/apk/release/`.
3. Установка на Android TV по ADB (для 32-bit приставок вроде Mi Box S 3rd Gen):
   ```bash
   adb install -r app/build/outputs/apk/release/app-armeabi-v7a-release.apk
   ```

## CI-сборка (GitHub Actions)

Workflow `.github/workflows/build.yml` автоматически скачивает `AndroidLibXrayLite v26.12.22` + Geo-базы, собирает `assembleRelease` и публикует APK-артефакты для каждой сборки.
