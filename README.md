# Kunlik vazifalar — Android ilova va vidjet

Bosh ekranda bugungi vazifalar ro'yxati turadi. Har bir qatorni vidjetning o'zida bosib belgilaysiz (☐ → ☑).
Yarim tunda ro'yxat yangi kunga o'tadi. Payshanba, sport va ingliz tili 3–7 vazifalari faqat o'z kunlarida chiqadi.
Ilovani ochsangiz, istalgan kunni ko'rasiz va oy bo'yicha hisobni (masalan, ro'za 7/18) kuzatasiz.

## APK'ni GitHub'da bepul yig'ish (kompyutersiz ham bo'ladi)

1. github.com saytida akkaunt oching va **New repository** tugmasini bosing (nomi: KunlikVazifalar).
2. **uploading an existing file** havolasini bosing va ZIP ichidagi barcha fayl va papkalarni yuklang
   (`.github` papkasi ham bo'lishi shart), so'ng **Commit changes** tugmasini bosing.
3. **Actions** bo'limiga o'ting. «APK yig'ish» ishi 3–5 daqiqada tugaydi (yashil belgi chiqadi).
4. Ishni oching va pastdagi **Artifacts** qismidan `KunlikVazifalar-apk` faylini yuklab oling.
   Ichidagi `app-debug.apk` faylini telefonga o'rnating.
   Telefon «noma'lum manbalardan o'rnatish»ga ruxsat so'rasa, ruxsat bering.

## Android Studio orqali

Android Studio'da **Open** orqali shu papkani oching, keyin **Build → Build APK(s)** buyrug'ini bering.

## Vidjetni ekranga qo'yish

Ilovani oching va **«Ekranga vidjet qo'shish»** tugmasini bosing.
Yoki bosh ekranni bosib turing, **Vidjetlar** bo'limidan **Kunlik vazifalar** vidjetini tanlang.
Vidjetni chetidan tortib, xohlagan o'lchamga keltiring.

Vazifalarni o'zgartirish kerak bo'lsa, ro'yxat `app/src/main/java/uz/kunlik/vazifalar/Tasks.kt` faylida turadi.
