package com.myfiles.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    companion object {
        private const val PORT = 18080
        @Volatile private var treeUri: Uri? = null
        @Volatile private var serverStarted = false
        private val pool = Executors.newCachedThreadPool()

        @Synchronized
        fun ensureServer(appCtx: Context, uri: Uri) {
            treeUri = uri
            if (serverStarted) return
            serverStarted = true
            pool.execute {
                try {
                    val ss = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1")).apply {
                        reuseAddress = true
                    }
                    while (true) {
                        val client = ss.accept()
                        pool.execute { handleClient(appCtx, client) }
                    }
                } catch (_: Exception) {
                    serverStarted = false
                }
            }
        }

        private fun handleClient(ctx: Context, socket: Socket) {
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
                val bytes = if (fileName.isNotEmpty() && !fileName.contains("..")) readDocBytes(ctx, fileName) else null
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

        private fun readDocBytes(ctx: Context, targetName: String): ByteArray? {
            val root = treeUri ?: return null
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                root, DocumentsContract.getTreeDocumentId(root)
            )
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            ctx.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == targetName) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(root, c.getString(0))
                        return ctx.contentResolver.openInputStream(docUri)?.use { it.readBytes() }
                    }
                }
            }
            return null
        }
    }

    private val prefs by lazy { getSharedPreferences("launcher_prefs", MODE_PRIVATE) }
    private val files = mutableListOf<String>()
    private lateinit var adapter: BaseAdapter
    private lateinit var emptyBox: View
    private lateinit var emptyMsg: TextView

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        prefs.edit().putString("tree_uri", uri.toString()).apply()
        ensureServer(applicationContext, uri)
        loadFiles()
    }

        override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)

            emptyBox = findViewById(R.id.emptyBox)
            emptyMsg = findViewById(R.id.emptyMsg)
            val listView = findViewById<ListView>(R.id.listFiles)

            adapter = object : BaseAdapter() {
                override fun getCount() = files.size
                override fun getItem(pos: Int) = files[pos]
                override fun getItemId(pos: Int) = pos.toLong()
                override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                    val v = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false)
                    val name = files[pos]
                    val cleanTitle = name.replace(Regex("\\.html?$", RegexOption.IGNORE_CASE), "")
                    v.findViewById<TextView>(R.id.txtIcon).text = pickIcon(cleanTitle)
                    v.findViewById<TextView>(R.id.txtTitle).text = cleanTitle
                    v.findViewById<TextView>(R.id.txtSub).text = name
                    return v
                }
            }
            listView.adapter = adapter
            listView.setOnItemClickListener { _, _, pos, _ -> openInChrome(files[pos]) }

            findViewById<View>(R.id.btnPickFolder).setOnClickListener { openFolderPicker() }
            findViewById<View>(R.id.btnPickEmpty).setOnClickListener { openFolderPicker() }
            findViewById<View>(R.id.btnRefresh).setOnClickListener { loadFiles() }
        } catch (e: Exception) {
            val tv = TextView(this).apply {
                text = "حدث خطأ:\n${e.stackTraceToString()}"
                setPadding(32, 64, 32, 32)
            }
            setContentView(ScrollView(this).apply { addView(tv) })
        }
    }

    override fun onResume() {
        super.onResume()
        getSavedTree()?.let { ensureServer(applicationContext, it) }
        loadFiles()
    }

    private fun openFolderPicker() {
        try {
            pickFolder.launch(null)
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر فتح منتقي الملفات: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun getSavedTree(): Uri? =
        prefs.getString("tree_uri", null)?.let { Uri.parse(it) }

    private fun loadFiles() {
        files.clear()
        val tree = getSavedTree()
        if (tree == null) {
            emptyMsg.text = "اختر المجلد الذي يحتوي على ملفات HTML\n(مثل Download/MyApps)"
            emptyBox.visibility = View.VISIBLE
            adapter.notifyDataSetChanged()
            return
        }

        try {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree)
            )
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    if (name.endsWith(".html", true) || name.endsWith(".htm", true)) {
                        files.add(name)
                    }
                }
            }
            files.sort()
            emptyMsg.text = "لا توجد ملفات HTML في هذا المجلد"
        } catch (e: Exception) {
            emptyMsg.text = "تعذرت قراءة المجلد — اضغط لاختياره مجدداً"
        }

        emptyBox.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun openInChrome(fileName: String) {
        val tree = getSavedTree() ?: return
        ensureServer(applicationContext, tree)
        val encoded = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        val url = "http://127.0.0.1:$PORT/$encoded"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        try {
            intent.setPackage("com.android.chrome")
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
                Toast.makeText(this, "لا يوجد متصفح متاح لفتح الرابط", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun pickIcon(title: String) = when {
        title.contains("مفكرتي") -> "📒"
        title.contains("اجازات") || title.contains("حضور") -> "📅"
        title.contains("أرض") || title.contains("ارض") -> "🌾"
        else -> "📄"
    }
}
