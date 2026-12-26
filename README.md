# Ekran Köprüsü

Android telefon ekranını aynı yerel Wi-Fi ağındaki bilgisayarın tarayıcısına yansıtan uygulama. Bilgisayara program kurulmaz, harici sunucu veya internet gerekmez.

## Kullanım
1. Telefon ile bilgisayarı aynı güvenilir Wi-Fi ağına bağlayın (misafir ağı veya istemci yalıtımı kullanmayın).
2. Uygulamada 480p, 720p veya 1080p kaliteyi seçin, paylaşımı başlatın ve Android ekran yakalama iznini verin.
3. Bilgisayarın güncel Chrome, Edge veya Firefox tarayıcısında telefonda o oturum için gösterilen yeni HTTP adresini açın (sayfa başlığında v1.2 görünmelidir), telefondaki 8 haneli oturum PIN'ini yazıp **Bağlan** düğmesine basın.
4. Bitirdiğinizde telefondan paylaşımı durdurun. Bildirim üzerinden de durdurabilirsiniz.

## Özellikler ve sınırlar
- Android 8 ve üzeri için tasarlanmıştır; yeni Android sürümlerinde MediaProjection izni ve görünür ön plan hizmeti kullanılır.
- 480p/720p/1080p kalite seçimi, ekran oranına ve cihazın çözünürlüğüne göre en fazla 1920 piksel uzun kenar.
- En fazla üç görüntüleyici, bağlı cihaz sayısı, yön değişikliğine uyum ve tarayıcıda tam ekran.
- Sürüm 1.2, Android MediaProjection ve ImageReader ile doğrudan ekran görüntüsü yakalar; WebRTC bağımlılığı kaldırılmıştır. Görüntüler P-256 ECDH, HKDF-SHA256 ve AES-256-GCM ile şifreli aktarılır. Yerel HTTP sinyalleşmesi kimlik doğrulamalı TLS değildir. Sinyalleşme HTTP'dir; güvenilmeyen/ortak ağlarda kullanmayın. PIN, ağdaki aktif araya girme saldırılarına karşı TLS yerine geçmez.
- PIN tarayıcıda görünür, yalnızca mevcut oturumda geçerlidir, hatalı denemeler sınırlıdır, yerel sunucu Wi-Fi IPv4 adresine bağlanır. Her başlatmada yeni port ve PIN üretilir. STUN/TURN veya bulut hizmeti kullanılmaz.
- Mikrofon ve ses aktarılmaz, uzaktan kontrol yoktur. Ekran görüntüsü depolanmaz. Android korumalı içerikleri gizleyebilir.
- Android ekran paylaşımını veya Wi-Fi bağlantısını sonlandırırsa yeniden izin verilmesi gerekir.

## Derleme
Önce `cd browser && npm install && npm test && npm run build && cd ..` (Node.js 22). JDK 17, Android SDK 35 ve Gradle 8.9 ile `gradle :app:assembleDebug`. GitHub Actions derlemesindeki **Ekran-Koprusu** artefaktı `Ekran-Koprusu.apk` dosyasını içerir. Bu APK test amaçlı debug imzasıyla üretilir.

## Cihaz testi
Gerçek telefonda ve aynı Wi-Fi ağındaki bir bilgisayarda ekran paylaşımı iznini, yanlış/doğru PIN'i, dikey/yatay yönü, kalite seçeneklerini, arka planda paylaşımı, bağlantıyı kesmeyi ve Android sisteminin paylaşımı durdurmasını test edin.

Muhammed Yusuf OLGUN
