package folio

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GalleryQueryTest {
    @Test fun scopesBeforeLimitAndLazyNavigation() = profiles { home ->
        for (plain in listOf(false, true)) {
            val root = File(home, plain.toString())
            val rare = Doc(id = "rare", project = "Case Study", kind = Kind.DRAFT,
                text = "prefix quartz", tags = listOf("reading-queue"))
            Store(root, plain).use { store ->
                store.save(rare)
                repeat(105) { n ->
                    store.save(Doc(id = "n$n", text = "prefix quartz", pinned = true))
                }
                store.save(rare.copy(id = "archived", tags = listOf("folio-archived")))
                store.save(rare.copy(id = "deleted", deleted = true, title = "Résumé", project = "Gone"))
            }
            Store(root).use { store ->
                val library = store.gallery()
                assertEquals(106, library.entries.size)
                assertFalse(library.hasConflicts)
                assertEquals(listOf("Case Study", "Inbox"), library.projects)
                val filter = GalleryFilter(query = "quar")
                assertEquals(100, store.gallery(filter).entries.size)
                for (scope in listOf(filter.copy(project = "Case Study"), filter.copy(kind = Kind.DRAFT),
                    filter.copy(scope = GalleryScope.READING))) {
                    val entry = store.gallery(scope).entries.single()
                    assertEquals(rare.id, entry.id)
                    assertEquals(7, store.galleryHit(entry)?.offset)
                }
                assertEquals("archived", store.gallery(filter.copy(scope = GalleryScope.ARCHIVE)).entries.single().id)
                assertEquals("deleted", store.gallery(GalleryFilter("résu", GalleryScope.TRASH)).entries.single().id)
                assertTrue(store.gallery(filter.copy(project = "Case")).entries.isEmpty())
                assertTrue(store.gallery(filter.copy(scope = GalleryScope.PINNED)).entries.all { it.pinned })
                assertTrue(store.firstActive()!!.pinned)
            }
        }
    }

    @Test fun currentHeadRequiredAndPrivacyRespected() = profiles { root ->
        Store(root).use { store ->
            val doc = Doc(title = "Beta", project = "Alpha", pages = 2, pageText = listOf("", "unusual"))
            store.save(doc)
            val old = store.gallery().entries.single()
            store.save(doc.copy(title = "Charlie"), doc)
            assertNull(store.galleryHit(old))
            store.save(Doc(title = "Bravo"))
            val ordered = store.gallery(GalleryFilter(alphabetical = true)).entries
            assertEquals(doc.id, ordered.last().id)
            val entry = store.gallery(GalleryFilter("unus")).entries.single()
            store.protectProject(doc.project)
            val hit = requireNotNull(store.galleryHit(entry))
            assertEquals(1, hit.page)
            assertTrue(hit.doc.localOnly)
            assertTrue(hit.snippet.contains("unusual"))
        }
    }
}
