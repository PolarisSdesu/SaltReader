package moe.gbxin.saltreader.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Pure-JVM unit tests for [SmartFolderGrouper] series grouping and folder naming. */
class SmartFolderGrouperTest {
    private fun fakeBook(
        id: String,
        title: String,
        addedAt: Long = 1_000L,
        lastReadAt: Long? = null,
        finished: Boolean = false,
    ): ComicBook = ComicBook(
        id = id,
        title = title,
        kind = BookKind.TEXT,
        treeUri = "content://tree/test",
        documentPath = "$title.epub",
        pageCount = 100,
        sizeBytes = 1024L,
        addedAt = addedAt,
        lastReadAt = lastReadAt,
        currentPage = if (finished) 99 else 0,
        finished = finished,
        reflowable = true,
    )

    @Test
    fun groupsUserEpubCollectionIntoExactFiveSeriesFolders() {
        val rawTitles = listOf(
            " 你好，身為魔女的我，被心上人委託 卷 01",
            " 你好，身為魔女的我，被心上人委託 卷 02",
            " 你好，身為魔女的我，被心上人委託 卷 03",
            " 你好，身為魔女的我，被心上人委託 卷 04",
            " 你好，身為魔女的我，被心上人委託 話 021-025",
            " 你好，身為魔女的我，被心上人委託 話 026-028",
            " 你好，身為魔女的我，被心上人委託 話 029",
            " 冰之城牆 卷 01",
            " 冰之城牆 卷 02",
            " 冰之城牆 卷 03",
            " 冰之城牆 卷 04",
            " 冰之城牆 卷 05",
            " 冰之城牆 卷 06",
            " 冰之城牆 話 091-095",
            " 冰之城牆 話 096-099",
            " 冰之城牆 話 100-105",
            " 冰之城牆 話 106-110",
            " 冰之城牆 話 111-114",
            " 冰之城牆 話 115-118 + 加筆",
            " 對我垂涎欲滴的非人少女 卷 01",
            " 對我垂涎欲滴的非人少女 卷 02",
            " 對我垂涎欲滴的非人少女 卷 03",
            " 對我垂涎欲滴的非人少女 卷 04",
            " 對我垂涎欲滴的非人少女 卷 05",
            " 對我垂涎欲滴的非人少女 卷 06",
            " 對我垂涎欲滴的非人少女 卷 07",
            " 對我垂涎欲滴的非人少女 卷 08",
            " 對我垂涎欲滴的非人少女 卷 09",
            " 對我垂涎欲滴的非人少女 卷 10",
            " 對我垂涎欲滴的非人少女 卷 11",
            " 與妳相戀到生命盡頭 01",
            " 與妳相戀到生命盡頭 02",
            " 與妳相戀到生命盡頭 03",
            " 與妳相戀到生命盡頭 04",
            " 與妳相戀到生命盡頭 05",
            " 與妳相戀到生命盡頭 06",
            " 與妳相戀到生命盡頭 07",
            " 與妳相戀到生命盡頭 08",
            "通往夏天的隧道，再见的出口。",
            "通往夏天的隧道，再见的出口。「特典」",
        )
        val books = rawTitles.mapIndexed { idx, title -> fakeBook("b$idx", title, addedAt = idx.toLong()) }
        val grouped = SmartFolderGrouper.group(books, LibrarySort.TITLE, ascending = true)

        assertEquals(5, grouped.size, "Expected 5 smart folders, got: ${grouped.map { "${it.title}(${it.books.size})" }}")
        val byTitle = grouped.associate { item ->
            val folder = assertIs<ShelfItem.Folder>(item)
            folder.title to folder
        }
        assertEquals(7, byTitle["你好，身為魔女的我，被心上人委託"]?.books?.size)
        assertEquals(12, byTitle["冰之城牆"]?.books?.size)
        assertEquals(11, byTitle["對我垂涎欲滴的非人少女"]?.books?.size)
        assertEquals(8, byTitle["與妳相戀到生命盡頭"]?.books?.size)
        assertEquals(2, byTitle["通往夏天的隧道，再见的出口。"]?.books?.size)

        // Verify natural ordering inside folder (卷 01..11, not 01, 10, 11, 02)
        val nonHumanTitles = byTitle["對我垂涎欲滴的非人少女"]!!.books.map { it.title.trim() }
        assertEquals("對我垂涎欲滴的非人少女 卷 01", nonHumanTitles.first())
        assertEquals("對我垂涎欲滴的非人少女 卷 11", nonHumanTitles.last())
    }

    @Test
    fun keepsUnrelatedBooksWithShortSharedWordsSeparate() {
        val books = listOf(
            fakeBook("1", "我的妹妹不可能这么可爱"),
            fakeBook("2", "我的青春恋爱物语果然有问题"),
            fakeBook("3", "The Great Gatsby"),
            fakeBook("4", "The Old Man and the Sea"),
        )
        val grouped = SmartFolderGrouper.group(books, LibrarySort.TITLE, ascending = true)
        assertEquals(4, grouped.size)
        assertTrue(grouped.all { it is ShelfItem.Single })
    }

    @Test
    fun groupsEnglishMultiWordSeriesCleanly() {
        val books = listOf(
            fakeBook("1", "Attack on Titan Vol. 01", lastReadAt = 100L),
            fakeBook("2", "Attack on Titan Vol. 02", lastReadAt = 500L),
            fakeBook("3", "Attack on Titan Vol. 10"),
        )
        val grouped = SmartFolderGrouper.group(books, LibrarySort.RECENT, ascending = false)
        assertEquals(1, grouped.size)
        val folder = assertIs<ShelfItem.Folder>(grouped.single())
        assertEquals("Attack on Titan", folder.title)
        assertEquals(3, folder.books.size)
        // Cover prefers the most recently read volume
        assertEquals("2", folder.coverBook.id)
        // Inside folder order is natural: Vol. 01, Vol. 02, Vol. 10
        assertEquals(listOf("1", "2", "3"), folder.books.map { it.id })
    }

    @Test
    fun groupsCustomSuffixesByCommonPrefixBoundary() {
        val books = listOf(
            fakeBook("1", "孤独摇滚 番外篇"),
            fakeBook("2", "孤独摇滚 设定集"),
        )
        val grouped = SmartFolderGrouper.group(books, LibrarySort.TITLE, ascending = true)
        assertEquals(1, grouped.size)
        val folder = assertIs<ShelfItem.Folder>(grouped.single())
        assertEquals("孤独摇滚", folder.title)
    }
}
