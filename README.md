# Ekran Köprüsü
Android telefon ekranını uyumlu bilgisayar tarayıcısına, aynı özel Wi-Fi ağı üzerinden aktarır. Bulut veya harici bir sunucu kullanılmaz.

## Kullanım
1. Telefonu ve bilgisayarı aynı güvenilir özel Wi-Fi ağına bağlayın (misafir, işyeri ortak ağı veya açık Wi-Fi kullanmayın).
2. Ekran Paylaşımını Başlat düğmesine basın. Android'in ekran paylaşımı onayı zorunludur. Android 14+ için tüm ekran seçeneği istenir; üreticinin sistem penceresinde seçim ve onay yine gösterilebilir. Android 10+ cihazlarda dahili medya sesi için ilk paylaşımda bir kez ses izni istenir; izin verilmezse görüntüyle devam edilir. Ses izni Android uygulama ayarlarından değiştirilebilir. Her yeni MediaProjection oturumu sistem onayı gerektirir; aktif oturumda yeniden bağlantıda onay gerekmez.
3. Telefonun oturuma özel adresini Chrome/Edge'de açın; 8 haneli PIN'i girin. Bağlan düğmesine basın; doğru PIN mevcut ekran paylaşımı oturumu için bilgisayarı doğrudan yetkilendirir. İkinci telefon onayı yoktur. Tek bilgisayar bağlanabilir.
4. Tarayıcı otomatik sesi engellerse Sesi Aç düğmesine basın. Tarayıcıdan bağlantıyı kesmek Android paylaşım oturumunu sonlandırmaz; aynı adreste ve PIN ile 5 dakika içinde yeniden bağlanabilirsiniz. Eski bağlantı beklenmedik biçimde koparsa yetkisi 15 saniye içinde sona erer. Bilgisayarda Bağlan düğmesi kısa süre boyunca önceki bağlantının kapanmasını bekler. Bitince telefonda paylaşımı durdurun.

## Yayın
- Android MediaCodec yüzey tabanlı H.264 AVC, nominal 30 fps, cihazın desteklediği çözünürlüğe kadar 1080p kısa kenar; gerektiğinde donanım sınırlarına göre çözünürlük düşürülür. Yaklaşık 2–9 Mbps hedef video bit hızı. Desteklenen donanımda 0,5 saniye anahtar kare aralığı ve düşük gecikmeli kodlayıcı ayarı, uyumsuz donanımda aynı çözünürlükte 1 saniye alternatif profil.
- Android 10+ AudioPlaybackCapture, yalnızca izin veren medya ve oyun sesleri, 48 kHz stereo AAC-LC hedef 160 kbps. Mikrofon, telefon konuşmaları, korumalı/izin vermeyen içerikler aktarılmaz.
- FMP4 / MediaSource, ses ve video tek şifreli paket isteğinde, daha kısa ses parçaları ve sınırlı RAM tamponları. Oynatıcı tamponu ve canlı yayın uzaklığını izler, gecikme biriktiğinde yakın güncel anahtar kareden yeniden başlar. Dahili ses geçici olarak durursa görüntü devam eder ve senkronize ses döndüğünde sesli yayına geçilir; dikey/yatay yön değişiminde yeni kodlayıcı ve yayın başlatılır. Ağ, cihaz ve tarayıcıya bağlı gecikme, kesinti veya ses kayması olabilir. Android 8–9 görüntüyle sınırlıdır.
- Ses/video dosyası yazılmaz, uzaktan kontrol, erişilebilirlik hizmeti, kamera, SMS, kişi, konum veya dosya erişimi yoktur.

## Güvenlik sınırları
- Kullanıcı onaylı MediaProjection, özel Wi-Fi IPv4, yalnızca yerel alt ağ; ağ değişince aktarım durur. Uygulamayı son uygulamalardan kapatınca, Android iptal edince veya son doğrulanmış bağlantı etkinliğinden itibaren 5 dakika geçince yayın durur. Başlangıçta da ilk bağlantı için 5 dakika sınırı vardır. Bildirim üzerinden paylaşımı istediğiniz zaman sonlandırın. Yeni Android paylaşım oturumu her zaman yeni sistem onayı gerektirir.
- Tek doğrulanmış seyirci, geçici ECDH P-256/HKDF-SHA256/AES-GCM oturum anahtarı; ağda PIN açık metin gönderilmez. PIN saldırısı sınırlandırılır, şifreli isteklerde tekrar önlenir. Yeniden bağlanırken eski tampon parçaları silinir; her yeni bilgisayar oturumu yeni şifreleme anahtarları kullanır. Başarısız PIN girişleri bekleme süresini uzatmaz. PIN'i bilen kişi ek telefon onayı olmadan bağlanabildiği için PIN'i paylaşmayın; yalnız güvenilir özel ağda kullanın.
- **HTTP üzerinden yüklenen tarayıcı sayfası doğrulanmış HTTPS değildir.** Aktif ağ saldırganı sayfayı değiştirebilir. Bu nedenle yalnızca güvenilir, özel, yönetiminizdeki ağlarda kullanın. Dışarıdan erişim/port yönlendirme açmayın; asla güvenlik uyarılarını yok saymayın. Tam kimlik doğrulamalı TLS için güvenilen bir LAN sertifikası/dağıtımı gerekir.
- Android Play Protect bağımsız inceleme yapar; yayın imzası bir Play Protect onayı değildir. Uyarı durumunda Google'ın resmi uygulama doğrulama itirazını kullanın.

## Derleme ve imza
Node 22, JDK 17, Android SDK 35 ve Gradle 8.9. CI gerçek Chrome'da örnek H.264/AAC oynatımını ve birim testlerini çalıştırır. GitHub Actions, `EKRAN_RELEASE_KEYSTORE_B64` ve `EKRAN_RELEASE_PASSWORD` adlı şifreli repository secrets yapılandırılmışsa aynı özel yayın anahtarıyla imzalar. Anahtar ve parola asla kaynak koduna eklenmez.

Secrets yapılandırılmamışsa ilk iş yalnızca kurulamaz dahili BIN paketini çıkarır; çevrimdışı imzalanmış APK, `apk-release` dalına eklenerek ayrı yayın işinde imza ve SHA-256 kontrolünden geçer. Kullanıcılar **Ekran-Koprusu-KURULABILIR** adlı artefaktı indirip ZIP içindeki imzalı `Ekran-Koprusu.apk` dosyasını kullanmalıdır. `DAHILI-IMZASIZ-KURULAMAZ` artefaktı kurulum için değildir. Aynı özel yayın anahtarı sonraki güncellemelerde korunur.

Muhammed Yusuf OLGUN
