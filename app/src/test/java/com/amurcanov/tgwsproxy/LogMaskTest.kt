package com.amurcanov.tgwsproxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogMaskTest {
    private val mask = LogMask(
        workers = LogMask.hosts("https://my.user.workers.dev/, tg.example.com"),
        domains = LogMask.hosts("proxy.example.org"),
        secrets = listOf("0123456789abcdef0123456789abcdef")
    )

    @Test fun hidesWorkersInAnyCase() {
        val t = mask.mask("DPI: my.user.workers.dev and TG.eXaMpLe.com, old abc.other.workers.dev")
        assertFalse(t.contains("user", true) || t.contains("example", true) || t.contains("other", true))
    }

    @Test fun hidesDomainAndSecret() {
        assertEquals("kws2.<domain-1> dd<secret>", mask.mask("kws2.proxy.example.org dd0123456789ABCDEF0123456789abcdef"))
    }

    @Test fun keepsTheRest() {
        val line = "DC2 connected via CF, IP 8.6.112.0, speed.cloudflare.com"
        assertEquals(line, mask.mask(line))
    }
}
