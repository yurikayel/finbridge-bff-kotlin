package dev.finbridge.bff.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LgpdMaskerTest {

    @Test
    fun `masks CPF keeping only middle digits`() {
        assertEquals("***.456.789-**", LgpdMasker.maskCpf("12345678901"))
        assertEquals("***.456.789-**", LgpdMasker.maskCpf("123.456.789-01"))
        assertEquals("***", LgpdMasker.maskCpf("invalid"))
    }

    @Test
    fun `masks account number leaving last three chars`() {
        assertEquals("*****8-4", LgpdMasker.maskAccountNumber("102938-4"))
        assertEquals("***", LgpdMasker.maskAccountNumber("12"))
    }

    @Test
    fun `masks Pix keys across email CPF and random keys`() {
        assertEquals("ma***@example.com", LgpdMasker.maskPixKey("marina@example.com"))
        assertEquals("***.456.789-**", LgpdMasker.maskPixKey("12345678901"))
        assertEquals("ab***yz", LgpdMasker.maskPixKey("abc-random-key-xyz"))
    }

    @Test
    fun `keeps already masked Pix keys idempotent`() {
        assertEquals("ma***@example.com", LgpdMasker.maskPixKey("ma***@example.com"))
        assertEquals("***.456.789-**", LgpdMasker.maskPixKey("***.456.789-**"))
        assertEquals("***", LgpdMasker.maskPixKey("***"))
        assertEquals("****", LgpdMasker.maskPixKey("****"))
    }
}
