# ASH

แอปจัดการไฟล์ที่เขียนทับข้อมูลหลายรอบก่อนลบ แพ็กเป็น Android ด้วย Capacitor

## ติดตั้ง

เปิดแท็บ Actions ของ repo แล้วดาวน์โหลด artifact ชื่อ `ASH` จาก workflow **Build APK**

บนเครื่อง: เปิดแอป Files ไปที่ Download แล้วแตะไฟล์ APK อนุญาตติดตั้งจากแหล่งที่ไม่รู้จัก

แอปไม่เปิดเบราว์เซอร์ภายนอก

## Build

```bash
npm ci
node scripts/no-external-browser.mjs
npx cap sync android
cd android && ./gradlew assembleRelease
```

ต้องใช้ JDK 21 ไฟล์ `android/ash-upload.jks` เป็นกุญแจสำหรับติดตั้งเอง รหัสคือ `android` เพราะ repo นี้เป็นสาธารณะ ห้ามใช้กุญแจนี้กับ Play Store
