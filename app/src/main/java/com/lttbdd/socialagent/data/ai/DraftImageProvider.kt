package com.lttbdd.socialagent.data.ai

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File

/**
 * Cấp URI nội bộ cho ảnh bản nháp trong thư mục riêng của ứng dụng.
 *
 * FileProvider ném [SecurityException] khi đường dẫn sau chuẩn hoá nằm ngoài thư mục gốc (chặn path traversal).
 * Trên JVM Windows (Robolectric), FileProvider so đường dẫn bằng `/` nên URI hợp lệ cũng bị từ chối theo cách này.
 * Vì vậy chỉ dùng đường dự phòng cho đúng dạng `draft_images/<tên file do DraftImageFiles tạo>`. Mọi URI khác
 * (có `..`, có dấu phân cách đã mã hoá, nhiều tầng thư mục...) vẫn bị từ chối bằng chính lỗi gốc.
 */
class DraftImageProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = try {
        super.openFile(uri, mode)
    } catch (rejected: SecurityException) {
        val file = draftImageFile(uri) ?: throw rejected
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = try {
        super.delete(uri, selection, selectionArgs)
    } catch (rejected: SecurityException) {
        val file = draftImageFile(uri) ?: throw rejected
        if (file.delete()) 1 else 0
    }

    /** Chỉ trả file nằm trực tiếp trong thư mục ảnh bản nháp, tên đúng mẫu `File.createTempFile("draft-", ".jpg")`. */
    private fun draftImageFile(uri: Uri): File? {
        val segments = uri.pathSegments
        if (segments.size != 2 || segments[0] != ROOT_NAME || !FILE_NAME.matches(segments[1])) return null
        val filesDir = context?.filesDir ?: return null
        return File(File(filesDir, DIRECTORY), segments[1])
    }

    private companion object {
        /** Trùng `name` và `path` trong `res/xml/draft_image_paths.xml`. */
        const val ROOT_NAME = "draft_images"
        const val DIRECTORY = "draft-images"
        val FILE_NAME = Regex("draft-[0-9]+\\.jpg")
    }
}
