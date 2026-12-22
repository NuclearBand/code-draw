package io.github.tr0st.codedraw

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.BasicUndoableAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import io.github.tr0st.codedraw.core.DrawFormat
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.Relocator
import java.io.IOException

/** Drawings of one code file. Shared by all editors showing it. */
class DrawingModel(private val project: Project, val document: Document, val file: VirtualFile) : DocumentListener {
    private val mutableFigures = ArrayList<LiveFigure>()
    val figures: List<LiveFigure> get() = mutableFigures

    /** Why the `.draw` file could not be read. While it is set, the file is never overwritten. */
    var error: String? = null
        private set
    var isDirty = false
        private set
    val overlays = ArrayList<DrawOverlay>()

    private var tracker = AnchorTracker(mutableFigures)
    private var diskStamp = NO_FILE
    private val lifetime = Disposer.newDisposable("CodeDraw model")

    val drawFileName: String get() = "${file.name}.${DrawFormat.EXTENSION}"
    private val drawFile: VirtualFile? get() = file.parent?.findChild(drawFileName)?.takeIf { it.isValid }

    init {
        document.addDocumentListener(this, lifetime)
        load()
    }

    fun dispose() = Disposer.dispose(lifetime)

    fun find(id: String): LiveFigure? = mutableFigures.firstOrNull { it.id == id }

    /** Replaces the figures as one undoable step. Figures that are not changed must be the same objects. */
    fun update(name: String, target: List<LiveFigure>) {
        val source = figures.toList()
        if (source == target) return
        perform(name, { transfer(source, target) }, { transfer(target, source) })
    }

    /** Touches only the figures that differ, so undo does not lose what was changed in the file from outside. */
    private fun transfer(source: List<LiveFigure>, target: List<LiveFigure>) {
        val common = source.intersect(target.toSet())
        val isReordered = source.filter { it in common } != target.filter { it in common }
        val touched = (source + target).filter { isReordered || it !in common }.map { it.id }.toSet()
        mutableFigures.removeAll { it.id in touched }
        target.forEachIndexed { i, figure -> if (figure.id in touched) mutableFigures.add(minOf(i, mutableFigures.size), figure) }
    }

    private fun perform(name: String, redo: () -> Unit, undo: () -> Unit) {
        val action = object : BasicUndoableAction(document) {
            override fun undo() = apply(undo)
            override fun redo() = apply(redo)
        }
        CommandProcessor.getInstance().executeCommand(project, {
            action.redo()
            UndoManager.getInstance(project).undoableActionPerformed(action)
        }, name, null, document)
    }

    private fun apply(change: () -> Unit) {
        change()
        isDirty = true
        repaint()
        ApplicationManager.getApplication().invokeLater({
            // Positions refer to the text in memory, so with unsaved code the drawing is written together with it.
            if (!FileDocumentManager.getInstance().isDocumentUnsaved(document)) save()
        }, ModalityState.defaultModalityState(), project.disposed)
    }

    fun repaint() = overlays.forEach { it.figuresChanged() }

    override fun beforeDocumentChange(event: DocumentEvent) = tracker.beforeChange(event)

    override fun documentChanged(event: DocumentEvent) {
        if (tracker.afterChange(event)) isDirty = true
        if (figures.isNotEmpty()) repaint()
    }

    /** Called when the `.draw` file might have been changed by someone else. */
    fun reloadIfChanged() {
        if (file.isValid && (drawFile?.modificationStamp ?: NO_FILE) != diskStamp) load()
    }

    private fun load() {
        mutableFigures.clear()
        tracker = AnchorTracker(mutableFigures)
        error = null
        isDirty = false
        val source = drawFile
        diskStamp = source?.modificationStamp ?: NO_FILE
        if (source != null) {
            try {
                val read = DrawFormat.read(String(source.contentsToByteArray(), Charsets.UTF_8))
                Relocator.relocate(read, document.immutableCharSequence.lines()).mapTo(mutableFigures) { LiveFigure.of(document, it) }
            } catch (e: Exception) {
                logger<DrawingModel>().info("Cannot read ${source.path}", e)
                error = e.message ?: e.javaClass.simpleName
            }
        }
        repaint()
    }

    fun save() {
        if (!isDirty || error != null || !file.isValid) return
        val parent = file.parent ?: return
        val existing = drawFile
        if (existing != null && existing.modificationStamp != diskStamp) {
            load()
            return
        }
        try {
            ApplicationManager.getApplication().runWriteAction {
                if (figures.isEmpty()) {
                    existing?.delete(this)
                    diskStamp = NO_FILE
                } else {
                    val target = existing ?: parent.createChildData(this, drawFileName)
                    target.setBinaryContent(DrawFormat.write(currentFigures()).toByteArray(), -1, -1, this)
                    diskStamp = target.modificationStamp
                }
            }
            isDirty = false
        } catch (e: IOException) {
            logger<DrawingModel>().warn("Cannot save drawings of ${file.path}", e)
            notifyError(project, "Cannot save $drawFileName: ${e.message}")
        }
    }

    fun currentFigures(): List<Figure> = Relocator.withCode(figures.map { if (it.data.type == null) it.data else it.toFigure(document) }) { line ->
        if (line > document.lineCount) null
        else document.immutableCharSequence.substring(document.getLineStartOffset(line - 1), document.getLineEndOffset(line - 1))
    }

    private companion object {
        const val NO_FILE = -1L
    }
}
