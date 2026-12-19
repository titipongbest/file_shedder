# ASH

แอปจัดการไฟล์บน Android ที่อ่านไฟล์ในเครื่อง แล้วเขียนทับหลายรอบก่อนลบ

เปิดครั้งแรกต้องอนุญาตการเข้าถึงไฟล์ทั้งหมด จากนั้นเลือกไฟล์ในดาวน์โหลด รูปภาพ หรือเอกสาร แล้วกดลบถาวร

## ติดตั้ง

ดาวน์โหลด artifact ชื่อ `ASH` จาก workflow [Build APK](https://github.com/titipongbest/file_shedder/actions)

## Build

```bash
npm ci
node scripts/no-external-browser.mjs
npx cap sync android
cd android && ./gradlew assembleRelease
```

ใช้ JDK 21 ไฟล์ `android/ash-upload.jks` เป็นกุญแจสำหรับติดตั้งเอง รหัส `android` เพราะ repo เป็นสาธารณะ
