package com.scoopai.tools.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProxyConfigTest {

    @Test
    fun `parse blank values as System`() {
        for (raw in listOf(null, "", "  ")) {
            assertEquals(ScoopProxyParser.Result.Ok(ProxyConfig.System), ScoopProxyParser.parse(raw))
        }
    }

    @Test
    fun `parse default as System`() {
        assertEquals(ScoopProxyParser.Result.Ok(ProxyConfig.System), ScoopProxyParser.parse("default"))
    }

    @Test
    fun `parse none as Direct`() {
        assertEquals(ScoopProxyParser.Result.Ok(ProxyConfig.Direct), ScoopProxyParser.parse("none"))
    }

    @Test
    fun `parse host and port as Custom without credentials`() {
        assertEquals(
            ScoopProxyParser.Result.Ok(ProxyConfig.Custom(host = "127.0.0.1", port = 1081)),
            ScoopProxyParser.parse("127.0.0.1:1081"),
        )
    }

    @Test
    fun `parse user and password as Custom credentials`() {
        val result = ScoopProxyParser.parse("alice:secret@10.0.0.1:3128")
        val custom = assertIs<ProxyConfig.Custom>((result as ScoopProxyParser.Result.Ok).config)
        assertEquals("10.0.0.1", custom.host)
        assertEquals(3128, custom.port)
        assertEquals("alice", custom.username)
        assertEquals("secret", custom.password)
    }

    @Test
    fun `parse empty password as an empty string`() {
        val result = ScoopProxyParser.parse("alice:@10.0.0.1:3128")
        val custom = assertIs<ProxyConfig.Custom>((result as ScoopProxyParser.Result.Ok).config)
        assertEquals("alice", custom.username)
        assertEquals("", custom.password)
    }

    @Test
    fun `parse escaped at and colon in credentials`() {
        val result = ScoopProxyParser.parse("p\\@ss:w\\:ord@h:1")
        val custom = assertIs<ProxyConfig.Custom>((result as ScoopProxyParser.Result.Ok).config)
        assertEquals("p@ss", custom.username)
        assertEquals("w:ord", custom.password)
        assertEquals("h", custom.host)
        assertEquals(1, custom.port)
    }

    @Test
    fun `parse currentuser credentials as Invalid`() {
        val result = ScoopProxyParser.parse("currentuser@h:1")
        val invalid = assertIs<ScoopProxyParser.Result.Invalid>(result)
        assertTrue(invalid.reason.contains("integrated", ignoreCase = true))
    }

    @Test
    fun `parse http prefix as Invalid`() {
        assertIs<ScoopProxyParser.Result.Invalid>(ScoopProxyParser.parse("http://h:1"))
    }

    @Test
    fun `parse missing or out of range ports as Invalid`() {
        for (raw in listOf("h", "h:", "h:99999", "h:0", "h:-1", "h:abc")) {
            assertIs<ScoopProxyParser.Result.Invalid>(ScoopProxyParser.parse(raw), raw)
        }
    }

    @Test
    fun `parse password without username as Invalid`() {
        assertIs<ScoopProxyParser.Result.Invalid>(ScoopProxyParser.parse(":pw@h:1"))
    }

    @Test
    fun `custom rejects password without username`() {
        assertIs<ScoopProxyParser.Result.Invalid>(ScoopProxyParser.custom("h", 1, password = "x"))
    }

    @Test
    fun `custom validates host and port`() {
        assertIs<ScoopProxyParser.Result.Ok>(ScoopProxyParser.custom("127.0.0.1", 8080, "u", "p"))
        assertIs<ScoopProxyParser.Result.Invalid>(ScoopProxyParser.custom("", 8080))
        assertIs<ScoopProxyParser.Result.Invalid>(ScoopProxyParser.custom("h", 0))
    }

    @Test
    fun `Custom toString redacts credentials`() {
        val text = ProxyConfig.Custom("h", 1, "u", "secret").toString()
        assertFalse(text.contains("secret"))
        assertTrue(text.contains("username=<set>"))
        assertTrue(text.contains("password=<set>"))
        assertFalse(ProxyConfig.Custom("h", 1).toString().contains("<set>"))
    }

    @Test
    fun `DEFAULT is System`() {
        assertEquals(ProxyConfig.System, ProxyConfig.DEFAULT)
    }
}
