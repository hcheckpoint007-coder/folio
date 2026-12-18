package studio.folio.desktop

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.Rect
import folio.Store
import java.awt.Component
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.accessibility.*
import javax.swing.*
import javax.swing.text.JTextComponent
import kotlin.test.*
import org.junit.Assume.assumeFalse

class FocusTraversalTest {
    private fun withDesk(block: (Desk,Doc,Doc)->Unit) {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val profile=Files.createTempDirectory("folio-traversal-").toFile()
        val released=CountDownLatch(1)
        try {
            val store=Store(profile)
            val target=Doc(id="source",title="Article",text="Found it")
            val draft=Doc(id="draft",title="Chapter",kind=Kind.DRAFT,
                text="# Head\n\n[Read **the** article](folio://doc/source) and [private](https://example.invalid).")
            try {
                SwingUtilities.invokeAndWait {
                    val desk=Desk(store,listOf(draft,target),Settings()) {}
                    try {
                        desk.frame.setSize(1280,820)
                        desk.open(draft.id)
                        block(desk,draft,target)
                    } finally { desk.close { released.countDown() } }
                }
            } finally { assertTrue(released.await(10,TimeUnit.SECONDS)) }
        } finally { profile.deleteRecursively() }
    }

    // Attach the application's actual content tree to lightweight Swing peers.
    // No visible frame, physical key events, system focus or screen reader required.
    private fun Desk.inspectTree(check: (JComponent)->Unit) {
        val tree=frame.contentPane as JComponent
        frame.contentPane=JPanel()
        tree.isFocusCycleRoot=true
        tree.focusTraversalPolicy=assertIs<WorkspaceTraversal>(frame.focusTraversalPolicy)
        tree.setSize(frame.width,frame.height)
        tree.addNotify()
        try {
            tree.validate()
            assertTrue(tree.isShowing)
            check(tree)
        } finally {
            tree.removeNotify()
            frame.contentPane=tree
        }
    }

    private fun tabCycle(root: JComponent): List<Component> {
        val policy=root.focusTraversalPolicy
        val first=assertNotNull(policy.getFirstComponent(root))
        var current=first
        val path=mutableListOf<Component>()
        do {
            assertTrue(current !in path,"Unexpected cycle at "+current.accessibleContext?.accessibleName)
            path.add(current)
            val next=assertNotNull(policy.getComponentAfter(root,current))
            assertSame(current,policy.getComponentBefore(root,next),"Traversal should be reversible")
            current=next
        } while (current!==first)
        return path
    }

    @Test fun workspaceTabCycleAndPanelShortcutsFollowReadingOrder() = withDesk { desk,_,_ ->
        fun checkLayout(expected: List<String>) {
            desk.inspectTree { tree ->
                val targets=tree.regionTargets(null,false)
                val names=targets.map { it.accessibleContext.accessibleName }
                assertEquals(expected,names)
                assertEquals(targets.reversed(),tree.regionTargets(null,true))
                targets.forEachIndexed { i,t ->
                    assertSame(targets[(i+1)%targets.size],tree.regionTargets(t,false).first())
                    assertSame(targets[Math.floorMod(i-1,targets.size)],tree.regionTargets(t,true).first())
                }
                val cycle=tabCycle(tree)
                println("Panel stops $names, Tab stops "+cycle.size)
                assertTrue(cycle.containsAll(targets))
                for (item in cycle) {
                    if (item is JTextComponent || item is AbstractButton) {
                        assertFalse(item.accessibleContext.accessibleName.isNullOrBlank(),"Unlabelled "+item.javaClass.simpleName)
                    }
                    assertTrue(item.isEnabled && item.isFocusable && item.isShowing)
                }
                assertTrue(cycle.contains(desk.status))
            }
        }
        checkLayout(listOf("New note in Inbox   ⌘N","Toggle library","Write · Edit Markdown","Markdown source","Outline"))
        desk.frame.setSize(620,530)
        desk.rebuild()
        checkLayout(listOf("Toggle library","Write · Edit Markdown","Markdown source"))
        desk.focus=true
        desk.rebuild()
        desk.inspectTree { root ->
            assertEquals(listOf("Exit focus   Esc","Markdown source"),root.regionTargets(null,false).map { it.accessibleContext.accessibleName })
            assertFalse(tabCycle(root).contains(desk.status))
        }
    }

    @Test fun styledReferencesExposeAnInvokableLinkAndExpireWithThePreview() = withDesk { desk,draft,target ->
        val reader=assertNotNull(desk.editor).apply { mode=Mode.READ }.reader
        reader.styledDocument=preview(draft.text,desk.live,18)
        reader.caretPosition=0
        assertTrue(reader.stepReadingTarget(false))
        assertTrue(reader.stepReadingTarget(false))
        assertEquals("Read the article",reader.selectedText)
        val context=reader.accessibleContext
        val text=assertIs<AccessibleHypertext>(context.accessibleText)
        assertEquals(1,text.linkCount)
        val link=assertNotNull(text.getLink(0))
        assertEquals("Read the article",link.getAccessibleActionAnchor(0))
        assertEquals(0,text.getLinkIndex(link.startIndex+6))
        assertEquals(-1,text.getLinkIndex(link.endIndex))
        assertFalse(link.doAccessibleAction(99))
        assertTrue(link.doAccessibleAction(0))
        assertEquals(target.id,desk.current)
        reader.styledDocument=preview("New prose",desk.live,18)
        assertFalse(link.isValid)
        assertFalse(link.doAccessibleAction(0))
        assertEquals(0,text.linkCount)
        assertNull(text.getLink(-1))
        assertTrue(KeyStroke.getKeyStroke("ctrl TAB") in reader.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS))
        assertFalse(KeyStroke.getKeyStroke("TAB") in reader.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS))
    }

    @Test fun splitTraversalIncludesKeyboardDividerAndLoadedPage() = withDesk { desk,draft,_ ->
        val note=Doc(id="sketch",kind=Kind.CANVAS,title="Field sketches",text="Review")
        desk.docs[note.id]=note
        desk.pageCache[note.id]=Display(0,null,note.strokes,null,Design.dark,loadPage(note,0,null),null)
        desk.open(note.id)
        desk.open(draft.id)
        desk.splitId=note.id
        desk.rebuild()
        desk.inspectTree { tree ->
            val path=tabCycle(tree)
            val page=path.filterIsInstance<PageSurface>().single()
            val divider=path.filterIsInstance<JSplitPane>().single()
            assertEquals(AccessibleRole.CANVAS,page.accessibleContext.accessibleRole)
            assertEquals("Document divider",divider.accessibleContext.accessibleName)
            assertTrue(tree.regionTargets(null,false).contains(page))
            val source=assertNotNull(desk.editor).source
            assertTrue(path.indexOf(page)<path.indexOf(source))
            divider.dividerLocation=450
            val key=assertNotNull(divider.inputMap[KeyStroke.getKeyStroke("shift RIGHT")])
            assertNotNull(divider.actionMap[key]).actionPerformed(java.awt.event.ActionEvent(divider,0,"test"))
            assertEquals(474,divider.dividerLocation)
            println("Split view Tab stops "+path.size)
        }
    }

    @Test fun accessiblePageCommandsAndSelectionAnnouncements() = SwingUtilities.invokeAndWait {
        val rect=Rect(.2f,.3f,.6f,.5f)
        val quote=Excerpt(sourceId="source",hash="original",page=0,label="i",rects=listOf(rect),quote="Reference")
        val paper=Doc(id="source",pdfHash="original",pages=2,excerpts=listOf(quote))
        val surface=PageSurface(36)
        var turned=0
        var selection:Rect?=null
        var opened:Rect?=null
        installPageAccess(surface,paper,0,{turned+=it},{},{selection=it},{opened=it})
        val context=surface.accessibleContext
        assertEquals(AccessibleRole.CANVAS,context.accessibleRole)
        val updates=mutableListOf<String>()
        context.addPropertyChangeListener {
            if (it.propertyName==AccessibleContext.ACCESSIBLE_DESCRIPTION_PROPERTY) updates.add(it.newValue.toString())
        }
        val commands=assertNotNull(context.accessibleAction)
        val actions=(0 until commands.accessibleActionCount).map { commands.getAccessibleActionDescription(it) }
        assertFalse("Previous page" in actions)
        assertEquals(actions.size,actions.distinct().size)
        fun run(name:String)=assertTrue(commands.doAccessibleAction(actions.indexOf(name)),name)
        run("Next excerpt")
        assertEquals(rect,selection)
        assertTrue(updates.any { "Reference" in it })
        run("Move region right")
        assertTrue(assertNotNull(selection).left>rect.left)
        run("Region actions")
        assertEquals(selection,opened)
        run("Clear selection")
        assertNull(selection)
        run("Next page")
        assertEquals(1,turned)
        assertFalse(commands.doAccessibleAction(-1))
        surface.isEnabled=false
        assertFalse(commands.doAccessibleAction(0))
        assertContains(readablePage(Doc(text="Typed notes"),0),"Typed notes")
    }
}
