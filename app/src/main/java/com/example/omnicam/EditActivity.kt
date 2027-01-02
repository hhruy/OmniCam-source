package com.example.omnicam

import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 拍照后编辑：最近一张照片可旋转 90°、水平翻转，并另存为新照片（原图保留）。 */
class EditActivity : AppCompatActivity() {

    private var source: Bitmap? = null
    private var rotation = 0
    private var flipped = false
    private lateinit var preview: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        preview = findViewById(R.id.editPreview)
        findViewById<View>(R.id.btnEditBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRotateLeft).setOnClickListener {
            rotation = (rotation + 270) % 360
            render()
        }
        findViewById<View>(R.id.btnRotateRight).setOnClickListener {
            rotation = (rotation + 90) % 360
            render()
        }
        findViewById<View>(R.id.btnFlip).setOnClickListener {
            flipped = !flipped
            render()
        }
        findViewById<View>(R.id.btnEditSave).setOnClickListener { save() }

        val uri = intent.getStringExtra(EXTRA_URI)?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        if (uri == null) {
            toast(R.string.no_photo_to_share)
            finish()
            return
        }
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                ImageProcessor.decodeBitmapFromUri(this@EditActivity, uri, 2048)
            }
            if (bitmap == null) {
                toast(R.string.image_read_failed)
                finish()
                return@launch
            }
            source = bitmap
            render()
        }
    }

    private fun transform(src: Bitmap): Bitmap {
        val matrix = Matrix()
        if (flipped) matrix.postScale(-1f, 1f)
        if (rotation != 0) matrix.postRotate(rotation.toFloat())
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun render() {
        val src = source ?: return
        try {
            preview.setImageBitmap(transform(src))
        } catch (_: Throwable) {
        }
    }

    private fun save() {
        val src = source ?: return
        val result = transform(src)
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                val name = "EDIT_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
                ImageProcessor.saveBitmapToGallery(this@EditActivity, result, name)
            }
            if (uri != null) toast(R.string.saved_to_gallery) else toast(R.string.save_failed)
        }
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_URI = "extra_uri"
    }
}
