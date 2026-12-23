package io.github.tr0st.codedraw

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.intellij.openapi.application.EDT
import io.github.tr0st.codedraw.core.DrawFormat
import java.io.IOException
import java.nio.file.Path

/** Connects drawings to editors and keeps `.draw` files in sync with code files. */
@Service(Service.Level.PROJECT)
class DrawingManager(private val project: Project, scope: CoroutineScope) : Disposable {
    private val models = LinkedHashMap<Document, DrawingModel>()

    /** Code files whose drawings are watched. */
    @Volatile private var watched = emptyList<Path>()

    init {
        val connection = ApplicationManager.getApplication().messageBus.connect(this)
        connection.subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
            override fun beforeDocumentSaving(document: Document) {
                models[document]?.let(::saveModel)
            }

            override fun beforeAllDocumentsSaving() = models.values.toList().forEach(::saveModel)
        })
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                events.forEach(::moveDrawFile)
                if (events.any { it.path.endsWith(".${DrawFormat.EXTENSION}") }) {
                    // Later, when documents of the code files changed by the same refresh are already reloaded.
                    later { models.values.toList().forEach { it.reloadIfChanged() } }
                }
            }
        })
        // An editor is created before it gets a place where the tools can be shown.
        project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun fileOpened(source: FileEditorManager, file: VirtualFile) = updatePanels()
            override fun selectionChanged(event: FileEditorManagerEvent) = updatePanels()
        })
        if (!ApplicationManager.getApplication().isUnitTestMode) scope.launch(Dispatchers.IO) { watch() }
    }

    /** The IDE itself looks for external changes when its window is activated, but an agent may draw while the user is watching. */
    private suspend fun watch() {
        val seen = HashMap<Path, Long>()
        while (true) {
            delay(WATCH_PERIOD_MS)
            val codeFiles = watched
            val drawFiles = codeFiles.associateBy { it.resolveSibling("${it.fileName}.${DrawFormat.EXTENSION}") }
            seen.keys.retainAll(drawFiles.keys)
            val changed = drawFiles.filter { (drawFile, _) ->
                val time = drawFile.toFile().lastModified()
                (seen.put(drawFile, time) ?: time) != time
            }
            // The code goes along, since positions in the drawing refer to its current text.
            if (changed.isNotEmpty()) LocalFileSystem.getInstance().refreshNioFiles(changed.flatMap { listOf(it.value, it.key) }, true, false, null)
        }
    }

    private fun updateWatched() {
        watched = models.values.filter { it.overlays.isNotEmpty() && it.file.isValid }.map { it.file.toNioPath() }
    }

    fun attach(editor: Editor): DrawOverlay? {
        editor.getUserData(OVERLAY)?.let { return it }
        if (editor !is EditorEx || editor.isDisposed || editor.editorKind !in KINDS) return null
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
        if (!file.isInLocalFileSystem || file.extension == DrawFormat.EXTENSION) return null
        val model = models.getOrPut(editor.document) { DrawingModel(project, editor.document, file) }
        val overlay = DrawOverlay(project, editor, model)
        model.overlays.add(overlay)
        updateWatched()
        editor.putUserData(OVERLAY, overlay)
        return overlay
    }

    fun detach(editor: Editor) {
        val overlay = editor.getUserData(OVERLAY) ?: return
        editor.putUserData(OVERLAY, null)
        overlay.dispose()
        val model = overlay.model
        model.overlays.remove(overlay)
        updateWatched()
        if (!FileDocumentManager.getInstance().isDocumentUnsaved(model.document)) later { saveModel(model) }
    }

    private fun saveModel(model: DrawingModel) {
        model.save()
        if (model.overlays.isEmpty() && !model.isDirty && !FileDocumentManager.getInstance().isDocumentUnsaved(model.document)) {
            model.dispose()
            models.remove(model.document, model)
        }
    }

    /** Refactorings and moves in the project tree carry the drawing along. External ones (git) move both files themselves. */
    private fun moveDrawFile(event: VFileEvent) {
        if (event.isFromRefresh) return
        val file = event.file ?: return
        val parent: VirtualFile
        val oldName: String
        when {
            event is VFileMoveEvent -> {
                parent = event.oldParent
                oldName = file.name
            }
            event is VFilePropertyChangeEvent && event.propertyName == VirtualFile.PROP_NAME -> {
                parent = file.parent ?: return
                oldName = event.oldValue as String
            }
            else -> return
        }
        if (file.isDirectory) return
        val drawFile = parent.findChild("$oldName.${DrawFormat.EXTENSION}") ?: return
        later {
            val newParent = file.parent
            val newName = "${file.name}.${DrawFormat.EXTENSION}"
            if (!drawFile.isValid || !file.isValid || newParent == null || newParent.findChild(newName) != null) return@later
            try {
                ApplicationManager.getApplication().runWriteAction {
                    if (drawFile.parent != newParent) drawFile.move(this, newParent)
                    if (drawFile.name != newName) drawFile.rename(this, newName)
                }
                updateWatched()
            } catch (e: IOException) {
                logger<DrawingManager>().warn("Cannot move ${drawFile.path}", e)
                notifyError(project, "Cannot move ${drawFile.name}: ${e.message}")
            }
        }
    }

    private fun later(action: () -> Unit) =
        ApplicationManager.getApplication().invokeLater(action, ModalityState.nonModal(), project.disposed)

    override fun dispose() {
        EditorFactory.getInstance().allEditors.filter { it.project == project }.forEach { editor ->
            editor.getUserData(OVERLAY)?.dispose()
            editor.putUserData(OVERLAY, null)
        }
        models.values.forEach { it.dispose() }
        models.clear()
    }

    companion object {
        /** Not diffs, previews and consoles. */
        private val KINDS = setOf(EditorKind.MAIN_EDITOR, EditorKind.UNTYPED)
        private const val WATCH_PERIOD_MS = 1000L
        val OVERLAY = Key.create<DrawOverlay>("codedraw.overlay")
        fun getInstance(project: Project): DrawingManager = project.service()

        /** In all editors, since settings of the panels are common. */
        fun updatePanels() = EditorFactory.getInstance().allEditors.forEach { it.getUserData(OVERLAY)?.updatePanels() }
    }
}

class DrawEditorListener : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
        val project = event.editor.project ?: return
        if (!project.isDisposed) DrawingManager.getInstance(project).attach(event.editor)
    }

    override fun editorReleased(event: EditorFactoryEvent) {
        if (event.editor.getUserData(DrawingManager.OVERLAY) == null) return
        val project = event.editor.project ?: return
        if (!project.isDisposed) DrawingManager.getInstance(project).detach(event.editor)
    }
}

/** Picks up editors that were open before the plugin was installed. */
class DrawStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) = withContext(Dispatchers.EDT) {
        EditorFactory.getInstance().allEditors.filter { it.project == project }.forEach { DrawingManager.getInstance(project).attach(it)?.updatePanels() }
    }
}

fun notifyError(project: Project, text: String) {
    NotificationGroupManager.getInstance().getNotificationGroup("Code Draw")
        .createNotification(text, NotificationType.ERROR).notify(project)
}
