# Ekran Köprüsü

Android telefon ekranını aynı yerel Wi-Fi ağındaki bilgisayarın tarayıcısına yansıtan uygulama.

## Kullanım
1. Telefon ile bilgisayarı aynı güvenilir Wi-Fi ağına bağlayın.
2. Uygulamada görüntü kalitesini seçin, paylaşımı başlatın ve Android ekran yakalama iznini verin.
3. Bilgisayarda gösterilen HTTP adresini açın ve telefondaki oturuma özel PIN'i yazın.
4. Bitirdiğinizde telefondan paylaşımı durdurun.

WebRTC görüntü aktarımı DTLS-SRTP ile şifrelenir. Sinyalleşme HTTP'dir; güvenilmeyen/ortak ağlarda kullanmayın. PIN, ağdaki aktif araya girme saldırılarına karşı TLS yerine geçmez. Mikrofon ve ses aktarılmaz, uzaktan kontrol yoktur. Ekran görüntüsü depolanmaz. Android korumalı içerikleri gizleyebilir.

## Derleme
JDK 17, Android SDK 35 ve Gradle 8.9 ile `gradle :app:assembleDebug`. GitHub Actions derlemesindeki **Ekran-Koprusu** artefaktı APK'yı içerir.

Muhammed Yusuf OLGUN
