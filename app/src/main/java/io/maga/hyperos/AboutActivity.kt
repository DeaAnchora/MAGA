package io.maga.hyperos

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import io.maga.hyperos.ui.AboutPage
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.ui.showMagaContent

class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = MagaStyle(this)
        val root = ui.column().apply {
            addView(ui.topBar(getString(R.string.about_title), back = ::finish))
            addView(AboutPage(this@AboutActivity, ui).build(), LinearLayout.LayoutParams(-1, 0, 1f))
        }
        showMagaContent(root, ui)
    }
}
