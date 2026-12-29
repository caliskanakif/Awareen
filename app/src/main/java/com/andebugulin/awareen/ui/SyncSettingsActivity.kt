package com.andebugulin.awareen.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.andebugulin.awareen.R
import com.andebugulin.awareen.sync.ServerSync
import com.andebugulin.awareen.sync.ScreenTimeSyncExporter as Sync

/**
 * Connects this device to the user's All in One server, by pasting the sync code or through the
 * website's button (awareenplus://connect), and still offers the older folder sync.
 */
class SyncSettingsActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var code: EditText
    private lateinit var name: EditText
    private var busy = false

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            Sync.setTree(this, uri)
            syncNow()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sync)
        window.navigationBarColor = ContextCompat.getColor(this, R.color.app_background)
        status = findViewById(R.id.syncStatus)
        code = findViewById(R.id.codeInput)
        name = findViewById(R.id.nameInput)
        name.setText(Sync.deviceName(this))

        findViewById<ImageButton>(R.id.backButton).setOnClickListener { finish() }
        findViewById<Button>(R.id.syncNowButton).setOnClickListener { syncNow() }
        findViewById<Button>(R.id.connectButton).setOnClickListener { connectWithCode() }
        findViewById<Button>(R.id.disconnectButton).setOnClickListener { Sync.setServer(this, null); refresh() }
        findViewById<Button>(R.id.chooseFolderButton).setOnClickListener { pickFolder.launch(null) }
        findViewById<Button>(R.id.folderOffButton).setOnClickListener { Sync.setTree(this, null); refresh() }
        refresh()
        if (savedInstanceState == null) openLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openLink(intent)
    }

    override fun onPause() {
        saveName()
        super.onPause()
    }

    private fun saveName() {
        val text = name.text.toString().trim()
        if (text.isNotEmpty() && text != Sync.deviceName(this)) Sync.setDeviceName(this, text)
    }

    private fun refresh() {
        val server = Sync.server(this)
        val folder = Sync.treeUri(this)
        fun show(id: Int, visible: Boolean) { findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE }
        findViewById<TextView>(R.id.serverText).text = if (server != null) "Connected to ${Uri.parse(server.server).host}"
            else "On the website, tap More, then “Connect a device”, and paste the code here."
        show(R.id.codeInput, server == null)
        show(R.id.connectButton, server == null)
        show(R.id.disconnectButton, server != null)
        findViewById<TextView>(R.id.folderText).text = if (folder != null) "Also writes one file per day into the folder you chose, for example in Google Drive."
            else "Writes one file per day into a folder, for example in Google Drive. Not needed with the server."
        show(R.id.folderOffButton, folder != null)
        show(R.id.syncNowButton, server != null || folder != null)
        status.text = if (server != null || folder != null) Sync.status(this) else "This device isn't connected yet."
    }

    // ---------------------------------------------------------------- connecting

    private fun connectWithCode() {
        val connection = ServerSync.parseCode(code.text.toString())
        if (connection == null) {
            status.text = "That isn't a sync code. It starts with https:// and is copied on the website."
            return
        }
        connect { ServerSync.sendOnly(connection) }
    }

    private fun openLink(intent: Intent) {
        val link = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW } ?: return
        val connection = ServerSync.fromLink(link.getQueryParameter("server"), link.getQueryParameter("token"))
        if (connection == null) {
            status.text = "This link doesn't work. Open it again on the website."
            return
        }
        // Any page could open this link, so the user decides, seeing where the data would go.
        AlertDialog.Builder(this, R.style.CustomAlertDialog)
            .setTitle("Connect to your server?")
            .setMessage("Awareen+ will send this device's daily times and app names to ${Uri.parse(connection.server).host}")
            .setPositiveButton("Connect") { _, _ -> connect { connection } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun connect(getConnection: () -> ServerSync.Connection) = inBackground("Connecting…") {
        val connection = getConnection()
        ServerSync.send(connection, emptyList())   // proves server and token before anything is changed
        Sync.setServer(this, connection)
        Sync.exportNow(this)
    }

    private fun syncNow() = inBackground("Syncing…") { Sync.exportNow(this) }

    private fun inBackground(message: String, work: () -> Unit) {
        if (busy) return
        busy = true
        saveName()
        status.text = message
        val buttons = listOf(R.id.connectButton, R.id.syncNowButton, R.id.disconnectButton, R.id.folderOffButton, R.id.chooseFolderButton)
            .map { findViewById<Button>(it) }
        buttons.forEach { it.isEnabled = false }
        Thread {
            val error = try { work(); null } catch (e: Exception) { e.message ?: "That didn't work." }
            runOnUiThread {
                busy = false
                buttons.forEach { it.isEnabled = true }
                if (Sync.server(this) != null) code.text.clear()
                refresh()
                if (error != null) status.text = error
            }
        }.start()
    }
}
