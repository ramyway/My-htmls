package com.myfiles.launcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.net.URLEncoder

class MainActivity : AppCompatActivity() {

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
        startLocalServer(uri)
        loadFiles()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        findViewById<Button>(R.id.btnPickFolder).setOnClickListener { pickFolder.launch(null) }
        findViewById<Button>(R.id.btnPickEmpty).setOnClickListener { pickFolder.launch(null) }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener { loadFiles() }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
    }

    override fun onResume() {
        super.onResume()
        getSavedTree()?.let { startLocalServer(it) }
        loadFiles()
    }

    private fun getSavedTree(): Uri? =
        prefs.getString("tree_uri", null)?.let { Uri.parse(it) }

    private fun startLocalServer(uri: Uri) {
        val i = Intent(this, LocalServerService::class.java)
            .setAction(LocalServerService.ACTION_START)
            .putExtra(LocalServerService.EXTRA_TREE_URI, uri.toString())
        ContextCompat.startForegroundService(this, i)
    }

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
        } catch (_: Exception) {
            Toast.makeText(this, "تعذرت قراءة المجلد — أعد اختياره", Toast.LENGTH_SHORT).show()
        }

        emptyMsg.text = "لا توجد ملفات HTML في هذا المجلد"
        emptyBox.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun openInChrome(fileName: String) {
        val tree = getSavedTree() ?: return
        startLocalServer(tree)
        val encoded = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        val url = "http://127.0.0.1:${LocalServerService.PORT}/$encoded"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        try {
            packageManager.getPackageInfo("com.android.chrome", 0)
            intent.setPackage("com.android.chrome")
        } catch (_: Exception) {}
        startActivity(intent)
    }

    private fun pickIcon(title: String) = when {
        title.contains("مفكرتي") -> "📒"
        title.contains("اجازات") || title.contains("حضور") -> "📅"
        title.contains("أرض") || title.contains("ارض") -> "🌾"
        else -> "📄"
    }
}
