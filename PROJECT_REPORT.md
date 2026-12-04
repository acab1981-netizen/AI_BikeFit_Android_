# AI BikeFit Android — полный отчёт

## Состояние сборки
- `./gradlew clean build`: **BUILD SUCCESSFUL**, все unit-тесты проходят.
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.
- Установка на телефон `10AFCB277N003GM`, пакет `com.bikefit.ai`.
- GitHub: `https://github.com/acab1981-netizen/AI_BikeFit_Android_.git`, ветка `main`.

## Архитектура
Android-приложение `com.bikefit.ai` для анализа велоформы. CameraX/AR + ML Kit Pose, `PoseTrackerEngine` (`ACQUISITION` → `LOCKED` → `LOST`, grace period 400 мс, `MAX_CYCLE_SHIFT_FOR_INIT=4.0f`, `ACQUISITION_CONFIDENCE=0.65f`, `LOCKED_CONFIDENCE=0.45f`, silhouette `0.35..0.95`, `shoulder.y<hip.y<knee.y<ankle.y`, все 6 точек confidence `>=0.65f` в acquisition), `CycleDetector`, `AngleCalculator`, `BikeFitViewModel`, Room DB, `BikeFitAdvisor`, PDF/Voice/WhatIf/Report, Billing, UI Compose.

## Исправления в этой сессии
- Восстановлена кодировка UTF-8 без BOM для русских строк в `.kt`, устранены CP1251-кракозябры (`РљРѕР»РµРЅРѕ`, `РЎРµРґР»Рѕ`, `РћС€РёР±РєР°`, `РќРЎРќРђР”`, `РЎРїРёРЅР°`, `В°`).
- `org.gradle.jvmargs=-Dfile.encoding=UTF-8`, `compileOptions.encoding="UTF-8"`.
- Скелет рисуется только при `TrackedSidePose.isLocked`, без fallback на raw ML Kit.
- 4D: нет `Колено/Спина 0°` при отсутствии человека; углы скрыты без `kneeDeg/spineDeg`.
- `showAngles` подключена в AR; углы считаются `AngleCalculator`, `▲ Max`/`▼ Min` из `CycleDetector.getLiveAngleStats()`.
- Заголовок `AI BikeFit Assistant` `maxLines=1`, `softWrap=false`.
- `PoseAnalyzer.cycleDetector` публичен.

## Полный список файлов проекта
- `.gitignore`
- `app/.gitignore`
- `app/build.gradle.kts`
- `app/src/androidTest/java/ru/ai_bikefit_/ExampleInstrumentedTest.kt`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/bikefit/ai/MainActivity.kt`
- `app/src/main/java/com/bikefit/ai/billing/BillingManager.kt`
- `app/src/main/java/com/bikefit/ai/camera/ArVideoRecorder.kt`
- `app/src/main/java/com/bikefit/ai/camera/PoseAnalyzer.kt`
- `app/src/main/java/com/bikefit/ai/camera/PoseLandmarkExtractor.kt`
- `app/src/main/java/com/bikefit/ai/camera/VideoPoseProcessor.kt`
- `app/src/main/java/com/bikefit/ai/data/db/BikeFitDatabase.kt`
- `app/src/main/java/com/bikefit/ai/data/db/FitSessionDao.kt`
- `app/src/main/java/com/bikefit/ai/data/db/FitSessionEntity.kt`
- `app/src/main/java/com/bikefit/ai/data/db/FitSessionMappers.kt`
- `app/src/main/java/com/bikefit/ai/data/db/ProfileMappers.kt`
- `app/src/main/java/com/bikefit/ai/data/db/RiderProfileDao.kt`
- `app/src/main/java/com/bikefit/ai/data/db/RiderProfileEntity.kt`
- `app/src/main/java/com/bikefit/ai/data/settings/SettingsDataStore.kt`
- `app/src/main/java/com/bikefit/ai/domain/advisor/BikeFitAdvisor.kt`
- `app/src/main/java/com/bikefit/ai/domain/analysis/AnglePose.kt`
- `app/src/main/java/com/bikefit/ai/domain/analysis/CameraAngle.kt`
- `app/src/main/java/com/bikefit/ai/domain/analysis/CycleDetector.kt`
- `app/src/main/java/com/bikefit/ai/domain/analysis/PoseTrackerEngine.kt`
- `app/src/main/java/com/bikefit/ai/domain/analysis/PoseTrackerTypes.kt`
- `app/src/main/java/com/bikefit/ai/domain/math/AngleCalculator.kt`
- `app/src/main/java/com/bikefit/ai/report/ReportExporter.kt`
- `app/src/main/java/com/bikefit/ai/sensor/TiltSensor.kt`
- `app/src/main/java/com/bikefit/ai/ui/Responsive.kt`
- `app/src/main/java/com/bikefit/ai/ui/screens/ArVideoRecordScreen.kt`
- `app/src/main/java/com/bikefit/ai/ui/screens/ExpressStartScreen.kt`
- `app/src/main/java/com/bikefit/ai/ui/screens/HistoryScreen.kt`
- `app/src/main/java/com/bikefit/ai/ui/screens/ModeSelectionScreen.kt`
- `app/src/main/java/com/bikefit/ai/ui/screens/OnboardingScreen.kt`
- `app/src/main/java/com/bikefit/ai/ui/theme/Color.kt`
- `app/src/main/java/com/bikefit/ai/ui/theme/Theme.kt`
- `app/src/main/java/com/bikefit/ai/ui/theme/Type.kt`
- `app/src/main/java/com/bikefit/ai/viewmodel/BikeFitViewModel.kt`
- `app/src/main/java/com/bikefit/ai/voice/VoiceAssistant.kt`
- `app/src/main/keepRules/rules.keep`
- `app/src/main/res/drawable/ic_launcher_background.xml`
- `app/src/main/res/drawable/ic_launcher_foreground.xml`
- `app/src/main/res/mipmap-anydpi/ic_launcher.xml`
- `app/src/main/res/mipmap-anydpi/ic_launcher_round.xml`
- `app/src/main/res/mipmap-hdpi/ic_launcher.webp`
- `app/src/main/res/mipmap-hdpi/ic_launcher_round.webp`
- `app/src/main/res/mipmap-mdpi/ic_launcher.webp`
- `app/src/main/res/mipmap-mdpi/ic_launcher_round.webp`
- `app/src/main/res/mipmap-xhdpi/ic_launcher.webp`
- `app/src/main/res/mipmap-xhdpi/ic_launcher_round.webp`
- `app/src/main/res/mipmap-xxhdpi/ic_launcher.webp`
- `app/src/main/res/mipmap-xxhdpi/ic_launcher_round.webp`
- `app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp`
- `app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.webp`
- `app/src/main/res/values/colors.xml`
- `app/src/main/res/values/strings.xml`
- `app/src/main/res/values/themes.xml`
- `app/src/main/res/xml/backup_rules.xml`
- `app/src/main/res/xml/data_extraction_rules.xml`
- `app/src/main/res/xml/file_paths.xml`
- `app/src/test/java/android/graphics/PointF.java`
- `app/src/test/java/com/bikefit/ai/BikeFitFullTest.kt`
- `app/src/test/java/ru/ai_bikefit_/ExampleUnitTest.kt`
- `build.gradle.kts`
- `gradle.properties`
- `gradle/gradle-daemon-jvm.properties`
- `gradle/libs.versions.toml`
- `gradle/wrapper/gradle-wrapper.jar`
- `gradle/wrapper/gradle-wrapper.properties`
- `gradlew`
- `gradlew.bat`
- `settings.gradle.kts`

## Исключено
- Неотслеживаемые скриншоты `.jpg`, `build/`, `.gradle/`, `.git/`, `.cxx/`, `captures/`, `*.apk` не входят в отчёт/коммит.

