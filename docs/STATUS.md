# Стан проєкту

Єдина точка входу «де ми зараз». Датовані звіти лежать у [`archive/`](archive/); цей файл
посилається на останні з них і оновлюється разом з кожним етапом.

Оновлено: 2026-11-21 (release hardening, Google Play Billing і видалення self-updater злито в `master`, PR #5; версія 0.9.8).

## Версія

- `applicationId` `app.zorik.player`; `versionName` 0.9.8, `versionCode` 17 (`app/build.gradle.kts`; CI може перевизначити через
  `-Pzorik.versionCode` / `-Pzorik.versionName`).
- `codex/release-0.9.6` злито в `master` (5522ac7); підняття версії — гілка `codex/release-0.9.8`.

## Що перевірено

Автоматичні gates (локально, 2026-11-21, після фаз A–E і білінгу):

| Gate | Результат |
| --- | --- |
| `testDebugUnitTest` | 3186 тестів, 0 падінь (до змін — 3149) |
| `testReleaseUnitTest` / `testPlayUnitTest` | 2476 / 2476, 0 падінь (play — з живим Play Billing) |
| `:core:test` | 133 тести, 0 падінь |
| `verifyRoborazziDebug` | 151 еталон (до змін — 115), зелено |
| `lintDebug`, `lintRelease`, `detekt` | OK |
| `:core:detektMain`, `:app:detektDebug` | OK; detekt з резолюцією типів, у CI з 2026-12-04 (див. нижче) |
| `:core:detektTest`, `:app:detektDebugUnitTest`, `:app:detektDebugAndroidTest` | OK; тести теж, у CI з 2026-12-08 |
| `check-architecture-boundaries.sh`, `check-doc-references.sh` | OK |
| `check-max-file-lines.sh` | OK; з 2026-12-03 запускається в CI (див. нижче) |
| 16 KB page size (Play) | усі `.so`: zip-align і ELF `p_align` = 16384 |

Останні звіти перевірок на пристроях:

- [Cinema V2, етап 5 — Samsung](archive/CINEMA_V2_STAGE5_SAMSUNG_2026-11-14.md): 224/230
  instrumented-тестів без падінь, фінальні локальні перевірки й APK.
- [Cinema V2, етап 4](archive/CINEMA_V2_STAGE4_VERIFICATION_2026-11-14.md) і
  [етап 3](archive/CINEMA_V2_STAGE3_VERIFICATION_2026-11-13.md).
- [Підготовка до Play Store](archive/PLAY_STORE_SUBMISSION_2026-10-26.md),
  [завершення релізу](archive/RELEASE_COMPLETION_2026-10-26.md),
  [стабілізація CI](archive/CI_STABILIZATION_2026-10-27.md).

## Release hardening (2026-11-20/21)

Маркери фаз A–F з цифрами — у кінці
[`archive/CODEX_PROMPT_RELEASE_HARDENING_2026-11-20.md`](archive/CODEX_PROMPT_RELEASE_HARDENING_2026-11-20.md).

- A: 13 з 13 великих файлів розбито. Останні три — 2026-12-03, за відповідальностями: `ProxyServer` →
  `ProxyProducers`, `ProxyUpstreamServing`; `PlayerViewModel` → `PlayerStallHooks`, `PlayerRemoteTargets`,
  `PlayerForeground`, `PlayerPlaybackControls`; `CastSessionRepository` → `CastReceiverLoader`, `CastDelivery`.
  `check-max-file-lines.sh` тепер у CI.
- Detekt 2 без резолюції типів мовчки пропускає частину правил (`UnusedPrivateProperty`, `InjectDispatcher`,
  `LongParameterList` тощо). З 2026-12-04 CI запускає ще `:core:detektMain :app:detektDebug`; знайдене виправлено.
- Звичайний `detekt` читає лише `src/main` і `src/test`: `src/androidTest` (64 файли) і `src/testDebug` не
  перевірялися зовсім. З 2026-12-08 CI запускає типізований detekt і для тестів. Він знайшов 146 зауважень:
  `InjectDispatcher` (72) для тестів вимкнено в конфігурації з поясненням, `FunctionNaming` звільняє `@Test`
  за анотацією, решту виправлено в коді.
- B: ця сторінка; 106 звітів у `archive/`.
- C: [оновлення 0.9.3 → 0.9.7 без втрати даних](archive/RELEASE_UPGRADE_VERIFICATION_2026-11-20.md) (API 36);
  підписаний реліз з HEAD і API 30 — за власником.
- D: [базова лінія продуктивності](archive/PERFORMANCE_BASELINE_2026-11-20.md), бюджети 10k/40k.
- E: матриця 320dp / 200% / 48dp; виправлено обрізані заголовки налаштувань.
- Логотип перероблено 2026-11-22: прибрано дуги в куті екрана (це значок Google Cast, який Google не дозволяє
  в чужих логотипах); `design/brand/mark.svg` → іконка, заставка, TV-банер. В умовах додано рядок про торговельні
  марки Google Cast/Chromecast/Google TV та інших виробників.
- Назву змінено на **Zorik Player** 2026-11-22: словесна марка ЄС «UA CAST» (EUTM 018773428, UAVIA) покриває
  класи 9 і 38. «ZORIK» у WIPO Global Brand Database у класах 9/38/41/42 не знайдено (попередній пошук, не
  юридичний висновок). `applicationId` і пакети коду — `app.zorik.player`: 0.9.8 ставиться як новий
  застосунок поруч зі старим, дані переносяться резервною копією (старі `.uacast` відновлюються).
  Репозиторій перейменовано на `Dovbnyak28/Zorik-Player` (2026-11-22): старі посилання на GitHub
  переадресовуються, але сторінки Pages переїхали на `dovbnyak28.github.io/Zorik-Player/` без переадресації
  (стара адреса — 404). `legal/` передеплоєно туди 2026-11-22 (хеші в `release-readiness.json`);
  у Play Console вказувати нову адресу політики.
  Секрети підпису `ZORIK_*`: середовище `production` створено 2026-11-22, але секретів у ньому ще немає
  (старих `UACAST_*` у GitHub теж ніколи не було) — `signed-release` до них не збереться.
  Свідомо лишились: сигнатура формату копії `UACASTBK` (сумісність), читання `UACAST_*` з локального
  `~/.gradle/gradle.properties`,
  `CMakeLists.txt`/`ffmpeg_jni.cc`/`prepare-software-decoder.py` (хешовані входи native-збірки).
- Self-updater (GitHub APK) прибрано з усіх збірок разом з `REQUEST_INSTALL_PACKAGES` (2026-11-21).
- Білінг: [Google Play Billing увімкнено в play-збірці](archive/PLAY_BILLING_VERIFICATION_2026-11-21.md),
  `premium_lifetime` = 3,99 EUR (ціна — у Play Console).

## Фінальний аудит

[Фінальний аудит 2026-11-22](archive/FINAL_AUDIT_2026-11-22.md): повне рев'ю коду (7 знахідок виправлено),
тести, безпека, білінг, ІВ, продуктивність і список кроків до публікації.

## Глибокий аудит

[Глибокий аудит 2026-11-24](archive/DEEP_AUDIT_2026-11-24.md): повний інструментальний набір
(224), декодер (15) і R8-збірка на Mi A2, реальне відтворення HLS; список того, що ще треба поправити
(PiP на Android 8–11, падіння тестових серверів, нестабільний `device-budgets`, 429 від Maven у CI).

## Відкриті ризики

Перенесено з розділу «Залишилося»
[звіту етапу 5](archive/CINEMA_V2_STAGE5_SAMSUNG_2026-11-14.md) і доповнено:

- Повний візуальний огляд усіх підрозділів, порожніх і помилкових станів на 320dp і 200% шрифту
  ще не завершено (фаза E покриває перші екрани й стани, не всі).
- Реальні з'єднання Chromecast і DLNA та Android TV з D-pad на фізичному телевізорі не перевірені.
- На Samsung не запускалися два тести, що змінюють системну гучність (на емуляторі етапу 4 пройшли).
- WARM startup, peak heap, frame timing на достатній вибірці, час відкриття великого каталогу й
  пошуку не мають надійного вимірювання (фаза D).
- Одноразовий збій перевірки паузи під час буферизації на Samsung (системне вікно); причинний
  зв'язок не доведений.
- Підписаний реліз з HEAD і оновлення на API 30 не виконані (фаза C);
  оновлення 0.9.3 → 0.9.7 на API 36 пройдено. 0.9.8 має новий ID (`app.zorik.player`) і ставиться поруч зі
  старою версією; перенесення даних з 0.9.x — резервною копією. Перевірено 2026-11-22 на Mi A2: копія з
  debug UA Cast 0.9.7 (`5522ac7`) відновилась у Zorik 0.9.8 — джерело, 2 групи / 3 канали, улюблений канал.
- Версію піднято до 0.9.8 / versionCode 17 (0.9.7 уже опублікована на GitHub 24.09).
- Політика й умови опубліковані на новій адресі Pages 2026-11-22; архів LGPL-джерел декодера для 0.9.8 —
  реліз `decoder-source-2026-11-22`. `signed-release` чекає на записане схвалення продажів (`commerce`).
- Реальна покупка Premium (3,99 €), acknowledge, restore і refund перевіряються лише на тестовому треку Play
  з ліцензованим тестувальником.
- Мережеві тести проксі (`ProxyHttpServerTest`, `ProxyRendererProfileTest`) зрідка падають за
  таймаутом сокета, коли debug/release/play тести йдуть паралельно; ізольовано проходять.

## Наступні кроки

1. Власнику: підписати й завантажити `bundlePlay` на internal testing, пройти чекліст покупок з
   `RELEASING.md`.
2. Ручні перевірки на реальному обладнанні (розділ «Ручні перевірки» плану): Chromecast, DLNA
   (Hisense VIDAA), Android TV / Mi TV, PiP і повороти на бюджетних Xiaomi, встановлення
   підписаного релізу поверх попереднього.
