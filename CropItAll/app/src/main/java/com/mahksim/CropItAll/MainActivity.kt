package com.mahksim.CropItAll

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.mahksim.CropItAll.ui.main.MainViewModel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory(applicationContext)
    }

    private var isBinDialogShowing = false
    private var isTrainingCompleted = false

    private val folderPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (e: Exception) { }
                viewModel.onFolderSelected(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }

        // 1. Кнопка выбора исходной папки
        findViewById<View>(R.id.btnSelectFolder).setOnClickListener {
            folderPickerLauncher.launch(null)
        }

        // 2. Подписки на события
        lifecycleScope.launch {
            viewModel.sourceFolderUri.collect { uri ->
                updateUiState()
            }
        }

        lifecycleScope.launch {
            viewModel.navigationToCrop.collect {
                val name = findViewById<EditText>(R.id.etWebinarName).text.toString()
                val intent = Intent(this@MainActivity, CropActivity::class.java)
                intent.putExtra("webinarName", name)
                startActivity(intent)
                viewModel.markTrainingCompleted()
            }
        }

        lifecycleScope.launch {
            viewModel.emptyFolderEvent.collect {
                Toast.makeText(this@MainActivity, R.string.empty_folder, Toast.LENGTH_SHORT).show()
            }
        }

        lifecycleScope.launch {
            viewModel.isScanning.collect { isScanning ->
                findViewById<View>(R.id.progressBar).visibility = if (isScanning) View.VISIBLE else View.GONE
                findViewById<View>(R.id.tvScanning).visibility = if (isScanning) View.VISIBLE else View.GONE
                updateUiState()
            }
        }

        lifecycleScope.launch {
            viewModel.binCount.collect { count ->
                if (count > 0 && !isBinDialogShowing) {
                    showBinCleanupDialog(count)
                }
            }
        }

        // 3. TextWatcher
        findViewById<EditText>(R.id.etWebinarName).addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    updateUiState()
                }
                override fun afterTextChanged(s: Editable?) {}
            }
        )

        // 4. Кнопка РАМКА
        findViewById<View>(R.id.btnFrame).setOnClickListener {
            val name = findViewById<EditText>(R.id.etWebinarName).text.toString()
            viewModel.saveWebinarName(name)
            val deleteSources = findViewById<RadioButton>(R.id.rbDeleteSources).isChecked
            viewModel.saveMode(deleteSources)
            viewModel.scanFolder()
        }

        // 5. Обработчик RadioGroup и предупреждение
        val rgMode = findViewById<RadioGroup>(R.id.rgMode)
        val rbDelete = findViewById<RadioButton>(R.id.rbDeleteSources)
        val rbBin = findViewById<RadioButton>(R.id.rbMoveToBin)
        val tvWarning = findViewById<TextView>(R.id.tvDeleteWarning)

        rgMode.setOnCheckedChangeListener { _, checkedId ->
            // Скрываем клавиатуру и убираем фокус с поля ввода
            val inputMethodManager = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            inputMethodManager.hideSoftInputFromWindow(findViewById<EditText>(R.id.etWebinarName).windowToken, 0)
            findViewById<EditText>(R.id.etWebinarName).clearFocus()

            val deleteSources = checkedId == R.id.rbDeleteSources
            viewModel.saveMode(deleteSources)

            // Показываем предупреждение только при выборе Удаления
            tvWarning.visibility = if (deleteSources) View.VISIBLE else View.GONE
        }

        // 6. Загрузка настроек и первоначальное состояние
        lifecycleScope.launch {
            isTrainingCompleted = viewModel.isTrainingCompleted()

            val savedName = viewModel.loadSavedWebinarName()
            if (savedName.isNotEmpty()) {
                findViewById<EditText>(R.id.etWebinarName).setText(savedName)
            }

            val savedMode = viewModel.loadSavedMode()
            // Восстанавливаем режим. Если сохранено "Удалить" (true) - включаем его и показываем предупреждение
            if (savedMode) {
                rbDelete.isChecked = true
                tvWarning.visibility = View.VISIBLE
            } else {
                rbBin.isChecked = true // По умолчанию Корзина!
                tvWarning.visibility = View.GONE
            }

            // Сокращаем текст, если это не первый запуск
            if (isTrainingCompleted) {
                rbBin.text = getString(R.string.mode_move_to_bin_short)
            }

            updateUiState()
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val summary = viewModel.loadLastOperationSummary()
            val tvInfo2 = findViewById<TextView>(R.id.tvInfo2)
            if (!summary.isNullOrEmpty()) {
                tvInfo2.text = summary
                tvInfo2.visibility = View.VISIBLE
            } else {
                tvInfo2.visibility = View.GONE
            }
        }
    }

    private fun updateUiState() {
        val hasUri = viewModel.sourceFolderUri.value != null
        val hasName = findViewById<EditText>(R.id.etWebinarName).text.isNotEmpty()
        val isScanning = viewModel.isScanning.value

        // Кнопка РАМКА активна только если есть папка и имя
        findViewById<View>(R.id.btnFrame).isEnabled = hasUri && hasName && !isScanning

        val tvInfo1 = findViewById<TextView>(R.id.tvInfo1)
        val tvStep1 = findViewById<TextView>(R.id.tvStep1Number)
        val tvStep2 = findViewById<TextView>(R.id.tvStep2Number)
        val tvStep3 = findViewById<TextView>(R.id.tvStep3Number)

        if (!isTrainingCompleted) {
            // РЕЖИМ ОБУЧЕНИЯ: Показываем подсказки и активные цифры
            tvInfo1.visibility = View.VISIBLE

            when {
                !hasUri -> {
                    tvInfo1.text = getString(R.string.info_step_1)
                    tvStep1.visibility = View.VISIBLE
                    tvStep2.visibility = View.GONE
                    tvStep3.visibility = View.GONE
                }
                !hasName -> {
                    tvInfo1.text = getString(R.string.info_step_2)
                    tvStep1.visibility = View.GONE
                    tvStep2.visibility = View.VISIBLE
                    tvStep3.visibility = View.GONE
                }
                else -> {
                    tvInfo1.text = getString(R.string.info_step_3)
                    tvStep1.visibility = View.GONE
                    tvStep2.visibility = View.GONE
                    tvStep3.visibility = View.VISIBLE
                }
            }
        } else {
            // ОБУЧЕНИЕ ПРОЙДЕНО: Полностью скрываем все подсказки
            tvInfo1.visibility = View.GONE
            tvStep1.visibility = View.GONE
            tvStep2.visibility = View.GONE
            tvStep3.visibility = View.GONE
        }
    }

    private fun showBinCleanupDialog(count: Int) {
        isBinDialogShowing = true
        AlertDialog.Builder(this)
            .setTitle(R.string.bin_cleanup_title)
            .setMessage(resources.getQuantityString(R.plurals.bin_cleanup_msg, count, count))
            .setPositiveButton(R.string.yes) { _, _ ->
                viewModel.clearBin()
                isBinDialogShowing = false
            }
            .setNegativeButton(R.string.no) { _, _ ->
                isBinDialogShowing = false
            }
            .setOnCancelListener {
                isBinDialogShowing = false
            }
            .show()
    }
}