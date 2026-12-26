package com.olgun.ekrankoprusu

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var address: TextView
    private lateinit var pin: TextView
    private lateinit var devices: TextView
    private lateinit var action: Button
    private lateinit var approvalPanel: LinearLayout
    private lateinit var approvalText: TextView
    private var requesting = false
    private val handler = Handler(Looper.getMainLooper())
    private val accent = Color.rgb(2, 132, 199)
    private val ink = Color.rgb(30, 41, 59)
    private val faint = Color.rgb(100, 116, 139)
    private val refresh = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requesting = savedInstanceState?.getBoolean("requesting") ?: false
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(248, 250, 252))
            if (Build.VERSION.SDK_INT >= 29) {
                isNavigationBarContrastEnforcedCompat()
            }
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left + dp(16), safe.top + dp(8), safe.right + dp(16), safe.bottom + dp(8))
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft + dp(16), insets.systemWindowInsetTop + dp(8),
                    insets.systemWindowInsetRight + dp(16), insets.systemWindowInsetBottom + dp(8))
            }
            insets
        }
        val title = text("Ekran Köprüsü", 22f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.BLACK, 16)
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(36), 0, dp(14))
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(-1, -2))
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_bridge)
            contentDescription = "Ekran Köprüsü: telefon ve monitör"
        }
        content.addView(icon, LinearLayout.LayoutParams(dp(136), dp(136)).apply { bottomMargin = dp(16) })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 14, Color.rgb(226, 232, 240))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        content.addView(card, LinearLayout.LayoutParams(-1, -2))
        card.addView(text("Bilgisayar bağlantı adresi", 13f, faint).apply { gravity = Gravity.CENTER })
        address = text("Paylaşımı başlatın", 18f, ink, true).apply {
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
            setPadding(0, dp(6), 0, dp(10))
        }
        card.addView(address)
        card.addView(text("Oturum PIN'i • v1.5", 13f, faint).apply { gravity = Gravity.CENTER })
        pin = text("—", 28f, ink, true).apply {
            gravity = Gravity.CENTER
            letterSpacing = .08f
            setTextIsSelectable(true)
        }
        card.addView(pin)
        devices = text("Bağlanan cihaz: 0", 13f, faint).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(9), 0, 0)
        }
        card.addView(devices)

        action = button("Ekran Paylaşımını Başlat", accent, Color.WHITE).apply {
            setOnClickListener {
                if (ShareService.state.running) {
                    startService(Intent(this@MainActivity, ShareService::class.java).setAction(ShareService.ACTION_STOP))
                } else if (!requesting) {
                    startWithAudioPermission()
                }
            }
        }
        content.addView(action, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
        approvalPanel=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            background=rounded(Color.WHITE,12,accent)
            setPadding(dp(12),dp(12),dp(12),dp(12))
            visibility=View.GONE
        }
        approvalText=text("",15f,ink,true).apply{gravity=Gravity.CENTER}
        approvalPanel.addView(approvalText)
        approvalPanel.addView(button("Kodu doğrula ve izin ver",accent,Color.WHITE).apply{
            setOnClickListener{respondToApproval(true)}
        },LinearLayout.LayoutParams(-1,dp(48)))
        approvalPanel.addView(button("Reddet",Color.rgb(185,28,28),Color.WHITE).apply{
            setOnClickListener{respondToApproval(false)}
        },LinearLayout.LayoutParams(-1,dp(48)))
        content.addView(approvalPanel,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
        status = text("", 14f, faint).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(14), dp(4), 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(status, LinearLayout.LayoutParams(-1, -2))
        content.addView(text("Yalnızca güvenilir, özel Wi-Fi ağı kullanın. Ses izni sadece dahili medya sesi içindir.", 12f, faint).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, 0)
        })
        root.addView(text("Muhammed Yusuf OLGUN", 12f, Color.rgb(163, 163, 163)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))
        }, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        root.requestApplyInsets()
        update()
    }

    private fun respondToApproval(allow:Boolean){
        val pending=ShareService.state.approval?:return
        startService(Intent(this,ShareService::class.java).setAction(if(allow)ShareService.ACTION_APPROVE else ShareService.ACTION_REJECT).putExtra("id",pending.id))
    }
    private fun startWithAudioPermission(){
        if(Build.VERSION.SDK_INT>=29 && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requesting=true;update()
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),AUDIO_REQUEST)
        }else requestCapture()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==AUDIO_REQUEST){requesting=false;requestCapture()}
    }

    @Suppress("DEPRECATION")
    private fun requestCapture() {
        if (LocalNetwork.find(this) == null) {
            Toast.makeText(this, "Önce bir Wi-Fi ağına bağlanın.", Toast.LENGTH_LONG).show()
            return
        }
        requesting = true
        update()
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34)
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else manager.createScreenCaptureIntent()
            startActivityForResult(intent, CAPTURE_REQUEST)
        } catch (_: Exception) {
            requesting = false
            Toast.makeText(this, "Ekran paylaşımı izni başlatılamadı.", Toast.LENGTH_LONG).show()
            update()
        }
    }

    @Deprecated("Legacy activity result API is sufficient for MediaProjection")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CAPTURE_REQUEST) return
        requesting = false
        if (resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, ShareService::class.java).apply {
                action = ShareService.ACTION_START
                putExtra(ShareService.EXTRA_PROJECTION, data)
            }
            try {
                startForegroundService(intent)
            } catch (_: Exception) {
                Toast.makeText(this, "Paylaşım hizmeti başlatılamadı.", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, "Ekran paylaşımı izni verilmedi.", Toast.LENGTH_SHORT).show()
        }
        update()
    }

    private fun update() {
        val current = ShareService.state
        val pending=current.approval
        approvalPanel.visibility=if(pending==null)View.GONE else View.VISIBLE
        if(pending!=null)approvalText.text="Bilgisayar: ${pending.address}\nTarayıcıdaki doğrulama kodu ile karşılaştırın: ${pending.code}"

        val displayedAddress = current.url.ifEmpty { "Paylaşımı başlatın" }
        val displayedPin = current.pin.ifEmpty { "—" }
        if (address.text.toString() != displayedAddress) address.text = displayedAddress
        if (pin.text.toString() != displayedPin) pin.text = displayedPin
        devices.text = "Bağlanan cihaz: ${current.viewers}"
        val message = if (current.running) current.message else current.message.ifEmpty {
            if (LocalNetwork.find(this) == null) "Wi-Fi bağlantısı bekleniyor" else "Paylaşım için hazır"
        }
        if (status.text != message) status.text = message
        val newLabel = if (current.running) "Ekran Paylaşımını Durdur" else "Ekran Paylaşımını Başlat"
        if (action.text != newLabel) {
            action.text = newLabel
            action.background = rounded(if (current.running) Color.rgb(185, 28, 28) else accent, 12)
        }
        action.isEnabled = !requesting && !current.stopping
        action.alpha = if (action.isEnabled) 1f else .55f
    }

    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("requesting", requesting)
        super.onSaveInstanceState(outState)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun rounded(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }
    private fun button(label: String, fill: Int, color: Int, border: Int? = null) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 16f
        setTextColor(color); setTypeface(typeface, Typeface.BOLD)
        background = rounded(fill, 12, border)
        stateListAnimator = null
        setPadding(dp(8), 0, dp(8), 0)
    }
    private fun View.isNavigationBarContrastEnforcedCompat() {
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
    companion object { private const val CAPTURE_REQUEST = 100; private const val AUDIO_REQUEST=101 }
}
