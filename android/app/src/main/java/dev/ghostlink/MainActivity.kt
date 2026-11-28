package dev.ghostlink

import android.content.Intent
import android.hardware.usb.UsbManager
import android.nfc.NfcAdapter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.ghostlink.ui.GhostLinkApp
import dev.ghostlink.ui.GhostLinkTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private var nfc: NfcAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        nfc = NfcAdapter.getDefaultAdapter(this)
        setContent {
            GhostLinkTheme {
                GhostLinkApp(vm, nfcAvailable = nfc != null)
            }
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // ESP32 plugada com o app fechado: o sistema abre o app já com permissão.
    private fun handleIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) vm.connect()
    }

    override fun onResume() {
        super.onResume()
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
        nfc?.enableReaderMode(this, { tag -> vm.onNfcTag(tag) }, flags, null)
    }

    override fun onPause() {
        super.onPause()
        nfc?.disableReaderMode(this)
    }
}
