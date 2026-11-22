package io.legado.app.ui.qrcode

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.webkit.MimeTypeMap
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.AppContextWrapper
import io.legado.app.lib.permission.Permissions
import io.legado.app.lib.permission.PermissionsCompat
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.utils.QRCodeUtils
import io.legado.app.utils.dpToPx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class QrCodeActivity : AppCompatActivity() {

    @Suppress("DEPRECATION")
    private val storageRoot = Environment.getExternalStorageDirectory()
    private lateinit var directory: File
    private var files: List<File> = emptyList()
    private var page = 0
    private var pageSize = 1
    private var listMessage = R.string.qr_no_images
    private var directoryJob: Job? = null
    private var decodeJob: Job? = null

    private lateinit var rows: LinearLayout
    private lateinit var path: TextView
    private lateinit var parentButton: TextView
    private lateinit var pageNumber: TextView
    private lateinit var previous: TextView
    private lateinit var next: TextView

    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(::decode)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
        directory = savedInstanceState?.getString("directory")?.let(::File)
            ?: File(storageRoot, Environment.DIRECTORY_DOWNLOADS)
        createPicker()
        val initialPage = savedInstanceState?.getInt("page") ?: 0
        val permission = if (Permissions.isManageExternalStorage()) {
            Permissions.MANAGE_EXTERNAL_STORAGE
        } else {
            Permissions.READ_EXTERNAL_STORAGE
        }
        PermissionsCompat.Builder()
            .addPermissions(permission)
            .rationale(R.string.tip_perm_request_storage)
            .onGranted {
                if (!isDestroyed && !isFinishing) {
                    openFolder(if (directory.isDirectory) directory else storageRoot, initialPage)
                }
            }
            .onDenied { showUnavailableFolder() }
            .onError { showUnavailableFolder() }
            .request()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("directory", directory.path)
        outState.putInt("page", page)
        super.onSaveInstanceState(outState)
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun createPicker() {
        val header = LinearLayout(this)
        header.addView(label(R.string.cancel, ::finish))
        header.addView(label(R.string.import_by_qr_code),
            LinearLayout.LayoutParams(0, ROW_HEIGHT.dpToPx(), 1f))

        val galleryIntent = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*")
        if (galleryIntent.resolveActivity(packageManager) != null) {
            header.addView(label(R.string.gallery) {
                try {
                    gallery.launch("image/*")
                } catch (_: ActivityNotFoundException) {
                    toast(R.string.qr_folder_unavailable)
                }
            })
        }

        parentButton = label(R.string.qr_parent_folder) {
            openFolder(directory.parentFile ?: storageRoot)
        }
        path = label()
        val location = LinearLayout(this).apply {
            addView(parentButton)
            addView(path, LinearLayout.LayoutParams(0, ROW_HEIGHT.dpToPx(), 1f))
        }

        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        previous = label(R.string.prev_page) { page--; render() }
        pageNumber = label().apply { gravity = Gravity.CENTER }
        next = label(R.string.next_page) { page++; render() }
        val footer = LinearLayout(this).apply {
            arrayOf(previous, pageNumber, next).forEach {
                addView(it, LinearLayout.LayoutParams(0, ROW_HEIGHT.dpToPx(), 1f))
            }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.today_paper))
            setPadding(12.dpToPx(), 4.dpToPx(), 12.dpToPx(), 4.dpToPx())
            addView(header)
            addView(location)
            addView(rows, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(footer)
        })
        rows.doOnLayout { list ->
            // Adding row views during onLayout can leave them without measured bounds.
            list.post {
                pageSize = (list.height / ROW_HEIGHT.dpToPx()).coerceIn(1, MAX_ROWS)
                render()
            }
        }
    }

    private fun label(textId: Int = 0, onClick: (() -> Unit)? = null): TextView =
        TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-2, ROW_HEIGHT.dpToPx())
            minimumWidth = 44.dpToPx()
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dpToPx(), 0, 8.dpToPx(), 0)
            textSize = 16f
            setTextColor(getColor(R.color.today_ink))
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.MIDDLE
            if (textId != 0) setText(textId)
            if (onClick != null) {
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), getDrawable(R.drawable.today_cell_main_r4)!!)
                    addState(intArrayOf(), ColorDrawable(getColor(R.color.today_paper)))
                }
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }

    private fun openFolder(folder: File, initialPage: Int = 0) {
        directoryJob?.cancel()
        directoryJob = lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) {
                folder.listFiles { file ->
                    file.isDirectory || MimeTypeMap.getSingleton()
                        .getMimeTypeFromExtension(file.extension.lowercase(Locale.ROOT))
                        ?.startsWith("image/") == true
                }?.sortedWith(compareBy<File> { !it.isDirectory }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            }
            directory = folder
            page = initialPage
            files = items.orEmpty()
            listMessage = if (items == null) R.string.qr_folder_unavailable else R.string.qr_no_images
            render()
        }
    }

    private fun showUnavailableFolder() {
        if (!isDestroyed && !isFinishing) {
            listMessage = R.string.qr_folder_unavailable
            render()
        }
    }

    private fun render() {
        val pageCount = ((files.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        page = page.coerceIn(0, pageCount - 1)
        path.text = if (directory == storageRoot) "/" else directory.relativeTo(storageRoot).path
        setActionEnabled(parentButton, directory != storageRoot)
        setActionEnabled(previous, page > 0)
        setActionEnabled(next, page + 1 < pageCount)
        pageNumber.text = "${page + 1} / $pageCount"

        rows.removeAllViews()
        if (files.isEmpty()) {
            rows.addView(label(listMessage))
        } else {
            val offset = page * pageSize
            for (file in files.subList(offset, minOf(offset + pageSize, files.size))) {
                rows.addView(label {
                    if (file.isDirectory) openFolder(file) else decode(Uri.fromFile(file))
                }.apply {
                    text = if (file.isDirectory) "${file.name}/" else file.name
                }, LinearLayout.LayoutParams(-1, ROW_HEIGHT.dpToPx()))
            }
        }
        EinkRefresh.partial(rows)
    }

    private fun setActionEnabled(view: TextView, enabled: Boolean) {
        view.isEnabled = enabled
        view.setTextColor(getColor(if (enabled) R.color.today_ink else R.color.today_ink3))
    }

    private fun decode(uri: Uri) {
        if (decodeJob?.isActive == true) return
        decodeJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { readCode(uri) }.getOrNull()
            }
            if (result != null) {
                setResult(RESULT_OK, Intent().putExtra("result", result))
                finish()
            } else {
                toast(R.string.qr_image_not_recognized)
            }
        }
    }

    private fun readCode(uri: Uri): String? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inSampleSize = 1
        while (options.outWidth.toLong() / options.inSampleSize *
            (options.outHeight / options.inSampleSize) > MAX_PIXELS ||
            maxOf(options.outWidth, options.outHeight) / options.inSampleSize > MAX_EDGE
        ) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        val bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        return try {
            QRCodeUtils.parseCodeResult(bitmap, bitmap.width, bitmap.height)?.text
        } finally {
            bitmap.recycle()
        }
    }

    private fun toast(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val ROW_HEIGHT = 48
        const val MAX_ROWS = 9
        const val MAX_PIXELS = 2_000_000L
        const val MAX_EDGE = 2_400
    }
}
