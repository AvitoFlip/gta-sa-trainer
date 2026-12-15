# GTA SA Trainer (Android, arm64, v2.11.264)

Работает только с libGame.so, у которой BuildID `560b47107a5a82dbe7d12d8e5acb68e3361c29b4`
(та, что ты загрузил). Для другой сборки оффсеты в `native/trainer.c` надо пересчитать.

## Состав
- `native/trainer.c` — libgtatrainer.so: грузится внутрь игры, ставит хук на `CPlayerPed::ProcessControl`,
  принимает команды на `127.0.0.1:38211`.
- `tools/patch_libgame.py` — добавляет в libGame.so зависимость от libgtatrainer.so.
- `launcher/` — приложение-лаунчер с плавающим меню (Kotlin).
- `libGame_patched.so` — уже пропатченная твоя библиотека.

## Сборка (без ПК, через GitHub)
1. Создай репозиторий на GitHub, залей туда содержимое этой папки (можно с телефона через браузер).
2. Вкладка Actions → build → Run workflow.
3. В артефакте `gta-sa-trainer` будут: `libgtatrainer.so` и `GTASATrainer.apk`.

## Установка
1. В APK игры (com.rockstargames.gtasa) в папке `lib/arm64-v8a/`:
   - замени `libGame.so` на `libGame_patched.so` (переименуй обратно в `libGame.so`);
   - добавь `libgtatrainer.so`.
   (MT Manager / APK Editor, затем подпись и установка, оригинал игры предварительно удали;
   кэш/OBB лежит отдельно в Android/obb/com.rockstargames.gtasa.)
2. Поставь `GTASATrainer.apk`, дай разрешение «поверх других окон», жми «Запустить GTA SA + меню».
3. Кнопка GTA на экране открывает меню. Статус сверху должен стать «подключено ✓» через ~5–10 сек после старта игры.

## Команды протокола (для отладки)
`ping`, `god 0/1`, `fly 0/1`, `noclip 0/1`, `speed 0.1..6`, `hold <маска 1=вп 2=наз 4=вверх 8=вниз>`,
`money <N>`, `heal`, `veh <400..611>`.

## Важно
Не тестировалось на устройстве: оффсеты проверены только дизассемблированием. Логи: `adb logcat -s GTATrainer`.
Только для одиночной игры.
