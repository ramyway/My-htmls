package com.myfiles.launcher

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

class LocalServerService : Service() {

    companion object {
        const val PORT = 18080
        const val ACTION_START = "START"
        const val ACTION_STOP = "STOP"
        const val EXTRA_TREE_URI = "tree_uri"
        private const val CHANNEL_ID = "local_html_server"
        private const val NOTIF_ID = 101
    }

    @Volatile private var treeUri: Uri? = null
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServer()
            stopSelf()
            return START_NOT_STICKY
        }

        intent?.getStringExtra(EXTRA_TREE_URI)?.let { treeUri = Uri.parse(it) }
        ensureForeground()
        startServer()
        return START_STICKY
    }

    override fun onDestroy() {
        stopServer()
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun ensureForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "تشغيل الملفات المحلية", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val stopIntent = PendingIntent.getService(
            this, 0, Intent(this, LocalServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle("ملفاتي المحلية جاهزة")
            .setContentText("يعمل على المنفذ $PORT")
            .setContentIntent(openIntent)
            .addAction(0, "إيقاف", stopIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    @Synchronized
    private fun startServer() {
        if (running) return
        running = true
        pool.execute {
            try {
                val ss = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1")).apply {
                    reuseAddress = true
                }
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                running = false
            }
        }
    }

    private fun stopServer() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val reqLine = reader.readLine() ?: return
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            val parts = reqLine.split(" ")
            val rawPath = parts.getOrNull(1)?.substringBefore("?")?.trimStart('/') ?: ""
            val fileName = URLDecoder.decode(rawPath, "UTF-8")

            val bytes = if (fileName.isNotEmpty() && !fileName.contains("..")) readDocBytes(fileName) else null
            val out = s.getOutputStream()

            if (bytes == null) {
                val msg = "File not found".toByteArray()
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(msg)
            } else {
                val mime = if (fileName.endsWith(".json", true)) "application/json; charset=utf-8" else "text/html; charset=utf-8"
                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store, no-cache, must-revalidate\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray())
                if (parts.firstOrNull() != "HEAD") out.write(bytes)
            }
            out.flush()
        }
    }

    private fun readDocBytes(targetName: String): ByteArray? {
        val root = treeUri ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            root, DocumentsContract.getTreeDocumentId(root)
        )
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == targetName) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(root, c.getString(0))
                    return contentResolver.openInputStream(docUri)?.use { it.readBytes() }
                }
            }
        }
        return null
    }
}
