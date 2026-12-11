# DiscordCallRecorder для Android (APK-мод)

Порт iOS-твика [`klounnii/discord`](https://github.com/klounnii/discord) (`DiscordCallRecorder.dylib`) на Android.
На iOS твик инжектится в `.ipa` как `.dylib`; на Android то же самое делает **Xposed-модуль**, который
встраивается прямо в Discord APK через **LSPatch** (без root) или подключается через **LSPosed** (root).

## Что умеет (всё то же, что iOS-версия)
- **Локальная запись войсов (WAV, 48 kHz stereo PCM)** — перехватывает `AudioTrack.write(...)` (звук всех собеседников,
  который голосовой движок Discord отдаёт на динамик) и `AudioRecord.read(...)` (твой микрофон) и микширует их в реальном времени.
- **Запись экрана + войс (MP4, H.264 + AAC)** — кадры окна Discord снимаются внутри процесса (`PixelCopy`, 20 fps, до 1280 px),
  звук звонка подмешивается из тех же хуков. Не нужен системный диалог MediaProjection, а VoIP-звук, который Android
  запрещает захватывать штатно, попадает в видео.
- **Войсмод в реальном времени** (эффект на твой микрофон, слышат все в войсе):
  🗿 Великан · 👹 Демон · 🐿 Бурундук · 🤖 Робот · 📻 Рация · 🏔 Пещера · 🔊 Перегруз (earrape).
- **Саундпад в микрофон** — импорт MP3 / WAV / M4A / OGG / FLAC, воспроизведение прямо в войс,
  режимы «подмешивать к голосу» / «заменять микрофон», опция «слышать звук самому».
- **Меню как на iPhone** — плавающая кнопка-логотип klounnii (перетаскивается и прилипает к краю) открывает шторку «klounnii» с вкладками
  **Запись / Голос / Звуки / Ещё**: статус (Хук · Голоса · Микрофон), «Записать звонок», «В войсе» (идёт ли звонок,
  сколько длится, кто говорит), «Окно войса», «Откат», «Сохранённые записи», диагностика и логи.
- **Откат** — во время звонка сам пишет последние 1 / 5 / 10 / 15 / 30 / 45 минут (видео как на ПК: окно Discord,
  дата/время и плашки «кто говорит»). Кнопка «Сохранить» склеивает их в один MP4 — даже после конца звонка.
- **Окно войса** — маленькое плавающее окно поверх других приложений, появляется само, когда сворачиваешь Discord
  во время звонка: время, кто говорит, «Откат» (сохранить), вернуться в Discord.
- Отправка записей через системное меню «Поделиться» (Telegram, Диск, Nearby Share и т.д.).
- Записи сохраняются в **`Загрузки/DiscordRecordings`** (видны в приложении «Файлы»).

## Соответствие iOS → Android

| iOS (`klounnii/discord`)                            | Android (этот репозиторий)                                   |
|-----------------------------------------------------|--------------------------------------------------------------|
| `DCRCore.c` (кольцевой буфер, ресемплер, микшер, WAV) | `core/DcrRingBuffer`, `core/DcrPcm`, `core/DcrWavWriter`     |
| `DCRVoiceFX.c` (7 пресетов войсмода)                 | `core/DcrVoiceFx` (тот же DSP: питч-шифтер, биквады, эхо)    |
| `DCRAudioHook.m` (fishhook на CoreAudio)             | `hook/DcrAudioHook` (Xposed-хуки `AudioTrack` / `AudioRecord`) |
| `AVAudioFile` + `AVAudioConverter` (саундпад)         | `hook/DcrSoundpadDecoder` (`MediaExtractor` + `MediaCodec`)   |
| `DCRRecorderEngine.m` (WAV / AVAssetWriter MP4)      | `hook/DcrRecorderEngine` (WAV / `MediaCodec` + `MediaMuxer`)  |
| `drawViewHierarchyInRect` (кадры UIWindow)           | `PixelCopy` (кадры окна Activity)                             |
| `DCROverlayUI.m` (кнопка REC, меню, списки)          | `hook/DcrOverlay` (кнопка), `hook/DcrSheet` + `hook/DcrUi` (шторка как на iOS) |
| Откат (replay buffer)                               | `hook/DcrRecorderEngine` (кольцо 30-секундных MP4-сегментов + склейка) |
| Окно войса                                          | `hook/DcrVoiceWindow` (`TYPE_APPLICATION_OVERLAY`)            |
| `Documents/DiscordRecordings` + Share Sheet          | `Загрузки/DiscordRecordings` (MediaStore) + «Поделиться»      |
| `DCRTweak.m` (constructor)                           | `hook/DcrEntry` (`IXposedHookLoadPackage`)                    |
| `tests/test_core.c`                                  | `app/src/test/.../DcrCoreTest.java` (JUnit)                   |

## Сборка через GitHub Actions (без Android Studio)
1. Открой вкладку **Actions** → **Build DiscordCallRecorder module (APK)** → **Run workflow**
   (также запускается сам при каждом пуше).
2. Скачай артефакт **`DiscordCallRecorder-module`** → `DiscordCallRecorder-module.apk`.

Локально: `./gradlew :app:testDebugUnitTest :app:assembleRelease` (нужны JDK 17 и Android SDK).

## Установка

### Самый простой — скачать готовый APK
Открой **Releases → latest** и скачай:
- `Discord-Kettu-CallRecorder-<версия>.apk` — как на iOS: Discord + **Kettu** + запись/войсмод/саундпад;
- `Discord-CallRecorder-<версия>.apk` — то же без Kettu.

Удали обычный Discord и установи скачанный файл. Релиз пересобирается автоматически (свежий Discord + последний Kettu).

### Вариант A — без root: пропатчить свой Discord (LSPatch через GitHub Actions)
1. Найди прямую ссылку на Discord APK (одиночный `.apk`, либо `.apks` / `.xapk` / `.apkm` со сплитами).
2. **Actions** → **Build ready Discord APK (release)** → **Run workflow** → вставь ссылку.
3. Скачай готовый APK из **Releases → latest**.
4. Удали оригинальный Discord (подпись другая) и установи пропатченный:
   - один `.apk` — обычной установкой;
   - несколько `.apk` (сплиты) — через **SAI** / **Split APKs Installer** (выбрать все файлы сразу).

### Вариант B — без root, на телефоне (LSPatch Manager)
1. Установи `DiscordCallRecorder-module.apk` и приложение **LSPatch** (manager).
2. LSPatch → «Применить патч» → выбери установленный Discord → режим **Integrated / Встроить модули** →
   отметь **Discord Call Recorder + FX** → установи результат (оригинальный Discord удалить).
   В режиме **Local** модуль можно обновлять без повторного патча.

### Вариант C — root (LSPosed)
Установи `DiscordCallRecorder-module.apk`, включи модуль в **LSPosed** для `com.discord`, перезапусти Discord.

## Проверка на устройстве
1. Зайди в любой голосовой канал в Discord.
2. Нажми на плавающую кнопку-логотип klounnii.
3. На вкладке «Запись» чипы должны стать зелёными: `● Хук`, `● Голоса 48 кГц`, `● Микрофон ✓`,
   а в «В войсе» — время звонка. Подробно — «Ещё → Диагностика / Логи».
4. «Откат» начнёт копить минуты сам. «Записать звонок» — ручная запись MP4; «Ещё → Записать только звук» — WAV.

## Ограничения и советы
- Модуль работает с Java-аудиотрактом (`AudioTrack` / `AudioRecord`), который голосовой движок Discord (WebRTC)
  использует по умолчанию. Если в диагностике «Участники: нет» или «Микрофон: нет» во время звонка — в настройках
  голоса Discord переключи аудиоподсистему на стандартную / отключи **OpenSL ES** (если такая опция есть в твоей версии)
  и перезайди в войс.
- Для чистого войсмода отключи шумоподавление **Krisp** в настройках голоса Discord (как и на iOS) —
  оно может «съедать» эффект.
- Запись экрана снимает окно Discord; видеопотоки/демонстрации экрана, которые рисуются в отдельной `SurfaceView`,
  могут оказаться чёрными. Плавающая кнопка и диалоги мода в видео не попадают.
- «В войсе» показывает, идёт ли звонок и кто говорит (по звуку). Список участников и их платформы (ПК / телефон /
  браузер) Android-версия не видит — эти данные не проходят через аудио-хуки.
- Откат хранится во временной папке Discord; 45 минут — это примерно до 1 ГБ места.
- «Окно войса» требует разрешения «Поверх других окон» (меню само откроет настройку). Сборка добавляет его в
  манифест Discord, если там его нет.
- Минимальная версия Android — 7.0 (API 24); запись экрана через `PixelCopy` — Android 8.0+,
  на 7.x используется программная отрисовка окна.
- Записывай разговоры только с согласия собеседников и в рамках законов своей страны.

## Структура
```
app/src/main/java/com/dcr/core/   — чистая Java: кольцевой буфер, PCM/ресемплер/микшер, WAV, войсмод (покрыто тестами)
app/src/main/java/com/dcr/hook/   — Xposed-часть: хуки аудио, рекордер, хранилище записей, UI, точка входа
app/src/main/assets/xposed_init   — класс точки входа для LSPosed / LSPatch
xposed-stubs/                     — compile-only заглушки Xposed API (в APK не попадают)
.github/workflows/                — сборка модуля и автопатч Discord через LSPatch
```
