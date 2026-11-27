
package jp.example.ziptopdf

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.min

class MainActivity : ComponentActivity() {

    private val selectedZips = linkedMapOf<Uri, String>()
    private var outputTree: Uri? = null
    private var conversionJob: Job? = null

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var chooseZipsButton: Button
    private lateinit var chooseFolderButton: Button
    private lateinit var convertButton: Button
    private lateinit var cancelButton: Button

    private val zipPicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data = result.data ?: return@registerForActivityResult
                selectedZips.clear()

                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        val uri = clip.getItemAt(i).uri
                        selectedZips[uri] = displayName(uri)
                        try {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            )
                        } catch (_: Exception) {
                        }
                    }
                } else {
                    data.data?.let { uri ->
                        selectedZips[uri] = displayName(uri)
                        try {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
                refreshStatus()
            }
        }

    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val uri = result.data?.data ?: return@registerForActivityResult
                outputTree = uri
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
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
            text = "ZIP内の直下にある画像をファイル名順にPDF化します。"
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

        cancelButton = Button(this).apply {
            text = "変換を中断"
            isEnabled = false
            setOnClickListener {
                cancelButton.isEnabled = false
                status.text = status.text.toString() + "\n\n中断しています..."
                conversionJob?.cancel()
            }
        }

        progress = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            visibility = ProgressBar.GONE
            max = 100
            progress = 0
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
        root.addView(cancelButton, matchWrap())
        root.addView(progress, matchWrap())

        val scroll = ScrollView(this)
        scroll.addView(status)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
    }

    private fun openZipPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        zipPicker.launch(intent)
    }

    private fun openFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        folderPicker.launch(intent)
    }

    private fun startConversion() {
        val tree = outputTree ?: return
        if (selectedZips.isEmpty()) return

        val zipList = selectedZips.entries.map { it.key to it.value }

        setRunningUi(true)
        progress.progress = 0

        conversionJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    convertAll(tree, zipList) { message, percent, indeterminate ->
                        withContext(Dispatchers.Main) {
                            status.text = message
                            progress.isIndeterminate = indeterminate
                            if (!indeterminate) {
                                progress.progress = percent
                            }
                        }
                    }
                }
                status.text = result
                Toast.makeText(
                    this@MainActivity,
                    "変換処理が終了しました",
                    Toast.LENGTH_SHORT
                ).show()

            } catch (_: CancellationException) {
                status.text =
                    "変換を中断しました。\n完成済みPDFは保存されています。\n処理中のZIPは元の場所に残しています。"

            } catch (e: Exception) {
                status.text = "エラーが発生しました。\n${e.message ?: "不明なエラー"}"

            } finally {
                conversionJob = null
                setRunningUi(false)
                refreshStatus()
            }
        }
    }

    private fun setRunningUi(running: Boolean) {
        chooseZipsButton.isEnabled = !running
        chooseFolderButton.isEnabled = !running
        convertButton.isEnabled = !running &&
            selectedZips.isNotEmpty() &&
            outputTree != null
        cancelButton.isEnabled = running
        progress.visibility = if (running) ProgressBar.VISIBLE else ProgressBar.GONE
        if (!running) {
            progress.isIndeterminate = false
        }
    }

    private suspend fun convertAll(
        treeUri: Uri,
        zipList: List<Pair<Uri, String>>,
        onProgress: suspend (String, Int, Boolean) -> Unit
    ): String {
        val parent = DocumentFile.fromTreeUri(this, treeUri)
            ?: return "保存先フォルダを開けませんでした。"

        val outputDir = parent.findFile("ZIP_to_PDF")
            ?.takeIf { it.isDirectory }
            ?: parent.createDirectory("ZIP_to_PDF")
            ?: return "ZIP_to_PDFフォルダを作成できませんでした。"

        val completedDir = parent.findFile("完了")
            ?.takeIf { it.isDirectory }
            ?: parent.createDirectory("完了")
            ?: return "完了フォルダを作成できませんでした。"

        val log = StringBuilder()
        val usedNames = mutableSetOf<String>()
        var success = 0
        var moved = 0

        for ((index, item) in zipList.withIndex()) {
            currentCoroutineContext().ensureActive()

            val uri = item.first
            val zipName = item.second
            val tempIndex = index

            val baseName = zipName
                .substringBeforeLast('.', zipName)
                .ifBlank { "converted_${index + 1}" }

            var pdf: DocumentFile? = null
            val tempDir = File(cacheDir, "zip_pdf_$tempIndex")

            try {
                onProgress(
                    "ZIP：${index + 1} / ${zipList.size} 件\n" +
                        "処理中：$zipName\n\n画像を取り出しています...",
                    0,
                    true
                )

                val imageFiles = extractDirectImages(
                    uri,
                    tempIndex
                ) { fileName, count ->
                    onProgress(
                        "ZIP：${index + 1} / ${zipList.size} 件\n" +
                            "処理中：$zipName\n" +
                            "画像ファイル：$fileName\n" +
                            "画像を確認中：$count 件\n\n" +
                            "PDFを作成する準備をしています...",
                        0,
                        true
                    )
                }

                currentCoroutineContext().ensureActive()

                if (imageFiles.isEmpty()) {
                    log.append("× $zipName：直下に対応画像がありません\n")
                    continue
                }

                val pdfName = uniquePdfName(
                    baseName,
                    usedNames,
                    outputDir
                )

                pdf = outputDir.createFile("application/pdf", pdfName)
                    ?: throw IllegalStateException("PDFファイルを作成できません")

                val pageCount = contentResolver
                    .openOutputStream(pdf.uri, "w")
                    ?.use { out ->
                        createPdf(imageFiles, out) { page, total, fileName ->
                            val percent = if (total == 0) {
                                0
                            } else {
                                page * 100 / total
                            }

                            onProgress(
                                "ZIP：${index + 1} / ${zipList.size} 件\n" +
                                    "処理中：$zipName\n\n" +
                                    "画像ファイル：$fileName\n" +
                                    "ファイル：$page / $total\n" +
                                    "PDFページ：$page / $total\n" +
                                    "進捗：$percent %",
                                percent,
                                false
                            )
                        }
                    } ?: throw IllegalStateException("保存先を開けません")

                currentCoroutineContext().ensureActive()

                if (pageCount == 0) {
                    throw IllegalStateException("有効な画像がありませんでした")
                }

                success++

                onProgress(
                    "ZIP：${index + 1} / ${zipList.size} 件\n" +
                        "PDF作成完了：$pdfName\n" +
                        "ページ数：$pageCount\n\n" +
                        "元ZIPを完了フォルダへ移動しています...",
                    100,
                    false
                )

                val moveResult = copyThenDeleteZip(
                    uri,
                    zipName,
                    completedDir
                )

                if (moveResult) {
                    moved++
                    log.append("✓ $zipName → $pdfName（${pageCount}ページ）／ZIP移動済み\n")
                } else {
                    log.append(
                        "△ $zipName → $pdfName（${pageCount}ページ）／" +
                            "ZIPのコピーまたは元ファイル削除ができませんでした\n"
                    )
                }

            } catch (e: CancellationException) {
                pdf?.delete()
                throw e

            } catch (e: Exception) {
                pdf?.delete()
                log.append("× $zipName：${e.message ?: "変換に失敗しました"}\n")

            } finally {
                tempDir.deleteRecursively()
            }
        }

        return buildString {
            append("処理が終了しました。\n")
            append("PDF作成：$success / ${zipList.size} 件\n")
            append("ZIP移動：$moved / $success 件\n")
            append("保存先：ZIP_to_PDF\n")
            append("ZIP移動先：完了\n\n")
            append(log)
        }
    }

    private suspend fun extractDirectImages(
        uri: Uri,
        index: Int,
        onFile: suspend (String, Int) -> Unit
    ): List<File> {
        val dir = File(cacheDir, "zip_pdf_$index")
        dir.deleteRecursively()
        dir.mkdirs()

        val images = mutableListOf<File>()
        var imageCount = 0

        contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()

                    val entry = zip.nextEntry ?: break

                    if (
                        !entry.isDirectory &&
                        !entry.name.contains('/') &&
                        !entry.name.contains('\\') &&
                        isImage(entry.name)
                    ) {
                        imageCount++

                        val safeName = File(entry.name).name
                        val outFile = File(dir, "${imageCount}_$safeName")

                        FileOutputStream(outFile).use { out ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = zip.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                            }
                        }

                        images.add(outFile)
                        onFile(safeName, imageCount)
                    }

                    zip.closeEntry()
                }
            }
        } ?: throw IllegalStateException("ZIPファイルを読み込めません")

        return images.sortedWith { a, b ->
            naturalCompare(a.name, b.name)
        }
    }

    private fun isImage(name: String): Boolean {
        return name.substringAfterLast('.', "")
            .lowercase(Locale.ROOT) in
            setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    }

    private suspend fun createPdf(
        files: List<File>,
        output: java.io.OutputStream,
        onPage: suspend (Int, Int, String) -> Unit
    ): Int {
        val document = PdfDocument()
        var pageNumber = 0

        try {
            for ((index, file) in files.withIndex()) {
                currentCoroutineContext().ensureActive()

                val bitmap = decodeScaled(file)
                if (bitmap == null) {
                    continue
                }

                try {
                    pageNumber++

                    val pageInfo = PdfDocument.PageInfo.Builder(
                        595,
                        842,
                        pageNumber
                    ).create()

                    val page = document.startPage(pageInfo)
                    val canvas = page.canvas
                    canvas.drawColor(Color.WHITE)

                    val margin = 18f
                    val availableW = 595f - margin * 2
                    val availableH = 842f - margin * 2

                    val scale = min(
                        availableW / bitmap.width,
                        availableH / bitmap.height
                    )

                    val width = bitmap.width * scale
                    val height = bitmap.height * scale
                    val left = (595f - width) / 2f
                    val top = (842f - height) / 2f

                    val paint = Paint(
                        Paint.ANTI_ALIAS_FLAG or
                            Paint.FILTER_BITMAP_FLAG
                    )

                    canvas.drawBitmap(
                        bitmap,
                        null,
                        Rect(
                            left.toInt(),
                            top.toInt(),
                            (left + width).toInt(),
                            (top + height).toInt()
                        ),
                        paint
                    )

                    document.finishPage(page)

                } finally {
                    bitmap.recycle()
                }

                onPage(
                    index + 1,
                    files.size,
                    file.name.substringAfter('_', file.name)
                )
            }

            currentCoroutineContext().ensureActive()
            document.writeTo(output)
            return pageNumber

        } finally {
            document.close()
        }
    }

    private fun decodeScaled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }

        BitmapFactory.decodeFile(file.absolutePath, bounds)

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }

        var sample = 1
        while (
            bounds.outWidth / sample > 1800 ||
            bounds.outHeight / sample > 2400
        ) {
            sample *= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
        }

        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    private suspend fun copyThenDeleteZip(
        sourceUri: Uri,
        originalName: String,
        completedDir: DocumentFile
    ): Boolean {
        currentCoroutineContext().ensureActive()

        val destinationName = uniqueFileName(
            originalName,
            completedDir
        )

        val destination = completedDir.createFile(
            "application/zip",
            destinationName
        ) ?: return false

        try {
            var copiedBytes = 0L

            val input = contentResolver.openInputStream(sourceUri)
                ?: throw IllegalStateException("元ZIPを開けません")

            val output = contentResolver.openOutputStream(destination.uri, "w")
                ?: throw IllegalStateException("完了フォルダに保存できません")

            input.use { source ->
                output.use { target ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer)
                        if (read < 0) break
                        target.write(buffer, 0, read)
                        copiedBytes += read
                    }
                    target.flush()
                }
            }

            currentCoroutineContext().ensureActive()

            val copiedSize = destination.length()
            if (copiedSize >= 0 && copiedSize != copiedBytes) {
                throw IllegalStateException("ZIPのコピー確認に失敗しました")
            }

            currentCoroutineContext().ensureActive()

            val deleted = try {
                DocumentsContract.deleteDocument(
                    contentResolver,
                    sourceUri
                )
            } catch (_: Exception) {
                try {
                    DocumentFile.fromSingleUri(
                        this,
                        sourceUri
                    )?.delete() ?: false
                } catch (_: Exception) {
                    false
                }
            }

            return deleted

        } catch (e: CancellationException) {
            destination.delete()
            throw e

        } catch (_: Exception) {
            destination.delete()
            return false
        }
    }

    private fun uniqueFileName(
        originalName: String,
        dir: DocumentFile
    ): String {
        val base = originalName.substringBeforeLast(
            '.',
            originalName
        )
        val extension = originalName.substringAfterLast(
            '.',
            ""
        )

        var candidate = originalName
        var number = 2

        while (dir.findFile(candidate)?.exists() == true) {
            candidate = if (extension.isBlank()) {
                "${base}_$number"
            } else {
                "${base}_$number.$extension"
            }
            number++
        }

        return candidate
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

                if (an.length != bn.length) {
                    return an.length.compareTo(bn.length)
                }

                val numberCompare = an.compareTo(bn)
                if (numberCompare != 0) return numberCompare

                i = iEnd
                j = jEnd
            } else {
                val compare = ca.lowercaseChar().compareTo(
                    cb.lowercaseChar()
                )
                if (compare != 0) return compare
                i++
                j++
            }
        }

        return (a.length - i).compareTo(b.length - j)
    }

    private fun uniquePdfName(
        base: String,
        used: MutableSet<String>,
        dir: DocumentFile
    ): String {
        var candidate = "$base.pdf"
        var number = 2

        while (
            candidate.lowercase(Locale.ROOT) in used ||
            dir.findFile(candidate)?.exists() == true
        ) {
            candidate = "${base}_$number.pdf"
            number++
        }

        used.add(candidate.lowercase(Locale.ROOT))
        return candidate
    }

    private fun displayName(uri: Uri): String {
        val cursor = contentResolver.query(
            uri,
            null,
            null,
            null,
            null
        )

        cursor?.use {
            val nameIndex = it.getColumnIndex(
                android.provider.OpenableColumns.DISPLAY_NAME
            )

            if (it.moveToFirst() && nameIndex >= 0) {
                return it.getString(nameIndex) ?: "unknown.zip"
            }
        }

        return "unknown.zip"
    }

    private fun refreshStatus() {
        val folder = if (outputTree == null) "未選択" else "選択済み"

        status.text =
            "選択したZIP：${selectedZips.size}件\n" +
                selectedZips.values.joinToString("\n").ifBlank { "（なし）" } +
                "\n\nPDF保存先：$folder\n" +
                "PDFフォルダ：ZIP_to_PDF\n" +
                "完了ZIPフォルダ：完了"

        convertButton.isEnabled =
            conversionJob == null &&
            selectedZips.isNotEmpty() &&
            outputTree != null
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun matchWrap(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(8)
        }
    }
}
