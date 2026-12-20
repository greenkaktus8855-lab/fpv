# FPV Vision

Камера смартфона в виде аналоговой FPV-камеры: шум, scanlines, горизонтальные полосы,
случайные сбои сигнала, регулировка помех 0–100%, яркость, контраст, фото, фронтальная/задняя камера.

- Kotlin, CameraX, OpenGL ES 2.0 (эффекты считаются в шейдере на GPU)
- minSdk 26 (Android 8.0), targetSdk 35
- Единственное разрешение: `CAMERA` (плюс `WRITE_EXTERNAL_STORAGE` только на Android 8–9 для сохранения фото)
- Нет интернета, рекламы и сторонних SDK
- Фото сохраняются в `Pictures/FPV Vision` (вместе с эффектами, без HUD)

## Сборка APK

### Вариант 1: GitHub Actions (без установки Android Studio)

1. Создайте репозиторий на GitHub и загрузите в него содержимое этой папки.
2. Откройте вкладку **Actions → Build APK → Run workflow** (или просто сделайте push).
3. Когда сборка закончится, скачайте артефакт **FPV-Vision** — внутри файл `FPV-Vision.apk`.

Если запушить тег вида `v1.0`, APK автоматически появится и в разделе **Releases**.

### Вариант 2: Android Studio

1. Откройте папку проекта в Android Studio (Ladybug или новее), дождитесь синхронизации Gradle.
2. **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
3. Готовый файл: `app/build/outputs/apk/release/app-release.apk`.

### Вариант 3: командная строка

```
gradle assembleRelease      # нужен Gradle 8.9+, JDK 17, Android SDK 35
```

Release-APK подписан стандартным debug-ключом, поэтому устанавливается сразу.
Для публикации в Google Play подставьте собственный keystore в `app/build.gradle.kts`.

## Установка на телефон

Скопируйте `FPV-Vision.apk` на телефон, откройте его и разрешите установку из этого источника.
