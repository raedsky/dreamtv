package com.mytv.player.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.mytv.player.R
import com.mytv.player.data.Downloads

/** نافذة شفافة تفتح منتقي المجلدات في أندرويد (فلاش/هارد) وتحفظ المجلد المختار للتنزيل */
class TreePickActivity : Activity() {
    companion object {
        var then: (() -> Unit)? = null
        fun open(act: Activity, after: (() -> Unit)?) {
            then = after
            act.startActivity(Intent(act, TreePickActivity::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        try { startActivityForResult(i, 1) } catch (_: Exception) {
            Toast.makeText(this, R.string.dl_pick_unsupported, Toast.LENGTH_LONG).show()
            then = null; finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        val cb = then; then = null
        if (resultCode == RESULT_OK && uri != null) {
            val ok = runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.isSuccess
            if (ok) {
                Downloads.setTree(this, uri)
                Toast.makeText(this, getString(R.string.dl_location_title) + ": " + Downloads.current(this).label.removePrefix("📁 "), Toast.LENGTH_LONG).show()
                finish(); cb?.invoke(); return
            }
            Toast.makeText(this, R.string.dl_pick_unsupported, Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
