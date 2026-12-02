# Förstoringsglas för Light Phone III

Förstoringsglas visar kameran i helskärm. Nyp för att zooma. Tryck på den runda knappen för att frysa den skarpaste av de senaste bildrutorna. Dra med ett finger för att panorera i den frysta bilden. Tryck på krysset för att återgå till livebilden. Bilder och bildrutor behandlas i minnet.

## Bygg

Med JDK 17 och Android SDK, kör `./build.sh`. Skriptet hämtar den låsta Light SDK-versionen och kör bygg, enhetstester och lint. APK:n hamnar i `build/light-magnifier.apk` och kan installeras med Light Phone III:s Tool Manager.
