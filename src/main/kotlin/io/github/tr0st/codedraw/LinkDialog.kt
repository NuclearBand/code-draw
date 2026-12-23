package io.github.tr0st.codedraw

import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import io.github.tr0st.codedraw.core.Link
import javax.swing.JComponent

/** Asks for the place in the code that a figure leads to. */
class LinkDialog(private val overlay: DrawOverlay, private val links: Links, link: Link?) : DialogWrapper(overlay.project, false) {
    private val place = TextFieldWithBrowseButton().apply {
        text = link?.toString().orEmpty()
        addActionListener { choose() }
    }

    /** Null if the field is left empty. */
    val link: Link? get() = Link.parse(place.text)

    init {
        title = "Link"
        init()
    }

    override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent("File:line:", place)
        .addTooltip("The path is relative to the folder of this file. Leave it empty to remove the link")
        .panel.apply { preferredSize = JBUI.size(460, preferredSize.height) }

    override fun getPreferredFocusedComponent(): JComponent = place.textField

    private fun choose() {
        val target = FileChooser.chooseFile(
            FileChooserDescriptorFactory.singleFile(), overlay.project, link?.let(links::find) ?: overlay.model.file,
        ) ?: return
        place.text = links.linkTo(target, 1).toString()
        place.textField.requestFocusInWindow()
        // The number of the line is to be typed next.
        place.textField.select(place.text.lastIndexOf(':') + 1, place.text.length)
    }

    override fun doValidate(): ValidationInfo? {
        if (place.text.isBlank()) return null
        val parsed = link ?: return ValidationInfo("Expected file:line, for example ../Order.cs:42", place)
        return if (links.find(parsed) == null) ValidationInfo("No such file: ${parsed.path}", place) else null
    }
}
