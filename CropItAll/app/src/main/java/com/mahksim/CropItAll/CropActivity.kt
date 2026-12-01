package com.mahksim.CropItAll

import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import com.mahksim.CropItAll.data.FileItem
import com.mahksim.CropItAll.data.RepositoryProvider
import com.mahksim.CropItAll.ui.crop.CropOverlayView
import com.mahksim.CropItAll.ui.crop.ImagePagerAdapter
import com.mahksim.CropItAll.util.BitmapUtils
import com.mahksim.CropItAll.util.FileUtils
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CropActivity : AppCompatActivity() {

    private lateinit var viewPager: ViewPager2
    private lateinit var cropOverlay: CropOverlayView
    private lateinit var adapter: ImagePagerAdapter
    private var webinarName: String = ""
    private var currentBitmapRect: android.graphics.Rect? = null
    private var isRestored = false
    private var isProcessing = false
    private lateinit var filesList: MutableList<FileItem>

    // === ПЕРЕМЕННЫЕ ДЛЯ ОБЩЕЙ СТАТИСТИКИ СЕССИИ ===
    private var sessionCroppedCount = 0
    private var sessionOrigSize = 0L
    private var sessionCropSize = 0L
    private var initialFilesCount = 0 // Сколько файлов было в начале

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_crop)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        webinarName = intent.getStringExtra("webinarName") ?: "Вебинар"
        filesList = RepositoryProvider.fileRepository.cachedFiles.toMutableList()
        initialFilesCount = filesList.size

        if (filesList.isEmpty()) {
            finish()
            return
        }

        viewPager = findViewById(R.id.viewPager)
        cropOverlay = findViewById(R.id.cropOverlay)

        val firstUri = filesList[0].uri
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            contentResolver.openInputStream(firstUri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
            cropOverlay.setBitmapSize(options.outWidth, options.outHeight)
        } catch (e: Exception) {
            android.util.Log.e("CropItAll", "Failed to get bitmap size", e)
        }

        cropOverlay.setOnCropRectChangedListener(object : CropOverlayView.OnCropRectChangedListener {
            override fun onCropRectChanged(viewRect: android.graphics.RectF, bitmapRect: android.graphics.Rect) {
                currentBitmapRect = bitmapRect
                if (isRestored) {
                    val rectStr = "${viewRect.left},${viewRect.top},${viewRect.right},${viewRect.bottom}"
                    lifecycleScope.launch {
                        RepositoryProvider.settingsRepository.saveCropRect(rectStr)
                    }
                }
            }
        })

        lifecycleScope.launch {
            val savedRectStr = RepositoryProvider.settingsRepository.getCropRect()
            if (savedRectStr != null) {
                val parts = savedRectStr.split(",")
                if (parts.size == 4) {
                    cropOverlay.setInitialRect(
                        parts[0].toFloat(), parts[1].toFloat(),
                        parts[2].toFloat(), parts[3].toFloat()
                    )
                    isRestored = true
                }
            }
            if (!isRestored) {
                cropOverlay.calculateDefaultRect()
                isRestored = true
            }
        }

        adapter = ImagePagerAdapter(
            context = this,
            files = filesList,
            scope = lifecycleScope,
            onFirstImageLoaded = { findViewById<View>(R.id.progressBar).visibility = View.GONE },
            onImageLoadError = {
                findViewById<View>(R.id.btnCropIt).isEnabled = false
            }
        )
        viewPager.adapter = adapter

        findViewById<View>(R.id.btnCropIt).visibility = View.VISIBLE
        findViewById<View>(R.id.btnCropAll).visibility = View.VISIBLE

        setupNavigation(filesList.size)

        findViewById<View>(R.id.btnDone).setOnClickListener {
            if (isProcessing) return@setOnClickListener
            showExitDialog()
        }

        findViewById<View>(R.id.btnCropIt).setOnClickListener {
            if (isProcessing) return@setOnClickListener
            cropCurrentImage()
        }

        findViewById<View>(R.id.btnCropAll).setOnClickListener {
            if (isProcessing) return@setOnClickListener
            showCropAllDialog()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isProcessing) return@handleOnBackPressed
                showExitDialog()
            }
        })
    }

    private fun cropCurrentImage() {
        val rect = currentBitmapRect ?: return
        val currentPosition = viewPager.currentItem

        if (currentPosition >= filesList.size) return
        val currentFile = filesList[currentPosition]

        isProcessing = true
        lifecycleScope.launch {
            try {
                val sourceFolderUri = RepositoryProvider.settingsRepository.getSourceFolderUri() ?: return@launch
                val targetFolderUri = RepositoryProvider.fileRepository.createFolder(sourceFolderUri, webinarName) ?: return@launch

                val origSize = RepositoryProvider.fileRepository.getFileSize(currentFile.uri)

                val croppedBitmap = BitmapUtils.cropBitmap(this@CropActivity, currentFile.uri, rect)
                if (croppedBitmap != null) {
                    val nextIndex = FileUtils.getNextFileIndex(this@CropActivity, targetFolderUri)
                    val fileName = String.format(java.util.Locale.US, "%03d.jpg", nextIndex)

                    val savedUri = RepositoryProvider.fileRepository.saveImage(targetFolderUri, fileName, croppedBitmap)
                    croppedBitmap.recycle()

                    if (savedUri != null) {
                        val cropSize = RepositoryProvider.fileRepository.getFileSize(savedUri)

                        // НАКАПЛИВАЕМ СТАТИСТИКУ ПО ОДИНОЧНОЙ ОБРЕЗКЕ
                        sessionCroppedCount++
                        sessionOrigSize += origSize
                        if (cropSize > 0) sessionCropSize += cropSize

                        RepositoryProvider.fileRepository.removeFileFromCache(currentFile.uri)
                        adapter.removeItem(currentPosition)

                        val deleteSources = RepositoryProvider.settingsRepository.getDeleteOriginalMode()
                        if (deleteSources) {
                            RepositoryProvider.fileRepository.deleteFile(currentFile.uri)
                        } else {
                            val binFolder = RepositoryProvider.fileRepository.createFolder(sourceFolderUri, "Корзина")
                            if (binFolder != null) {
                                RepositoryProvider.fileRepository.moveToBin(currentFile.uri, currentFile.name, binFolder)
                            }
                        }

                        Toast.makeText(this@CropActivity, "Сохранено: $fileName", Toast.LENGTH_SHORT).show()

                        if (adapter.itemCount == 0) {
                            Toast.makeText(this@CropActivity, R.string.all_files_processed, Toast.LENGTH_SHORT).show()
                            showReportDialog(deleteSources) // Показываем отчет и сохраняем статистику
                            return@launch
                        }
                    }
                }
            } finally {
                isProcessing = false
            }
        }
    }

    private fun showCropAllDialog() {
        val remainingCount = filesList.size - viewPager.currentItem
        if (remainingCount <= 0) return

        AlertDialog.Builder(this)
            .setTitle(R.string.crop_all_confirm_title)
            .setMessage(getString(R.string.crop_all_confirm_msg, webinarName, remainingCount))
            .setPositiveButton(R.string.yes) { _, _ -> checkDeleteWarningAndProcess() }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun checkDeleteWarningAndProcess() {
        lifecycleScope.launch {
            val deleteSources = RepositoryProvider.settingsRepository.getDeleteOriginalMode()
            if (deleteSources) {
                val dialog = AlertDialog.Builder(this@CropActivity)
                    .setTitle(R.string.delete_warning_title)
                    .setMessage(R.string.delete_warning_msg)
                    .setPositiveButton(R.string.yes) { _, _ -> processAllImages() }
                    .setNegativeButton(R.string.no, null)
                    .create()

                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(Color.RED)
                }
                dialog.show()
            } else {
                processAllImages()
            }
        }
    }

    private fun processAllImages() {
        val startIndex = viewPager.currentItem
        val total = filesList.size - startIndex
        if (total <= 0) return

        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_progress, null)
        val tvProgress = dialogView.findViewById<TextView>(R.id.tvProgressText)
        val pbProgress = dialogView.findViewById<ProgressBar>(R.id.pbProgress)
        pbProgress.max = total

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.processing_title)
            .setView(dialogView)
            .setCancelable(false)
            .create()
        dialog.show()

        isProcessing = true

        lifecycleScope.launch {
            val sourceFolderUri = RepositoryProvider.settingsRepository.getSourceFolderUri()
            val targetFolderUri = sourceFolderUri?.let { RepositoryProvider.fileRepository.createFolder(it, webinarName) }
            val deleteSources = RepositoryProvider.settingsRepository.getDeleteOriginalMode()
            val rect = currentBitmapRect

            if (targetFolderUri == null || rect == null) {
                dialog.dismiss()
                isProcessing = false
                return@launch
            }

            var processedCount = 0
            var batchCroppedCount = 0
            var batchOrigSize = 0L
            var batchCropSize = 0L

            val binFolderUri = if (!deleteSources) {
                sourceFolderUri?.let { RepositoryProvider.fileRepository.createFolder(it, "Корзина") }
            } else null

            val filesToProcess = filesList.subList(startIndex, filesList.size).toList()

            for (file in filesToProcess) {
                tvProgress.text = getString(R.string.processing_x_of_y, processedCount + 1, total)
                pbProgress.progress = processedCount + 1

                val fileOrigSize = RepositoryProvider.fileRepository.getFileSize(file.uri)
                batchOrigSize += fileOrigSize

                val croppedBitmap = BitmapUtils.cropBitmap(this@CropActivity, file.uri, rect)
                if (croppedBitmap != null) {
                    val nextIndex = FileUtils.getNextFileIndex(this@CropActivity, targetFolderUri)
                    val fileName = String.format(java.util.Locale.US, "%03d.jpg", nextIndex)
                    val saved = RepositoryProvider.fileRepository.saveImage(targetFolderUri, fileName, croppedBitmap)
                    croppedBitmap.recycle()

                    if (saved != null) {
                        batchCroppedCount++
                        val actualSize = RepositoryProvider.fileRepository.getFileSize(saved)
                        if (actualSize > 0) batchCropSize += actualSize

                        RepositoryProvider.fileRepository.removeFileFromCache(file.uri)

                        if (deleteSources) {
                            RepositoryProvider.fileRepository.deleteFile(file.uri)
                        } else if (binFolderUri != null) {
                            RepositoryProvider.fileRepository.moveToBin(file.uri, file.name, binFolderUri)
                        }
                    }
                }
                processedCount++
            }

            // ДОБАВЛЯЕМ РЕЗУЛЬТАТЫ МАССОВОЙ ОБРЕЗКИ К ОБЩЕЙ СТАТИСТИКЕ СЕССИИ
            sessionCroppedCount += batchCroppedCount
            sessionOrigSize += batchOrigSize
            sessionCropSize += batchCropSize

            filesList.clear()
            adapter.notifyDataSetChanged()

            dialog.dismiss()
            isProcessing = false
            showReportDialog(deleteSources)
        }
    }

    private fun showReportDialog(deleted: Boolean) {
        // Если ничего не обрезали, отчет не нужен
        if (sessionCroppedCount == 0) {
            finish()
            return
        }

        // Обновляем журнал на главном экране
        val date = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val freed = sessionOrigSize - sessionCropSize
        val skipped = initialFilesCount - sessionCroppedCount
        val summary = "$date | $webinarName\nОбрезано: $sessionCroppedCount   •   Пропущено: $skipped\nСэкономлено: ${formatFileSize(freed)}"

        lifecycleScope.launch {
            RepositoryProvider.settingsRepository.saveLastOperationSummary(summary)
        }

        // Показываем итоговый диалог
        val message = buildString {
            append(getString(R.string.report_cropped, sessionCroppedCount, initialFilesCount))
            append("\n")
            append(getString(R.string.report_skipped, skipped))
            append("\n\n")
            append(getString(R.string.report_sources_size, formatFileSize(sessionOrigSize)))
            append("\n")
            append(getString(R.string.report_cropped_size, formatFileSize(sessionCropSize)))
            append("\n\n")
            if (deleted) {
                append(getString(R.string.report_freed, formatFileSize(freed)))
            } else {
                append(getString(R.string.report_freed_bin, formatFileSize(freed)))
            }
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.report_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun formatFileSize(bytes: Long): String {
        return if (bytes > 1024 * 1024) {
            String.format(Locale.US, "%.1f МБ", bytes / (1024.0 * 1024.0))
        } else {
            String.format(Locale.US, "%.1f КБ", bytes / 1024.0)
        }
    }

    private fun setupNavigation(totalCount: Int) {
        val btnFirst = findViewById<View>(R.id.btnFirst)
        val btnPrev = findViewById<View>(R.id.btnPrev)
        val btnNext = findViewById<View>(R.id.btnNext)
        val btnLast = findViewById<View>(R.id.btnLast)

        btnFirst.setOnClickListener { viewPager.setCurrentItem(0, true) }
        btnPrev.setOnClickListener { if (viewPager.currentItem > 0) viewPager.setCurrentItem(viewPager.currentItem - 1, true) }
        btnNext.setOnClickListener { if (viewPager.currentItem < totalCount - 1) viewPager.setCurrentItem(viewPager.currentItem + 1, true) }
        btnLast.setOnClickListener { viewPager.setCurrentItem(totalCount - 1, true) }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                btnFirst.isEnabled = position > 0
                btnPrev.isEnabled = position > 0
                btnNext.isEnabled = position < filesList.size - 1
                btnLast.isEnabled = position < filesList.size - 1

                findViewById<View>(R.id.btnCropIt).isEnabled = true
            }
        })
    }

    private fun showExitDialog() {
        // Если ничего не обрезали за сессию — просто закрываем окно
        if (sessionCroppedCount == 0) {
            finish()
            return
        }

        lifecycleScope.launch {
            val deleteSources = RepositoryProvider.settingsRepository.getDeleteOriginalMode()

            AlertDialog.Builder(this@CropActivity)
                .setTitle(getString(R.string.exit_crop_title, webinarName))
                .setMessage(R.string.exit_crop_message)
                .setPositiveButton(R.string.exit) { _, _ ->
                    showReportDialog(deleteSources)
                }
                .setNegativeButton(R.string.new_webinar) { _, _ ->
                    showReportDialogBeforeNewWebinar(deleteSources)
                }
                .show()
        }
    }

    private fun showReportDialogBeforeNewWebinar(deleted: Boolean) {
        if (sessionCroppedCount == 0) {
            showNewWebinarDialog()
            return
        }

        val date = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val freed = sessionOrigSize - sessionCropSize
        val skipped = initialFilesCount - sessionCroppedCount
        val summary = "$date | $webinarName\nОбрезано: $sessionCroppedCount   •   Пропущено: $skipped\nСэкономлено: ${formatFileSize(freed)}"

        lifecycleScope.launch {
            RepositoryProvider.settingsRepository.saveLastOperationSummary(summary)
        }

        val message = buildString {
            append(getString(R.string.report_cropped, sessionCroppedCount, initialFilesCount))
            append("\n")
            append(getString(R.string.report_skipped, skipped))
            append("\n\n")
            append(getString(R.string.report_sources_size, formatFileSize(sessionOrigSize)))
            append("\n")
            append(getString(R.string.report_cropped_size, formatFileSize(sessionCropSize)))
            append("\n\n")
            if (deleted) {
                append(getString(R.string.report_freed, formatFileSize(freed)))
            } else {
                append(getString(R.string.report_freed_bin, formatFileSize(freed)))
            }
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.report_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Сбрасываем счетчики перед новым вебинаром
                sessionCroppedCount = 0
                sessionOrigSize = 0L
                sessionCropSize = 0L
                showNewWebinarDialog()
            }
            .setCancelable(false)
            .show()
    }

    private fun showNewWebinarDialog() {
        val input = EditText(this).apply {
            setText(webinarName)
            setSelection(text.length)
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
            hint = getString(R.string.webinar_name_hint)
        }

        val container = FrameLayout(this).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.new_webinar_title)
            .setMessage(R.string.new_webinar_msg)
            .setView(container)
            .setPositiveButton(R.string.start) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isEmpty()) {
                    Toast.makeText(this, R.string.enter_webinar_name, Toast.LENGTH_SHORT).show()
                } else {
                    webinarName = newName
                    lifecycleScope.launch {
                        RepositoryProvider.settingsRepository.saveBaseName(newName)
                    }
                    Toast.makeText(this, "Вебинар изменён на: $newName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.no, null)
            .show()
    }
}