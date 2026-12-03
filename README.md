# Förstoringsglas för Light Phone III

Förstoringsglas visar kameran i helskärm. Nyp för att zooma. Tryck på den runda knappen för att frysa den skarpaste av de senaste bildrutorna. Dra med ett finger för att panorera i den frysta bilden. Tryck på krysset för att återgå till livebilden. Bilder och bildrutor behandlas i minnet.

## Bygg

Med JDK 17 och Android SDK, kör `./build.sh -DlightSdk.abiFilters=arm64-v8a`. Skriptet hämtar den låsta Light SDK-versionen och de kontrollerade PaddleOCR-modellerna, och kör bygg, enhetstester och lint. APK:n hamnar i `build/light-magnifier.apk`. OCR körs lokalt på frysta bilder. Tryck på boken när text har hittats. Kugghjulet öppnar textstorlek.

OCR-versionen är en utvecklarbyggd APK för Light Phone III:s Tool Manager. Det lokala bygget tillåter ONNX Runtime. Lights officiella bygg- och signeringstjänst måste tillåta det beroendet innan den kan bygga samma verktyg.
