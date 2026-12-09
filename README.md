# WASM Test (NeoForge 1.20.1)

Мод для **NeoForge 47.1.106** на **Minecraft 1.20.1** (мова Java 17) з вбудованим
тестовим комп'ютером для запуску WebAssembly.

Проєкт зібрано на базі офіційного MDK NeoForge з ModDevGradle Legacy (MDG) —
інструментарієм, який підтримує NeoForge 1.20.1 і реобфускує jar для продакшн-рантайму.

## Вимоги

- JDK 17 для компіляції (Gradle сам завантажить його за допомогою toolchain-резолвера).
- Gradle wrapper уже входить у проєкт (`./gradlew`).

## Основні команди

```bash
./gradlew build          # зібрати мод (jar у build/libs/)
./gradlew runClient      # запустити клієнт з модом
./gradlew runServer      # запустити сервер з модом
./gradlew runData        # згенерувати ресурси/дані
./gradlew runGameTestServer  # запустити gametests
./gradlew --refresh-dependencies  # оновити кеш залежностей
./gradlew clean          # очистити результати збірки
```

## Структура

- `src/main/java/com/example/wasmtest/` — код мода (`WasmTestMod.java`, `Config.java`).
- `src/main/resources/` — ресурси мода.
- `src/main/templates/` — шаблони `mods.toml` та `pack.mcmeta`, які заповнюються з `gradle.properties`.
- `src/generated/resources/` — згенеровані ресурси (data generation).
- `gradle.properties` — версії NeoForge/Minecraft та метадані мода (id, назва, автори, версія).

Готовий для гри jar лежить у `build/libs/` (він реобфускований у SRG), а dev-версія — у `build/devlibs/`.

## Назва та версія

Поточні значення: mod id `wasmtest`, назва `WASM Test`, версія `0.1.0`, пакет `com.example.wasmtest`.
Вони задаються в `gradle.properties` (`mod_id`, `mod_name`, `mod_version`, `mod_group_id`) і
використовуються в `WasmTestMod.java` та ресурсах `assets/wasmtest/`.

## WASM-комп'ютер (тестовий предмет)

У грі: вкладка «Інструменти та утиліти» → предмет **WASM Computer**. Правий клік відкриває екран:

- поле для WAT-коду (можна вставити свій модуль),
- кнопки **Run**, **Sample**, **Clear**,
- область виводу з результатом виконання або текстом помилки.

Рушій: [Chicory](https://github.com/dylibso/chicory) — чистий Java-інтерпретатор WebAssembly без нативних
бібліотек, з підтримкою WASI. Виконання йде у фоновому потоці з таймаутом 5 секунд, щоб гра не зависала.
Код рушія: `src/main/java/com/example/wasmtest/wasm/WasmRunner.java`.

Примітка: у dev-середовищі залежності Chicory підтягуються Gradle. Для розповсюдження зібраного jar
їх потрібно буде запакувати в мод (наприклад, через `jarJar`).

## Документація

- NeoForge: https://docs.neoforged.net/
- ModDevGradle: https://github.com/neoforged/ModDevGradle
