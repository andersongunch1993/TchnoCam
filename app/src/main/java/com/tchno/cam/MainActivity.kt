package com.tchno.cam

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.atan2
import kotlin.math.hypot

class MainActivity : ComponentActivity(), SensorEventListener {

    private val vm: CameraViewModel by viewModels()
    private var granted by mutableStateOf(false)
    private var resumed = false
    private lateinit var sensors: SensorManager
    private lateinit var orientation: OrientationEventListener

    private val handler = Handler(Looper.getMainLooper())
    private var bursting = false
    private var singlePending = false
    private val holdAction = Runnable { bursting = true; vm.burst(true) }
    private val singleAction = Runnable { singlePending = false; vm.shutter() }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermissions()
        if (granted && resumed) vm.resume()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        orientation = object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                val current = vm.state.value.deviceRotation
                // Histéresis: solo cambia al acercarse a la nueva posición
                val distance = minOf((degrees - current + 360) % 360, (current - degrees + 360) % 360)
                if (distance > 60) vm.onDeviceRotation(((degrees + 45) / 90 * 90) % 360)
            }
        }
        refreshPermissions()
        if (!granted) requestPermissions()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Palette.Accent)) {
                if (granted) {
                    Box(Modifier.fillMaxSize()) {
                        CameraScreen(vm)
                        val state by vm.state.collectAsStateWithLifecycle()
                        if (state.galleryOpen) {
                            CompositionLocalProvider(LocalBackdrop provides null) {
                                Gallery(state.captures) { vm.edit { it.copy(galleryOpen = false) } }
                            }
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
                        Button(onClick = { requestPermissions() }) { Mono("Permitir cámara y micrófono") }
                    }
                }
            }
        }
    }

    private fun requestPermissions() =
        permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))

    private fun refreshPermissions() {
        granted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        vm.setAudioAllowed(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refreshPermissions()
        if (granted) vm.resume()
        vm.refreshCaptures()
        if (orientation.canDetectOrientation()) orientation.enable()
        sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(holdAction)
        handler.removeCallbacks(singleAction)
        singlePending = false
        bursting = false
        orientation.disable()
        sensors.unregisterListener(this)
        vm.pause()
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y) = event.values[0] to event.values[1]
        // Con el teléfono casi plano el ángulo no es fiable
        if (hypot(x, y) < 3f) return
        vm.onRoll(Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val volume = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        val state = vm.state.value
        if (!volume || !granted || !state.volumeShutter || state.galleryOpen) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (state.settings.mode != CaptureMode.VIDEO) handler.postDelayed(holdAction, 450)
        } else if (event.action == KeyEvent.ACTION_UP) {
            handler.removeCallbacks(holdAction)
            when {
                bursting -> { bursting = false; vm.burst(false) }
                singlePending -> {
                    handler.removeCallbacks(singleAction)
                    singlePending = false
                    vm.toggleAeLock()
                }
                else -> {
                    singlePending = true
                    handler.postDelayed(singleAction, 260)
                }
            }
        }
        return true
    }
}
