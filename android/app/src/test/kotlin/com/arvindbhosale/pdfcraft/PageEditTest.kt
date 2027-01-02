package com.arvindbhosale.pdfcraft

import com.arvindbhosale.pdfcraft.data.Area
import com.arvindbhosale.pdfcraft.data.InkPoint
import com.arvindbhosale.pdfcraft.data.PageEdit
import com.arvindbhosale.pdfcraft.data.Paragraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageEditTest {
    @Test
    fun `an area is the same from any corner and stays on the page`() {
        assertEquals(Area(0.2f, 0.1f, 0.6f, 0.5f), Area.between(0.6f, 0.1f, 0.2f, 0.5f))
        assertEquals(Area(0f, 0.9f, 0.3f, 1f), Area.between(0.3f, 1.4f, -2f, 0.9f))
    }

    @Test
    fun `a tap finds the text under it, then the nearest in reach`() {
        fun text(block: Int, area: Area) = Paragraph(block, "text $block", 12f, 0, area)
        val page = text(0, Area(0f, 0f, 1f, 1f))
        val line = text(1, Area(0.2f, 0.2f, 0.5f, 0.23f))
        val far = text(2, Area(0.7f, 0.8f, 0.9f, 0.83f))
        assertEquals("the smaller of two on top of each other", line, Paragraph.at(listOf(page, line, far), 0.3f, 0.21f, 0.02f))
        assertEquals(line, Paragraph.at(listOf(line, far), 0.3f, 0.24f, 0.02f))
        assertNull(Paragraph.at(listOf(line, far), 0.3f, 0.5f, 0.02f))
    }

    @Test
    fun `an erased area takes the colour of the paper around it, not of the ink`() {
        val paper = 0xFFF0EAD6.toInt()
        val ink = 0xFF101010.toInt()
        assertEquals(paper, PageEdit.paper(List(10) { if (it % 4 == 0) ink else paper }))
    }

    @Test
    fun `a change says only what changes`() {
        val kept = PageEdit.Retype(2, 1, "old", "new", null, null).toJson()
        assertFalse(kept.has("size") || kept.has("color"))
        val red = PageEdit.Retype(2, 1, "old", "new", 14f, 0xFFFF0000.toInt()).toJson()
        assertEquals(listOf(1.0, 0.0, 0.0), red.getJSONArray("color").let { color -> List(color.length()) { color.getDouble(it) } })
    }

    @Test
    fun `a line leaves out points that add nothing`() {
        val line = listOf(InkPoint(0.5f, 0.5f))
        assertFalse(PageEdit.worthAdding(line, InkPoint(0.5002f, 0.5f)))
        assertTrue(PageEdit.worthAdding(line, InkPoint(0.51f, 0.5f)))
    }
}
