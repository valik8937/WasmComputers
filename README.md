# Minecraft Mod (NeoForge 1.20.1)

Робоча заготовка мода для **NeoForge 47.1.106** на **Minecraft 1.20.1** (мова Java 17).

Проєкт зібрано на базі офіційного MDK NeoForge, але з NeoGradle 7 — офіційним
інструментарієм для цієї версії Minecraft/NeoForge.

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

- `src/main/java/com/example/examplemod/` — код мода (`ExampleMod.java`, `Config.java`).
- `src/main/resources/` — ресурси мода.
- `src/main/templates/` — шаблони `mods.toml` та `pack.mcmeta`, які заповнюються з `gradle.properties`.
- `src/generated/resources/` — згенеровані ресурси (data generation).
- `gradle.properties` — версії NeoForge/Minecraft та метадані мода (id, назва, автори, версія).

## Перейменування заготовки

Шаблон зараз використовує `examplemod` / `com.example.examplemod`. Щоб почати свій мод,
замініть:

1. `mod_id`, `mod_name`, `mod_group_id` тощо в `gradle.properties`.
2. Пакет і клас у `src/main/java/`.
3. `MODID` у `ExampleMod.java` та `assets/<mod_id>/` у ресурсах.

## WASM-комп'ютер (тестовий предмет)

У грі: вкладка «Інструменти та утиліти» → предмет **WASM Computer**. Правий клік відкриває екран:

- поле для WAT-коду (можна вставити свій модуль),
- кнопки **Run**, **Sample**, **Clear**,
- область виводу з результатом виконання або текстом помилки.

Рушій: [Chicory](https://github.com/dylibso/chicory) — чистий Java-інтерпретатор WebAssembly без нативних
бібліотек, з підтримкою WASI. Виконання йде у фоновому потоці з таймаутом 5 секунд, щоб гра не зависала.
Код рушія: `src/main/java/com/example/examplemod/wasm/WasmRunner.java`.

Примітка: у dev-середовищі залежності Chicory підтягуються Gradle. Для розповсюдження зібраного jar
їх потрібно буде запакувати в мод (наприклад, через `jarJar`).

## Документація

- NeoForge: https://docs.neoforged.net/
- NeoGradle: https://github.com/neoforged/NeoGradle
