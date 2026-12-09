package com.visualizerstudio.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.visualizerstudio.app.ui.StudioScreen
import com.visualizerstudio.app.ui.VisualizerStudioTheme

class MainActivity : ComponentActivity() {

    private val vm: StudioViewModel by viewModels()
    private var pendingParticleLayerId: String? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.loadBackgroundImage(it) }
    }

    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.loadBackgroundVideo(it) }
    }

    private val pickAudioLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.loadAudio(it) }
    }

    private val pickLogoLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.loadLogoImage(it) }
    }

    private val pickParticleImgLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = pendingParticleLayerId
        if (uri != null && id != null) vm.loadParticleImage(id, itOr(uri))
    }

    private fun itOr(u: Uri) = u

    private val importJsonLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importProjectJson(it) }
    }

    private val exportJsonLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { vm.exportProjectJson(it) }
    }

    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (Build.VERSION.SDK_INT <= 28 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        setContent {
            VisualizerStudioTheme {
                StudioScreen(
                    vm = vm,
                    onPickImage = { pickImageLauncher.launch(arrayOf("image/*")) },
                    onPickVideo = { pickVideoLauncher.launch(arrayOf("video/*")) },
                    onPickAudio = { pickAudioLauncher.launch(arrayOf("audio/*")) },
                    onPickLogo = { pickLogoLauncher.launch(arrayOf("image/png", "image/svg+xml", "image/*")) },
                    onPickParticleImage = { layerId ->
                        pendingParticleLayerId = layerId
                        pickParticleImgLauncher.launch(arrayOf("image/*"))
                    },
                    onImportJson = { importJsonLauncher.launch(arrayOf("application/json", "text/*")) },
                    onExportJson = { name ->
                        val clean = name.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "proyecto" }
                        exportJsonLauncher.launch("$clean.json")
                    },
                    onOpenVideo = { uri ->
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "video/mp4")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        try { startActivity(intent) } catch (_: Exception) {}
                    },
                )
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // Pausar reproducción si sale de la app (la exportación en ForegroundService sigue corriendo)
        if (!vm.state.value.exportProgress.running && vm.playback.isPlaying) {
            vm.togglePlay()
        }
    }
}
