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

## Документація

- NeoForge: https://docs.neoforged.net/
- NeoGradle: https://github.com/neoforged/NeoGradle
