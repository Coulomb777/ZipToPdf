package jp.example.ziptopdf

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.Collator
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min

class MainActivity : ComponentActivity() {
    private val selectedZips = linkedMapOf<Uri, String>()
    private var outputTree: Uri? = null
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var chooseZipsButton: Button
    private lateinit var chooseFolderButton: Button
    private lateinit var convertButton: Button

    private val zipPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data ?: return@registerForActivityResult
            selectedZips.clear()
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    val uri = clip.getItemAt(i).uri
                    selectedZips[uri] = displayName(uri)
                    try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                }
            } else {
                data.data?.let { uri ->
                    selectedZips[uri] = displayName(uri)
                    try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                }
            }
            refreshStatus()
        }
    }

    private val folderPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@registerForActivityResult
            outputTree = uri
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: Exception) {}
            refreshStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(Color.rgb(248, 249, 251))
        }
        val title = TextView(this).apply {
            text = "ZIP to PDF"
            textSize = 26f
            setTextColor(Color.rgb(30, 40, 55))
        }
        val desc = TextView(this).apply {
            text = "ZIPを複数選択し、直下の画像をファイル名順にPDF化します。"
            textSize = 14f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(8), 0, dp(18))
        }
        chooseZipsButton = Button(this).apply {
            text = "ZIPファイルを選択"
            setOnClickListener { openZipPicker() }
        }
        chooseFolderButton = Button(this).apply {
            text = "PDF保存先フォルダを選択"
            setOnClickListener { openFolderPicker() }
        }
        convertButton = Button(this).apply {
            text = "PDF変換を開始"
            isEnabled = false
            setOnClickListener { startConversion() }
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = ProgressBar.GONE
            max = 100
        }
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(45, 55, 70))
            setPadding(0, dp(16), 0, 0)
            text = "ZIPファイルと保存先フォルダを選択してください。"
        }
        root.addView(title)
        root.addView(desc)
        root.addView(chooseZipsButton, matchWrap())
        root.addView(chooseFolderButton, matchWrap())
        root.addView(convertButton, matchWrap())
        root.addView(progress, matchWrap())
        val scroll = ScrollView(this)
        scroll.addView(status)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun openZipPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        zipPicker.launch(intent)
    }

    private fun openFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        folderPicker.launch(intent)
    }

    private fun startConversion() {
        val tree = outputTree ?: return
        if (selectedZips.isEmpty()) return
        convertButton.isEnabled = false
        chooseZipsButton.isEnabled = false
        chooseFolderButton.isEnabled = false
        progress.visibility = ProgressBar.VISIBLE
        progress.isIndeterminate = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { convertAll(tree) }
            status.text = result
            progress.visibility = ProgressBar.GONE
            convertButton.isEnabled = true
            chooseZipsButton.isEnabled = true
            chooseFolderButton.isEnabled = true
            Toast.makeText(this@MainActivity, "変換処理が終了しました", Toast.LENGTH_SHORT).show()
        }
    }

    private fun convertAll(treeUri: Uri): String {
        val parent = DocumentFile.fromTreeUri(this, treeUri)
            ?: return "保存先フォルダを開けませんでした。"
        val outputDir = parent.findFile("ZIP_to_PDF")?.takeIf { it.isDirectory }
            ?: parent.createDirectory("ZIP_to_PDF")
            ?: return "専用フォルダ ZIP_to_PDF を作成できませんでした。"

        val log = StringBuilder()
        val usedNames = mutableSetOf<String>()
        var success = 0
        selectedZips.entries.forEachIndexed { index, (uri, zipName) ->
            try {
                val baseName = zipName.substringBeforeLast('.', zipName).ifBlank { "converted_${index + 1}" }
                val pdfName = uniquePdfName(baseName, usedNames, outputDir)
                val imageFiles = extractDirectImages(uri, index)
                if (imageFiles.isEmpty()) {
                    log.append("× $zipName：直下に対応画像がありません\n")
                } else {
                    val pdf = outputDir.createFile("application/pdf", pdfName)
                        ?: throw IllegalStateException("PDFファイルを作成できません")
                    try {
                        contentResolver.openOutputStream(pdf.uri, "w")?.use { out ->
                            createPdf(imageFiles, out)
                        } ?: throw IllegalStateException("保存先を開けません")
                        success++
                        log.append("✓ $zipName → $pdfName（${imageFiles.size}ページ）\n")
                    } catch (e: Exception) {
                        pdf.delete()
                        throw e
                    }
                }
                imageFilesCleanup(index)
            } catch (e: Exception) {
                log.append("× $zipName：${e.message ?: "変換に失敗しました"}\n")
            }
        }
        log.insert(0, "完了：$success / ${selectedZips.size} 件\n保存先：ZIP_to_PDF\n\n")
        return log.toString()
    }

    private fun extractDirectImages(uri: Uri, index: Int): List<File> {
        val dir = File(cacheDir, "zip_pdf_$index")
        dir.deleteRecursively()
        dir.mkdirs()
        val images = mutableListOf<File>()
        contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && !entry.name.contains('/') && !entry.name.contains('\\') && isImage(entry.name)) {
                        val safeName = File(entry.name).name
                        val outFile = File(dir, safeName)
                        FileOutputStream(outFile).use { out -> zip.copyTo(out) }
                        images.add(outFile)
                    }
                    zip.closeEntry()
                }
            }
        } ?: throw IllegalStateException("ZIPファイルを読み込めません")
        return images.sortedWith { a, b -> naturalCompare(a.name, b.name) }
    }

    private fun isImage(name: String): Boolean {
        return name.substringAfterLast('.', "").lowercase(Locale.ROOT) in
            setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    }

    private fun createPdf(files: List<File>, output: java.io.OutputStream) {
        val document = PdfDocument()
        try {
            files.forEachIndexed { index, file ->
                val bitmap = decodeScaled(file) ?: return@forEachIndexed
                val pageInfo = PdfDocument.PageInfo.Builder(595, 842, index + 1).create()
                val page = document.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)
                val margin = 18f
                val availableW = 595f - margin * 2
                val availableH = 842f - margin * 2
                val scale = min(availableW / bitmap.width, availableH / bitmap.height)
                val w = bitmap.width * scale
                val h = bitmap.height * scale
                val left = (595f - w) / 2f
                val top = (842f - h) / 2f
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(bitmap, null, Rect(left.toInt(), top.toInt(), (left + w).toInt(), (top + h).toInt()), paint)
                document.finishPage(page)
                bitmap.recycle()
            }
            document.writeTo(output)
        } finally {
            document.close()
        }
    }

    private fun decodeScaled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 1800 || bounds.outHeight / sample > 2400) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var iEnd = i
                var jEnd = j
                while (iEnd < a.length && a[iEnd].isDigit()) iEnd++
                while (jEnd < b.length && b[jEnd].isDigit()) jEnd++
                val an = a.substring(i, iEnd).trimStart('0').ifEmpty { "0" }
                val bn = b.substring(j, jEnd).trimStart('0').ifEmpty { "0" }
                if (an.length != bn.length) return an.length.compareTo(bn.length)
                val numberCompare = an.compareTo(bn)
                if (numberCompare != 0) return numberCompare
                i = iEnd
                j = jEnd
            } else {
                val compare = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (compare != 0) return compare
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }

    private fun uniquePdfName(base: String, used: MutableSet<String>, dir: DocumentFile): String {
        var candidate = "$base.pdf"
        var n = 2
        while (candidate.lowercase(Locale.ROOT) in used ||
            dir.findFile(candidate)?.exists() == true) {
            candidate = "${base}_$n.pdf"
            n++
        }
        used.add(candidate.lowercase(Locale.ROOT))
        return candidate
    }

    private fun imageFilesCleanup(index: Int) {
        File(cacheDir, "zip_pdf_$index").deleteRecursively()
    }

    private fun displayName(uri: Uri): String {
        val cursor = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (it.moveToFirst() && nameIndex >= 0) return it.getString(nameIndex) ?: "unknown.zip"
        }
        return "unknown.zip"
    }

    private fun refreshStatus() {
        val folder = if (outputTree == null) "未選択" else "選択済み"
        status.text = "選択したZIP：${selectedZips.size}件\n" +
            selectedZips.values.joinToString("\n").ifBlank { "（なし）" } +
            "\n\nPDF保存先：$folder\n専用フォルダ名：ZIP_to_PDF"
        convertButton.isEnabled = selectedZips.isNotEmpty() && outputTree != null
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(8)
    }
}
