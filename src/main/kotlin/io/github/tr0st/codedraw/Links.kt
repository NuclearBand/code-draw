package io.github.tr0st.codedraw

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.ex.IdeDocumentHistory
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.Link
import io.github.tr0st.codedraw.core.withLinks
import java.awt.datatransfer.StringSelection

/** Places in the project that drawings over [file] refer to. */
class Links(private val project: Project, private val file: VirtualFile) {
    /** Paths are relative to the folder of the file. Those copied from elsewhere may be relative to the project or absolute. */
    fun find(link: Link): VirtualFile? {
        if (link.path.isEmpty()) return file
        val files = LocalFileSystem.getInstance()
        val found = file.parent?.findFileByRelativePath(link.path) ?: files.findFileByPath("${project.basePath}/${link.path}") ?: files.findFileByPath(link.path)
        return found?.takeIf { it.isValid && !it.isDirectory }
    }

    fun linkTo(target: VirtualFile, line: Int): Link {
        if (target == file) return Link("", line)
        val path = target.toNioPath()
        val folder = file.parent.toNioPath()
        return Link((if (path.root == folder.root) folder.relativize(path) else path).toString().replace('\\', '/'), line)
    }

    /** Makes paths relative and remembers the code the links lead to. */
    fun prepare(figure: Figure): Figure = figure.withLinks(
        normalize = { link -> find(link)?.takeIf { link.path.isNotEmpty() }?.let { linkTo(it, link.line) } ?: link },
        lineText = { link -> find(link)?.let(::linesOf)?.getOrNull(link.line - 1) },
    )

    fun follow(figure: Figure, link: Link) {
        val target = find(link) ?: return notifyError(project, "No such file: ${link.path}")
        val line = link.locate(linesOf(target).orEmpty(), figure.linkCode[link])
        CommandProcessor.getInstance().executeCommand(project, {
            // Navigate | Back returns to the drawing.
            IdeDocumentHistory.getInstance(project).includeCurrentCommandAsNavigation()
            OpenFileDescriptor(project, target, line - 1, 0).navigate(true)
        }, "Follow Link", null)
    }

    /** Null for binary files. Mouse events come without a read lock. */
    private fun linesOf(target: VirtualFile): List<String>? = ApplicationManager.getApplication().runReadAction(Computable {
        FileDocumentManager.getInstance().getDocument(target)?.immutableCharSequence?.lines()
    })
}

/** Copies the place of the caret, so that it can be pasted into a drawing over another file. */
class CopyLinkAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    private fun link(e: AnActionEvent): Link? {
        val project = e.project ?: return null
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return null
        val file = FileDocumentManager.getInstance().getFile(editor.document)?.takeIf { it.isInLocalFileSystem } ?: return null
        return Link(file.path.removePrefix("${project.basePath}/"), editor.caretModel.logicalPosition.line + 1)
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = link(e) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        link(e)?.let { CopyPasteManager.getInstance().setContents(StringSelection(it.toString())) }
    }
}
